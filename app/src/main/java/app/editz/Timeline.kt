package app.editz

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

val Teal = Color(0xFF17BFA6)
val Yellow = Color(0xFFFFD60A)
val Purple = Color(0xFFC83CF0)
val Orange = Color(0xFFFF9F2E)

private enum class Drag { Undecided, Scrub, TrimLeft, TrimRight, Move, Zoom, Done }

/** The strip under a fixed playhead. It knows where things are drawn, so touches can find them. */
private class Strip(val edit: Edit, val layout: Pair<Map<String, Int>, Map<String, LongRange>>, val time: Long, val pps: Float, val width: Float, val dp: Float) {
    val rows = layout.first
    val spans = layout.second
    val ruler = 22 * dp
    val clipRow = 58 * dp
    val soundRow = 40 * dp
    val clipRows = (edit.clips.maxOfOrNull { rows.getValue(it.id) } ?: 0) + 1
    val soundRows = (edit.sounds.maxOfOrNull { rows.getValue(it.id) } ?: 0) + 1
    val height = ruler + clipRows * clipRow + soundRows * soundRow

    fun at(time: Long, width: Float) = Strip(edit, layout, time, pps, width, dp)
    fun x(t: Long) = width / 2 + (t - time) * pps / SECOND
    fun rect(item: Item): Rect {
        val row = rows.getValue(item.id)
        val span = spans.getValue(item.id)
        // Higher layers are drawn higher, as they cover the ones below.
        val top = if (item is Clip) ruler + (clipRows - 1 - row) * clipRow else ruler + clipRows * clipRow + row * soundRow
        return Rect(x(span.first) + 1, top + 1, x(span.last) - 1, top + (if (item is Clip) clipRow else soundRow) - 2)
    }
    fun hit(p: Offset) = edit.items.find { rect(it).contains(p) }
}

