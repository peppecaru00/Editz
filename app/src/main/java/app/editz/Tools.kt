package app.editz

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun ToolPanel(editor: Editor, tool: Tool, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(Color(0xFF141414))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = editor::cancelTool) { Text(tr("Cancel")) }
            Text(tr(tool.title), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = editor::applyTool) { Text(tr("Apply")) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (tool) {
                Tool.Text -> TextTool(editor)
                Tool.Image -> ImageTool(editor)
                Tool.Crop -> CropTool(editor)
                Tool.Shape -> ShapeTool(editor)
                Tool.Color -> ColorTool(editor)
                Tool.Speed -> SpeedTool(editor)
                Tool.Placement -> PlacementTool(editor)
                Tool.Transition -> TransitionTool(editor)
                Tool.Pauses -> PausesTool(editor)
                Tool.Audio -> AudioTool(editor)
                Tool.Censor -> CensorTool(editor)
                Tool.Volume -> VolumeTool(editor)
                Tool.Move -> {
                    Hint(tr("Drag the yellow clip on the timeline."))
                    Chips(MoveScope.entries, editor.moveScope, { tr(it.title) }) { editor.moveScope = it }
                }
            }
        }
    }
}

@Composable private fun Hint(text: String) = Text(text, color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall)

@Composable
private fun <T> Chips(all: List<T>, selected: T?, title: (T) -> String, onClick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (x in all) FilterChip(x == selected, onClick = { onClick(x) }, label = { Text(title(x)) })
    }
}

@Composable
private fun Knob(name: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String = { "%+d".format((it * 100).roundToInt()) }, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(96.dp), style = MaterialTheme.typography.bodyMedium)
        Slider(value.coerceIn(range), onChange, Modifier.weight(1f).semantics { contentDescription = name }, valueRange = range)
        Text(show(value), Modifier.width(64.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End, style = MaterialTheme.typography.bodySmall)
    }
}

private val percent: (Float) -> String = { "${(it * 100).roundToInt()}%" }
private val seconds: (Float) -> String = { "%.2f s".format(it) }
private val decibels: (Float) -> String = { "%+.1f dB".format(it) }

private val palette = listOf("White" to 0xFFFFFFFF, "Black" to 0xFF000000, "Yellow" to 0xFFFFD60A, "Red" to 0xFFFF404A, "Orange" to 0xFFFF9F2E, "Green" to 0xFF30D158, "Teal" to 0xFF17BFA6, "Blue" to 0xFF0A84FF, "Purple" to 0xFFC83CF0, "Pink" to 0xFFFF6FA8)

@Composable
private fun Swatches(name: String, value: Int, none: Boolean = false, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(96.dp), style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for ((title, argb) in (if (none) listOf(tr("None") to 0L) else emptyList()) + palette) {
                val color = argb.toInt()
                Box(Modifier.size(44.dp).clickable { onChange(color) }.semantics { contentDescription = "$name ${tr(title)}"; selected = color == value }, Alignment.Center) {
                    Box(Modifier.size(28.dp).clip(CircleShape).background(Color(color)).border(BorderStroke(if (color == value) 3.dp else 1.dp, if (color == value) Yellow else Color.Gray), CircleShape), Alignment.Center) {
                        if (argb == 0L) Text("–")
                    }
                }
            }
        }
    }
}

@Composable
private fun Toggles(vararg all: Triple<String, Boolean, () -> Unit>) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((name, on, click) in all) FilterChip(on, onClick = click, label = { Text(name) })
    }
}

/** Set where something starts and ends by scrubbing the timeline to it. */
@Composable
private fun RangeButtons(editor: Editor, onChange: () -> Unit) {
    val r = editor.toolRange
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ editor.toolRange = min(editor.time, r.last - FRAME)..r.last; onChange() }) { Text(tr("Starts here")) }
        Text("${clock(r.first)} – ${clock(r.last)}", Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        TextButton({ editor.toolRange = r.first..max(editor.time, r.first + FRAME); onChange() }) { Text(tr("Ends here")) }
    }
}

@Composable
private fun TextTool(editor: Editor) {
    val o = editor.overlay
    if (o == null) { Hint(tr("Removed. Apply to confirm.")); return }
    OutlinedTextField(o.text, { editor.putOverlay(o.copy(text = it)) }, Modifier.fillMaxWidth(), label = { Text(tr("Text")) }, maxLines = 4)
    Hint(tr("Drag the text in the preview to move it, pinch to resize."))
    Chips(Font.entries, o.font, { tr(it.title) }) { editor.putOverlay(o.copy(font = it)) }
    Knob(tr("Size"), o.size, .02f..(.4f), percent) { editor.putOverlay(o.copy(size = it)) }
    Swatches(tr("Color"), o.color) { editor.putOverlay(o.copy(color = it)) }
    Swatches(tr("Background"), o.background, none = true) { editor.putOverlay(o.copy(background = it)) }
    Toggles(
        Triple(tr("Bold"), o.bold) { editor.putOverlay(o.copy(bold = !o.bold)) }, Triple(tr("Outline"), o.outline) { editor.putOverlay(o.copy(outline = !o.outline)) },
        Triple(tr("Shadow"), o.shadow) { editor.putOverlay(o.copy(shadow = !o.shadow)) }, Triple(tr("Fade in and out"), o.fade) { editor.putOverlay(o.copy(fade = !o.fade)) },
    )
    Knob(tr("Opacity"), o.opacity, 0f..1f, percent) { editor.putOverlay(o.copy(opacity = it)) }
    RangeButtons(editor) { editor.putOverlay(o) }
    TextButton({ editor.putOverlay(null) }) { Text(tr("Remove text")) }
}

@Composable
private fun ImageTool(editor: Editor) {
    val o = editor.overlay
    if (o == null) { Hint(tr("Removed. Apply to confirm.")); return }
    Hint(tr("Drag the image in the preview to move it, pinch to resize."))
    Knob(tr("Size"), o.size, .03f..1.5f, percent) { editor.putOverlay(o.copy(size = it)) }
    Knob(tr("Opacity"), o.opacity, 0f..1f, percent) { editor.putOverlay(o.copy(opacity = it)) }
    Toggles(Triple(tr("Fade in and out"), o.fade) { editor.putOverlay(o.copy(fade = !o.fade)) })
    RangeButtons(editor) { editor.putOverlay(o) }
    TextButton({ editor.putOverlay(null) }) { Text(tr("Remove image")) }
}

private fun Editor.toolClip() = edit.clips.filter { it.id in toolIds }.let { all -> all.find { time in it } ?: all.firstOrNull() }
private fun Editor.toolSound() = edit.sounds.filter { it.id in toolIds }.let { all -> all.find { time in it } ?: all.firstOrNull() }

@Composable
private fun CropTool(editor: Editor) {
    val clip = editor.toolClip() ?: return
    val crop = clip.crop
    fun set(change: Crop.() -> Crop) = editor.editClips { it.copy(crop = (it.crop ?: Crop()).change()) }
    Hint(tr("Drag, pinch or twist the preview."))
    Toggles(
        Triple(tr("Show everything"), crop == null) { editor.editClips { it.copy(crop = null) } }, Triple(tr("Fill the canvas"), crop != null) { set { this } },
        Triple(tr("Mirror ↔"), clip.flipX) { editor.editClips { it.copy(flipX = !clip.flipX) } }, Triple(tr("Mirror ↕"), clip.flipY) { editor.editClips { it.copy(flipY = !clip.flipY) } },
    )
    Knob(tr("Zoom"), crop?.zoom ?: 1f, 1f..8f, { "%.2f×".format(it) }) { set { copy(zoom = it) } }
    Knob(tr("Rotation"), crop?.rotation ?: 0f, -180f..180f, { "%.1f°".format(it) }) { set { copy(rotation = it) } }
}

@Composable
private fun ShapeTool(editor: Editor) {
    val shapes = listOf(tr("Same as the first video") to null, "16:9" to Canvas(1920, 1080), "9:16" to Canvas(1080, 1920), "1:1" to Canvas(1080, 1080),
        "4:5" to Canvas(1080, 1350), "4:3" to Canvas(1440, 1080), "21:9" to Canvas(2520, 1080), "4K 16:9" to Canvas(3840, 2160), "4K 9:16" to Canvas(2160, 3840))
    Chips(shapes, shapes.find { it.second == editor.edit.canvas }, { it.first }) { editor.preview(editor.edit.copy(canvas = it.second)) }
    Hint(tr("%d × %d. Use Crop to choose which part of each video fills it.", editor.size.width, editor.size.height))
}