@Composable
fun Timeline(editor: Editor, modifier: Modifier = Modifier, onAdd: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val text = rememberTextMeasurer()
    var zoom by remember { mutableFloatStateOf(60f) }
    var fling by remember { mutableStateOf<Job?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val dp = density.density
    val edit = editor.edit
    val layout = remember(edit) { edit.rows() }
    val base = Strip(edit, layout, 0, zoom * dp, 0f, dp)
    val current by rememberUpdatedState(base)
    val add by rememberUpdatedState(onAdd)
    val names = remember(edit) {
        edit.clips.sortedBy { it.start }.mapIndexed { i, c -> c.id to "V${i + 1}" }.toMap() + edit.sounds.sortedBy { it.start }.mapIndexed { i, s -> s.id to "♪${i + 1}" }
    }
    val linked = remember(edit) { edit.links.flatten().toSet() }
    val label = TextStyle(color = Color.White, fontSize = 11.sp)
    val wanted = remember { ArrayList<Pair<Source, Long>>() }

    Box(modifier.fillMaxWidth().heightIn(max = 230.dp).verticalScroll(rememberScrollState())) {
        Canvas(
            Modifier.fillMaxWidth().height((base.height / dp).dp)
                .semantics {
                    contentDescription = tr("Timeline")
                    stateDescription = tr("%s of %s, %d clips, %d sounds", clock(editor.time), clock(edit.duration), edit.clips.size, edit.sounds.size)
                    progressBarRangeInfo = ProgressBarRangeInfo(editor.time / 1e6f, 0f..max(.001f, edit.duration / 1e6f))
                    setProgress { editor.seek((it * SECOND).toLong()); true }
                    customActions = listOf(
                        CustomAccessibilityAction(tr("Select the clip at the playhead")) {
                            editor.selection = emptySet()
                            editor.targets().firstOrNull()?.let { editor.select(it) } != null
                        },
                        CustomAccessibilityAction(tr("Clear the selection")) { editor.select(null); true },
                    )
                }
                .pointerInput(Unit) {
                    val slop = viewConfiguration.touchSlop
                    val handle = 26 * dp
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fling?.cancel()
                        val strip = current.at(editor.time, size.width.toFloat())
                        val hit = strip.hit(down.position)
                        val focus = editor.focus?.let { id -> strip.edit.items.find { it.id == id } }.takeIf { editor.tool == null }
                        val box = focus?.let(strip::rect)
                        val inRow = box != null && down.position.y in box.top..box.bottom
                        // Handles reach outwards, and a little inwards, so short clips can still be tapped.
                        val inner = if (box == null) 0f else min(handle / 2, box.width / 4)
                        val wantsLeft = inRow && down.position.x in box!!.left - handle..box.left + inner
                        val wantsRight = inRow && down.position.x in box!!.right - inner..box.right + handle
                        val before = editor.edit
                        val startTime = editor.time
                        var mode = Drag.Undecided
                        var moved = Offset.Zero
                        var last = down.uptimeMillis
                        val deadline = last + viewConfiguration.longPressTimeoutMillis
                        val velocity = VelocityTracker()
                        while (true) {
                            val event = if (mode != Drag.Undecided) awaitPointerEvent()
                                else withTimeoutOrNull(max(1, deadline - last)) { awaitPointerEvent() }
                            if (event == null) {
                                mode = Drag.Done
                                if (hit != null && editor.tool == null) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); editor.select(hit.id, add = true) }
                                continue
                            }
                            val pressed = event.changes.filter { it.pressed }
                            val change = event.changes.find { it.id == down.id } ?: event.changes.first()
                            last = change.uptimeMillis
                            if (pressed.size > 1 && mode in listOf(Drag.Undecided, Drag.Scrub, Drag.Zoom)) {
                                mode = Drag.Zoom
                                zoom = (zoom * event.calculateZoom()).coerceIn(2f, 900f)
                                event.changes.forEach { it.consume() }
                                continue
                            }
                            if (pressed.isEmpty()) {
                                if (mode == Drag.Undecided && !change.isConsumed) tap(editor, strip, hit, down.position, dp, add)
                                break
                            }
                            // The surrounding list took the touch to scroll through many rows.
                            if (mode == Drag.Undecided && change.isConsumed) { mode = Drag.Done; continue }
                            if (mode == Drag.Zoom || mode == Drag.Done) continue
                            moved += change.positionChange()
                            velocity.addPosition(change.uptimeMillis, change.position)
                            if (mode == Drag.Undecided) {
                                if (abs(moved.x) < slop) { if (abs(moved.y) >= slop) mode = Drag.Done; continue }
                                mode = when {
                                    wantsLeft -> Drag.TrimLeft
                                    wantsRight -> Drag.TrimRight
                                    editor.tool == Tool.Move && hit != null && hit.id in editor.toolIds -> Drag.Move
                                    else -> Drag.Scrub
                                }
                            }
                            change.consume()
                            val delta = (moved.x / strip.pps * SECOND).roundToLong()
                            val tolerance = if (editor.snapping) (10 * dp / strip.pps * SECOND).toLong() else 0
                            when (mode) {
                                Drag.Scrub -> editor.seek(startTime - delta)
                                Drag.TrimLeft, Drag.TrimRight -> {
                                    val edge = if (mode == Drag.TrimLeft) focus!!.start else focus!!.end
                                    val to = snap(edge + delta, before.snapPoints(before.expand(setOf(focus.id))) + startTime, tolerance)
                                    editor.preview(before.trim(focus.id, mode == Drag.TrimLeft, to - edge, editor.sources))
                                }
                                Drag.Move -> {
                                    val ids = before.neighbours(editor.toolIds, editor.moveScope)
                                    val span = before.interval(ids)!!
                                    val points = before.snapPoints(ids) + startTime
                                    val a = snap(span.first + delta, points, tolerance) - span.first
                                    val b = snap(span.last + delta, points, tolerance) - span.last
                                    // Whichever edge landed on something wins, the nearer one if both did.
                                    val by = listOf(a, b).filter { it != delta }.minByOrNull { abs(it - delta) } ?: delta
                                    editor.preview(before.move(ids, by))
                                }
                                else -> {}
                            }
                        }
                        if (mode == Drag.TrimLeft || mode == Drag.TrimRight) editor.commit(editor.edit)
                        if (mode == Drag.Scrub) {
                            val speed = -velocity.calculateVelocity().x / strip.pps
                            if (abs(speed) > .2f) fling = scope.launch {
                                val origin = editor.time
                                AnimationState(0f, speed).animateDecay(exponentialDecay(1.6f)) {
                                    val to = origin + (value * SECOND).toLong()
                                    editor.seek(to)
                                    if (to < 0 || to > editor.edit.duration) cancelAnimation()
                                }
                            }
                        }
                    }
                },
        ) {
            editor.thumbnailTick
            val strip = base.at(editor.time, size.width)
            wanted.clear()

            // Ruler: the smallest step that leaves room for its labels.
            val step = listOf(.1, .5, 1.0, 2.0, 5.0, 10.0, 30.0, 60.0, 300.0, 600.0, 1800.0).first { it * strip.pps > 46 * dp || it == 1800.0 }
            val leftTime = max(0.0, (editor.time / 1e6) - size.width / 2 / strip.pps)
            var tick = floor(leftTime / step)
            while (true) {
                val at = tick++ * step
                val x = strip.x((at * SECOND).toLong())
                if (x > size.width) break
                drawText(text, if (step < 1) "%.1f".format(at) else if (at < 60) "${at.toInt()}" else "%d:%02d".format(at.toInt() / 60, at.toInt() % 60),
                    Offset(x + 3 * dp, 4 * dp), TextStyle(Color(0xFF9A9A9A), 10.sp))
                drawLine(Color(0xFF555555), Offset(x, 6 * dp), Offset(x, strip.ruler - 3 * dp), dp)
            }

            for (item in edit.items) {
                val box = strip.rect(item)
                if (box.right < 0 || box.left > size.width || box.width <= 0) continue
                val source = editor.sources[item.source] ?: continue
                val selected = item.id in editor.selection || editor.tool != null && editor.tool != Tool.Pauses && item.id in editor.toolIds
                clipRect(max(0f, box.left), box.top, min(size.width, box.right), box.bottom) {
                    drawRect(Color(0xFF202020), box.topLeft, box.size)
                    if (item is Clip) {
                        val tile = max(20 * dp, box.height * source.width / max(1, source.height))
                        // Tiles sit on a grid in source time, so scrolling reuses the same frames.
                        val grid = max(1.0, 2.0.pow(kotlin.math.ceil(kotlin.math.log2(tile / strip.pps * SECOND * item.speed.toDouble()))) / 2)
                        var n = floor(item.sourceAt(strip.time + ((max(0f, box.left) - size.width / 2) / strip.pps * SECOND).toLong()) / grid).coerceAtLeast(0.0)
                        while (true) {
                            val x = strip.x(item.timeAt(n * grid))
                            if (x > min(size.width, box.right)) break
                            val at = (n * grid).toLong().coerceIn(0, max(0, source.duration - 1))
                            val bitmap = editor.thumbnails.cached(source, at)
                            if (bitmap == null) wanted += source to at
                            else drawImage(bitmap.asImageBitmap(), IntOffset.Zero, IntSize(bitmap.width, bitmap.height), IntOffset(x.roundToInt(), box.top.roundToInt()), IntSize(tile.roundToInt() + 1, box.height.roundToInt() + 1))
                            n++
                        }
                        for (o in item.overlays) drawRect(Purple, Offset(strip.x(max(item.start, item.timeAt(o.from))), box.bottom - 3 * dp),
                            Size(max(0f, strip.x(min(item.end, item.timeAt(o.to))) - strip.x(max(item.start, item.timeAt(o.from)))), 3 * dp))
                    } else if (item is Sound) {
                        val peaks = editor.waves[item.source]?.peaks
                        if (peaks != null) {
                            val middle = box.center.y
                            val color = if (item.muted) Color(0xFF555555) else Teal
                            var x = max(0f, box.left)
                            while (x < min(size.width, box.right)) {
                                val a = item.sourceAt(strip.time + ((x - size.width / 2) / strip.pps * SECOND).toLong()) / Waveform.BIN
                                val b = a + 2 * dp / strip.pps * SECOND * item.speed / Waveform.BIN
                                var peak = 0f
                                var bin = a
                                // Zoomed far out, a few samples per column are enough to show the shape.
                                val stride = max(1.0, (b - a) / 8)
                                while (bin <= b) { peak = max(peak, peaks.getOrElse(bin.toInt()) { 0f }); bin += stride }
                                val h = (peak * (if (item.muted) 1f else item.gain)).coerceIn(.02f, 1f) * box.height * .46f
                                drawLine(color, Offset(x, middle - h), Offset(x, middle + h), 1.4f * dp)
                                x += 2 * dp
                            }
                        }
                        for (z in item.censors) drawRect(Color(0x99FF404A), Offset(strip.x(item.timeAt(z.from)), box.top), Size(((z.to - z.from) / item.speed * strip.pps / SECOND).toFloat(), box.height))
                    }
                    val badge = names[item.id] + (if (item.speed != 1f) " ${"%.2g".format(item.speed)}×" else "") + if (item.id in linked) " 🔗" else ""
                    val layout = text.measure(badge, label)
                    if (layout.size.width + 12 * dp < box.width) {
                        val top = if (item is Clip) box.top + 3 * dp else box.bottom - layout.size.height - 3 * dp
                        val left = max(box.left, 0f) + 4 * dp
                        drawRoundRect(Color(0xB0000000), Offset(left, top), Size(layout.size.width + 8 * dp, layout.size.height.toFloat()), CornerRadius(4 * dp))
                        drawText(layout, topLeft = Offset(left + 4 * dp, top))
                    }
                }
                if (selected) drawRoundRect(Yellow, box.topLeft, box.size, CornerRadius(4 * dp), Stroke(2 * dp))
                if (item.id == editor.focus && editor.tool == null) for (x in listOf(box.left, box.right)) {
                    drawRoundRect(Yellow, Offset(x - 5 * dp, box.top), Size(10 * dp, box.height), CornerRadius(4 * dp))
                    drawLine(Color.Black, Offset(x, box.center.y - 7 * dp), Offset(x, box.center.y + 7 * dp), 2 * dp)
                }
            }
            for (t in edit.transitions) {
                val at = (edit.clip(t.right) ?: edit.clip(t.left))?.let { c -> strip.rect(c).let { Offset(if (t.right != null) it.left else it.right, it.center.y) } } ?: continue
                val r = 8 * dp
                drawPath(Path().apply { moveTo(at.x - r, at.y - r); lineTo(at.x + r, at.y + r); lineTo(at.x + r, at.y - r); lineTo(at.x - r, at.y + r); close() }, Orange)
            }
            val marked = editor.pauses.map { it to Color(0x80FF404A) } + listOfNotNull(
                (editor.range ?: editor.mark?.let { min(it, editor.time)..max(it, editor.time) })?.let { it to Color(0x55FFD60A) },
                editor.toolRange.takeIf { editor.tool in listOf(Tool.Text, Tool.Image, Tool.Censor) }?.let { it to Color(0x55C83CF0) })
            for ((r, color) in marked) drawRect(color, Offset(strip.x(r.first), strip.ruler), Size((r.last - r.first) * strip.pps / SECOND, size.height - strip.ruler))
            for (b in edit.bookmarks) edit.timeOf(b)?.let { t ->
                val x = strip.x(t)
                drawPath(Path().apply { moveTo(x - 5 * dp, 0f); lineTo(x + 5 * dp, 0f); lineTo(x + 5 * dp, 12 * dp); lineTo(x, 8 * dp); lineTo(x - 5 * dp, 12 * dp); close() }, Orange)
            }
            if (editor.tool == null) for (x in addButtons(strip, dp)) {
                val c = Offset(x, strip.ruler + strip.clipRows * strip.clipRow - strip.clipRow / 2)
                drawCircle(Color(0xFF333333), 15 * dp, c); drawCircle(Color(0xFFAAAAAA), 15 * dp, c, style = Stroke(dp))
                drawLine(Color.White, c - Offset(6 * dp, 0f), c + Offset(6 * dp, 0f), 2 * dp); drawLine(Color.White, c - Offset(0f, 6 * dp), c + Offset(0f, 6 * dp), 2 * dp)
            }
            drawLine(Color.White, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2 * dp)
        }
    }
    androidx.compose.runtime.LaunchedEffect(editor) {
        // Drawing collects what is missing; asking for it there would change state during a draw.
        while (true) { androidx.compose.runtime.withFrameNanos { }; if (wanted.isNotEmpty()) { editor.requestThumbnails(wanted.toList()); wanted.clear() }; kotlinx.coroutines.delay(60) }
    }
}

private fun addButtons(strip: Strip, dp: Float) = listOf(strip.x(0) - 28 * dp, strip.x(strip.edit.duration) + 28 * dp)

private fun tap(editor: Editor, strip: Strip, hit: Item?, at: Offset, dp: Float, onAdd: (Long) -> Unit) {
    if (editor.tool != null) return
    val inRow = at.y in strip.ruler + (strip.clipRows - 1) * strip.clipRow..strip.ruler + strip.clipRows * strip.clipRow
    val button = addButtons(strip, dp).indexOfFirst { inRow && abs(at.x - it) < 24 * dp }
    if (hit == null && button >= 0) onAdd(if (button == 0) 0 else strip.edit.duration)
    else if (at.y < strip.ruler) editor.seek(strip.time + ((at.x - strip.width / 2) / strip.pps * SECOND).toLong())
    else editor.select(hit?.id)
}

fun clock(time: Long): String = "%d:%02d.%02d".format(time / SECOND / 60, time / SECOND % 60, time % SECOND / 10_000)