@Composable
private fun ColorTool(editor: Editor) {
    val g = editor.toolClip()?.let { it.grade ?: Grade() } ?: return
    fun set(change: Grade.() -> Grade) = editor.editClips { it.copy(grade = (it.grade ?: Grade()).change()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(editor::addLut) }
    Chips(Look.entries, g.look.takeIf { g.lut == null }, { tr(it.title) }) { set { copy(look = it, lut = null) } }
    Toggles(Triple(if (g.lut == null) tr("Import a .cube LUT") else tr("Imported LUT"), g.lut != null) { pick.launch(arrayOf("*/*")) }, Triple(tr("Reset"), false) { editor.editClips { it.copy(grade = null) } })
    Knob(tr("Look strength"), g.amount, 0f..1f, percent) { set { copy(amount = it) } }
    Knob(tr("Exposure"), g.exposure, -2f..2f, { "%+.2f".format(it) }) { set { copy(exposure = it) } }
    Knob(tr("Contrast"), g.contrast, -1f..1f) { set { copy(contrast = it) } }
    Knob(tr("Highlights"), g.highlights, -1f..1f) { set { copy(highlights = it) } }
    Knob(tr("Shadows"), g.shadows, -1f..1f) { set { copy(shadows = it) } }
    Knob(tr("Saturation"), g.saturation, -1f..1f) { set { copy(saturation = it) } }
    Knob(tr("Warmth"), g.warmth, -1f..1f) { set { copy(warmth = it) } }
    Knob(tr("Tint"), g.tint, -1f..1f) { set { copy(tint = it) } }
}

@Composable
private fun SpeedTool(editor: Editor) {
    val now = editor.edit.items.find { it.id in editor.toolIds }?.speed ?: 1f
    fun set(v: Float) = editor.preview(editor.saved.setSpeed(editor.toolIds, v))
    Chips(listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 2f, 4f), now, { "${"%.2f".format(it).trimEnd('0').trimEnd('.', ',')}×" }, ::set)
    Knob(tr("Speed"), log2(now), -2f..2f, { "%.2f×".format(2f.pow(it)) }) { set((2f.pow(it) * 100).roundToInt() / 100f) }
    Hint(tr("Voices keep their pitch."))
}

@Composable
private fun PlacementTool(editor: Editor) {
    val clip = editor.toolClip() ?: return
    val p = clip.placement ?: Placement(fill = false)
    fun set(value: Placement?) = editor.editClips { it.copy(placement = value) }
    Hint(tr("Drag the video in the preview to move it, pinch to resize."))
    val presets = listOf(tr("Whole canvas") to null, tr("Corner") to Placement(.74f, .26f, .4f, .4f), tr("Left half") to Placement(.25f, .5f, .5f, 1f), tr("Right half") to Placement(.75f, .5f, .5f, 1f),
        tr("Top half") to Placement(.5f, .25f, 1f, .5f), tr("Bottom half") to Placement(.5f, .75f, 1f, .5f))
    Chips(presets, presets.find { it.second == clip.placement }, { it.first }) { set(it.second) }
    val ids = editor.toolIds
    Toggles(Triple(tr("Fill its window"), p.fill) { set(p.copy(fill = !p.fill)) },
        Triple(tr("Bring to front"), false) { val top = editor.edit.clips.maxOf { it.layer }; editor.preview(editor.edit.editClips(ids) { it.copy(layer = top + 1) }) },
        Triple(tr("Send to back"), false) { val low = editor.edit.clips.minOf { it.layer }; editor.preview(editor.edit.editClips(ids) { it.copy(layer = low - 1) }) })
    Knob(tr("Width"), p.w, .05f..2f, percent) { set(p.copy(w = it)) }
    Knob(tr("Height"), p.h, .05f..2f, percent) { set(p.copy(h = it)) }
    Knob(tr("Hide left"), p.left, 0f..(.9f), percent) { set(p.copy(left = min(it, .95f - p.right))) }
    Knob(tr("Hide right"), p.right, 0f..(.9f), percent) { set(p.copy(right = min(it, .95f - p.left))) }
    Knob(tr("Hide top"), p.top, 0f..(.9f), percent) { set(p.copy(top = min(it, .95f - p.bottom))) }
    Knob(tr("Hide bottom"), p.bottom, 0f..(.9f), percent) { set(p.copy(bottom = min(it, .95f - p.top))) }
}

@Composable
private fun TransitionTool(editor: Editor) {
    val t = editor.transition
    val j = editor.join ?: return
    val edge = j.left == null || j.right == null
    Chips(listOf<Style?>(null) + Style.entries, t?.style, { tr(it?.title ?: tr("None")) }) { s ->
        editor.putTransition(if (s == null) null else (t ?: Transition(left = j.left, right = j.right)).copy(style = s))
    }
    if (t == null) return
    if (edge) Hint(if (j.left == null) tr("At the beginning of the video.") else tr("At the end of the video."))
    Knob(tr("Length"), t.duration / 1e6f, .1f..3f, seconds) { editor.putTransition(t.copy(duration = (it * SECOND).toLong())) }
    when (t.style) {
        Style.FadeColor -> Swatches(tr("Color"), t.color) { editor.putTransition(t.copy(color = it)) }
        Style.Wipe, Style.Whip -> {
            val ways = listOf("→" to 0f, "↓" to 90f, "←" to 180f, "↑" to 270f)
            Chips(ways, ways.find { it.second == t.angle }, { it.first }) { editor.putTransition(t.copy(angle = it.second)) }
            if (t.style == Style.Wipe) Toggles(Triple(tr("Hard edge"), t.hardEdge) { editor.putTransition(t.copy(hardEdge = !t.hardEdge)) })
        }
        Style.Flash -> Knob(tr("Flashes"), t.flashes.toFloat(), 1f..8f, { "${it.roundToInt()}" }) { editor.putTransition(t.copy(flashes = it.roundToInt())) }
        Style.Defocus -> Knob(tr("Blur"), t.strength, .1f..1f, percent) { editor.putTransition(t.copy(strength = it)) }
        Style.Dissolve -> {}
    }
}

@Composable
private fun PausesTool(editor: Editor) {
    val sounds = remember { editor.pauseSounds() }
    var level by remember { mutableStateOf<Float?>(null) }
    var minimum by remember { mutableFloatStateOf(.6f) }
    var padding by remember { mutableFloatStateOf(.15f) }
    val waves = sounds.mapNotNull { editor.waves[it.source] }
    LaunchedEffect(level, minimum, padding, waves.size) {
        editor.pauses = union(sounds.flatMap { s ->
            val wave = editor.waves[s.source] ?: return@flatMap emptyList()
            pauseRanges(s, wave.pauses(s.from, s.to, level ?: wave.quietDb(), minimum * SECOND * s.speed.toDouble()), (padding * SECOND).toLong())
        })
    }
    val found = editor.pauses
    Text(if (waves.size < sounds.size) tr("Listening…") else if (found.isEmpty()) tr("No pauses found") else tr("Pauses: %d, %.1f seconds in total, shown in red", found.size, found.sumOf { it.last - it.first } / 1e6))
    Knob(tr("Quieter than"), level ?: waves.firstOrNull()?.quietDb() ?: -38f, -60f..-15f, { "${it.roundToInt()} dB" }) { level = it }
    Knob(tr("Longer than"), minimum, .2f..3f, seconds) { minimum = it }
    Knob(tr("Keep around"), padding, 0f..(.5f), seconds) { padding = it }
    Hint(if (editor.selection.isEmpty()) tr("Checks every video with sound. Apply cuts the pauses; undo brings them back.") else tr("Checks the selected clips only. Apply cuts the pauses; undo brings them back."))
}

@Composable
private fun AudioTool(editor: Editor) {
    val filters = editor.toolSound()?.filters ?: return
    fun set(kind: FilterKind, value: Filter?) = editor.editSounds { s -> s.copy(filters = FilterKind.entries.mapNotNull { k -> if (k == kind) value else s.filters.find { it.kind == k } }) }
    val fresh = mapOf(FilterKind.Denoise to Filter(FilterKind.Denoise, .8f), FilterKind.LowCut to Filter(FilterKind.LowCut, 0f, 80f), FilterKind.Eq to Filter(FilterKind.Eq, 3f, 2500f), FilterKind.Gain to Filter(FilterKind.Gain, 3f))
    for (kind in FilterKind.entries) {
        val f = filters.find { it.kind == kind }
        Toggles(Triple(tr(kind.title), f != null) { set(kind, if (f == null) fresh.getValue(kind) else null) })
        if (f == null) continue
        when (kind) {
            FilterKind.Denoise -> { Knob(tr("Amount"), f.amount, .05f..1f, percent) { set(kind, f.copy(amount = (it * 20).roundToInt() / 20f)) }; Hint(tr("Made for voices. You will hear it after Apply, once the sound is processed.")) }
            FilterKind.LowCut -> Knob(tr("Below"), f.frequency, 40f..300f, { "${it.roundToInt()} Hz" }) { set(kind, f.copy(frequency = it)) }
            FilterKind.Eq -> {
                Knob(tr("Boost or cut"), f.amount, -12f..12f, decibels) { set(kind, f.copy(amount = it)) }
                Knob(tr("Around"), log2(f.frequency), log2(100f)..log2(10000f), { "${2f.pow(it).roundToInt()} Hz" }) { set(kind, f.copy(frequency = 2f.pow(it))) }
            }
            FilterKind.Gain -> Knob(tr("Gain"), f.amount, -12f..18f, decibels) { set(kind, f.copy(amount = it)) }
        }
    }
}

@Composable
private fun CensorTool(editor: Editor) {
    var beep by remember { mutableStateOf(Censor(from = 0.0, to = 0.0)) }
    var adding by remember { mutableStateOf(true) }
    fun put(value: Censor = beep, on: Boolean = adding) {
        beep = value; adding = on
        val r = editor.toolRange
        editor.editSounds { s ->
            val others = s.censors.filter { it.id != value.id }
            if (!on || !s.overlaps(r.first, r.last)) s.copy(censors = others) else s.copy(censors = others + value.copy(from = s.sourceAt(max(s.start, r.first)), to = s.sourceAt(min(s.end, r.last))))
        }
    }
    LaunchedEffect(Unit) { put() }
    val here = editor.toolSound()?.let { s -> s.censors.filter { it.id != beep.id && s.sourceAt(editor.time) in it.from..it.to } }.orEmpty()
    RangeButtons(editor) { put() }
    Chips(Wave.entries, beep.wave, { tr(it.name) }) { put(beep.copy(wave = it)) }
    Knob(tr("Pitch"), beep.frequency, 200f..3000f, { "${it.roundToInt()} Hz" }) { put(beep.copy(frequency = it)) }
    Knob(tr("Loudness"), beep.levelDb, -40f..-6f, decibels) { put(beep.copy(levelDb = it)) }
    Toggles(Triple(tr("Pulsing"), beep.pulse) { put(beep.copy(pulse = !beep.pulse)) }, Triple(tr("Add this beep"), adding) { put(on = !adding) })
    if (here.isNotEmpty()) TextButton({ editor.editSounds { s -> s.copy(censors = s.censors - here.toSet()) } }) { Text(tr("Remove the beep at the playhead")) }
}

@Composable
private fun VolumeTool(editor: Editor) {
    val s = editor.toolSound() ?: return
    Knob(tr("Volume"), s.volumeDb, -40f..12f, decibels) { v -> editor.editSounds { it.copy(volumeDb = v) } }
    Toggles(Triple(tr("Mute"), s.muted) { editor.editSounds { it.copy(muted = !s.muted) } }, Triple(tr("Original volume"), s.volumeDb == 0f && !s.muted) { editor.editSounds { it.copy(volumeDb = 0f, muted = false) } })
    val limit = min(10f, s.length / 1e6f).coerceAtLeast(.1f)
    Knob(tr("Fade in"), s.fadeIn / 1e6f, 0f..limit, seconds) { v -> editor.editSounds { it.copy(fadeIn = min(it.length, (v * SECOND).roundToLong())) } }
    Knob(tr("Fade out"), s.fadeOut / 1e6f, 0f..limit, seconds) { v -> editor.editSounds { it.copy(fadeOut = min(it.length, (v * SECOND).roundToLong())) } }
}

/** What a gesture on the preview does while a tool is open. [dx] and [dy] are fractions of the canvas. */
fun Editor.gesture(dx: Float, dy: Float, zoom: Float, rotation: Float) {
    when (tool) {
        Tool.Text, Tool.Image -> overlay?.let { putOverlay(it.copy(x = (it.x + dx).coerceIn(0f, 1f), y = (it.y + dy).coerceIn(0f, 1f), size = (it.size * zoom).coerceIn(.02f, 1.5f))) }
        Tool.Placement -> editClips { c ->
            val p = c.placement ?: Placement(fill = false)
            c.copy(placement = p.copy(x = (p.x + dx).coerceIn(-.5f, 1.5f), y = (p.y + dy).coerceIn(-.5f, 1.5f), w = (p.w * zoom).coerceIn(.05f, 2f), h = (p.h * zoom).coerceIn(.05f, 2f)))
        }
        Tool.Crop -> editClips { c ->
            val old = c.crop ?: Crop()
            val next = c.copy(crop = old.copy(zoom = (old.zoom * zoom).coerceIn(1f, 8f), rotation = (old.rotation + rotation + 540) % 360 - 180))
            val (w, h) = visiblePart(next, sources.getValue(c.source), size)
            val place = c.placement ?: Placement()
            // The centre may only go where the picture still covers its window.
            fun centre(v: Float, part: Float) = v.coerceIn(min(.5f, part / 2), max(.5f, 1 - part / 2))
            next.copy(crop = next.crop!!.copy(x = centre(old.x - dx / place.w * w * (if (c.flipX) -1 else 1), w), y = centre(old.y - dy / place.h * h * (if (c.flipY) -1 else 1), h)))
        }
        else -> {}
    }
}
