@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)

package app.editz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.opengl.GLES20
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FlushableVideoGraph
import androidx.media3.effect.GlEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The edit being shown. Effects read it on every frame, so a slider needs no new composition. */
class Live(@Volatile var edit: Edit, val folder: File, val sources: Map<String, Source>) {
    val cache = File(folder, "cache")
}

fun Edit.outputSize(sources: Map<String, Source>): Canvas {
    canvas?.let { return it }
    val s = clips.minByOrNull { it.start }?.let { sources[it.source] } ?: return Canvas(1920, 1080)
    val scale = min(1.0, 3840.0 / max(s.width, s.height))
    fun even(v: Int) = max(2, (v * scale / 2).roundToInt() * 2)
    return Canvas(even(s.width), even(s.height))
}

/** What needs a rebuilt composition. Everything else is read live. */
fun Edit.structure(): Any = listOf(
    clips.map { listOf(it.id, it.source, it.start, it.length, it.from, it.speed) }, tracks(), canvas,
    sounds.map { listOf(it.id, it.source, it.start, it.length, it.from, it.speed, it.denoiseAmount()) },
)

fun Sound.denoiseAmount(): Float? = filters.find { it.kind == FilterKind.Denoise && it.enabled && it.amount > 0 }?.amount

/** Preview and export both render this, so they can't disagree. */
fun compose(context: Context, live: Live, size: Canvas): Composition {
    val edit = live.edit
    val total = max(FRAME, edit.duration)
    val tracks = edit.tracks()
    val videoTracks = (0..(tracks.values.maxOrNull() ?: 0)).map { n -> edit.clips.filter { tracks[it.id] == n }.sortedBy { it.start } }
    val videos = videoTracks.map { items ->
        sequence(C.TRACK_TYPE_VIDEO, items, total) { clip, target ->
            val source = live.sources.getValue(clip.source)
            media(File(live.folder, source.file), clip, source, target)
                .setRemoveAudio(true)
                .setEffects(Effects(emptyList(), listOf(ClipEffect(live, clip.id, size, flatten = videoTracks.size == 1))))
                .build()
        }
    }
    val audioTracks = ArrayList<MutableList<Sound>>()
    for (s in edit.sounds.sortedBy { it.start }) (audioTracks.find { it.last().end <= s.start } ?: ArrayList<Sound>().also { audioTracks += it }) += s
    val audios = audioTracks.map { items ->
        sequence(C.TRACK_TYPE_AUDIO, items, total) { sound, target ->
            val source = live.sources.getValue(sound.source)
            val clean = sound.denoiseAmount()?.let { denoisedFile(source, it, live.cache) }?.takeIf { it.exists() }
            media(clean ?: File(live.folder, source.file), sound, source, target)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(SoundProcessor(live, sound.id)), emptyList()))
                .build()
        }
    }
    val blank = StaticOverlaySettings.Builder().setAlphaScale(0f).build()
    val shown = StaticOverlaySettings.Builder().build()
    return Composition.Builder(videos + audios)
        .setEffects(Effects(emptyList(), listOf(
            Presentation.createForWidthAndHeight(size.width, size.height, Presentation.LAYOUT_STRETCH_TO_FIT), OverlayEffect(listOf(TitleLayer(live, size))))))
        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        // Media3 refuses compositor settings when there is a single track.
        .apply { if (videos.size > 1) setVideoCompositorSettings(object : VideoCompositorSettings {
                override fun getOutputSize(inputSizes: List<Size>) = Size(size.width, size.height)
                // Gaps render as black frames, which would hide the tracks below.
                override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings =
                    if (videoTracks.getOrNull(inputId)?.any { presentationTimeUs >= it.start - 1000 && presentationTimeUs < it.end - 1000 } == true) shown else blank
            }) }
        .build()
}

// Media3 keeps the video graph of its first composition, so a structural change needs a new player.
fun previewPlayer(context: Context): CompositionPlayer = CompositionPlayer.Builder(context)
    .setVideoGraphFactory(FlushableVideoGraph.Factory())
    .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
    .build()

/** Draw the paused frame again. The player ignores a seek to where it already is, hence the 1 ms. */
fun CompositionPlayer.redraw() = seekTo(if (currentPosition > 0) currentPosition - 1 else 1)

private fun <T : Item> sequence(type: Int, items: List<T>, total: Long, build: (T, Long) -> EditedMediaItem): EditedMediaItemSequence {
    val builder = EditedMediaItemSequence.Builder(setOf(type))
    var cursor = 0L
    for (item in items) {
        if (item.start - cursor > 1000) { builder.addGap(item.start - cursor); cursor = item.start }
        // Aim every item at its end on the timeline, so rounding never accumulates.
        val media = build(item, item.end - cursor)
        builder.addItem(media)
        cursor += media.presentationDurationUs
    }
    if (total - cursor > 1000) builder.addGap(total - cursor)
    return builder.build()
}

private fun media(file: File, item: Item, source: Source, target: Long): EditedMediaItem.Builder {
    val uri = MediaItem.Builder().setUri(Uri.fromFile(file))
    if (source.kind == Kind.PHOTO) return EditedMediaItem.Builder(uri.setImageDurationMs(max(1, target / 1000)).build()).setDurationUs(target).setFrameRate(30)
    val from = item.from.toLong().coerceIn(0, source.duration - 1000)
    val to = (from + (target * item.speed.toDouble()).toLong()).coerceIn(from + 1000, source.duration)
    val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionUs(from).setEndPositionUs(to).build()
    val builder = EditedMediaItem.Builder(uri.setClippingConfiguration(clip).build()).setDurationUs(source.duration)
    if (item.speed != 1f) builder.setSpeed(androidx.media3.common.SpeedParameters(object : SpeedProvider {
        override fun getSpeed(timeUs: Long) = item.speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }, true))
    return builder
}

// ---------------------------------------------------------------- picture

/** One clip's framing, colour and transitions, drawn onto a canvas-sized transparent frame. */
private class ClipEffect(val live: Live, val id: String, val size: Canvas, val flatten: Boolean) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean) = ClipShader(this)
}

/** The part of the source its window shows, as fractions of the source. Above 1 means bars. */
fun visiblePart(clip: Clip, source: Source, canvas: Canvas): Pair<Float, Float> {
    val place = clip.placement ?: Placement(fill = false)
    val ratio = source.width.toFloat() / source.height / (place.w * canvas.width / (place.h * canvas.height))
    val across = if (clip.crop != null || place.fill) min(1f, 1 / ratio) else max(1f, 1 / ratio)
    val zoom = clip.crop?.zoom ?: 1f
    return across / zoom to across * ratio / zoom
}

private const val VERTEX = """
attribute vec4 aPosition;
varying vec2 vUv;
void main() { gl_Position = aPosition; vUv = vec2(aPosition.x, -aPosition.y) * 0.5 + 0.5; }
"""

// vUv has its origin at the top left of the canvas. Colours stay in display RGB, which is what the looks were made for.
private const val FRAGMENT = """
precision highp float;
varying vec2 vUv;
uniform sampler2D uFrame;
uniform sampler2D uLut;
uniform vec4 uWindow;   // x, y, width, height on the canvas
uniform vec4 uEdges;    // hidden left, top, right, bottom of the window
uniform vec4 uMap;      // centre x, y and size of the visible part of the source
uniform vec4 uTurn;     // cosine, sine, window aspect, flip flags
uniform vec2 uFlip;
uniform vec4 uTone;     // exposure, contrast, highlights, shadows
uniform vec3 uColor;    // saturation, warmth, tint
uniform vec2 uLook;     // LUT size (0 for none), strength
uniform vec4 uMove;     // mode, progress, is the upper picture, hard edge
uniform vec4 uMix;      // colour rgb, amount
uniform vec2 uDirection;
uniform float uStrength;
uniform float uFlatten;

vec4 picture(vec2 uv) {
  vec2 p = (uv - uWindow.xy) / uWindow.zw;
  if (p.x < uEdges.x || p.y < uEdges.y || p.x > 1.0 - uEdges.z || p.y > 1.0 - uEdges.w) return vec4(0.0);
  p = (p - 0.5) * uFlip;
  p.x *= uTurn.z;
  p = vec2(p.x * uTurn.x + p.y * uTurn.y, p.y * uTurn.x - p.x * uTurn.y);
  p.x /= uTurn.z;
  vec2 s = uMap.xy + p * uMap.zw;
  if (s.x < 0.0 || s.y < 0.0 || s.x > 1.0 || s.y > 1.0) return vec4(0.0);
  return vec4(texture2D(uFrame, vec2(s.x, 1.0 - s.y)).rgb, 1.0);
}
vec3 slice(vec3 c, float b) {
  float n = uLook.x;
  return texture2D(uLut, vec2((c.r * (n - 1.0) + 0.5) / n, (b * n + c.g * (n - 1.0) + 0.5) / (n * n))).rgb;
}
vec3 graded(vec3 c) {
  c = pow(max(c, 0.0), vec3(2.2)) * exp2(uTone.x);
  c *= vec3(1.0 + 0.3 * uColor.y, 1.0 - 0.2 * uColor.z, 1.0 - 0.3 * uColor.y);
  c = pow(max(c, 0.0), vec3(1.0 / 2.2));
  float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
  c += uTone.z * 0.35 * smoothstep(0.35, 1.0, y) * c + uTone.w * 0.35 * (1.0 - smoothstep(0.0, 0.6, y)) * sqrt(max(c, 0.0));
  c = 0.5 + (c - 0.5) * (1.0 + uTone.y * 0.6);
  y = dot(c, vec3(0.2126, 0.7152, 0.0722));
  c = clamp(y + (c - y) * (1.0 + uColor.x), 0.0, 1.0);
  if (uLook.x > 0.0) {
    float z = c.b * (uLook.x - 1.0);
    vec3 mapped = mix(slice(c, floor(z)), slice(c, min(floor(z) + 1.0, uLook.x - 1.0)), fract(z));
    c = mix(c, mapped, uLook.y);
  }
  return c;
}
void main() {
  float mode = uMove.x, p = uMove.y, alpha = 1.0;
  vec4 c;
  if (mode == 3.0) {
    c = vec4(0.0);
    float blur = sin(p * 3.14159) * 0.25;
    vec2 travel = uDirection * p * 0.5;
    for (int i = 0; i < 24; i++) {
      vec2 uv = vUv - travel + uDirection * blur * (float(i) / 23.0 - 0.5);
      c += picture(vec2(1.0) - abs(mod(uv, 2.0) - 1.0));
    }
    c.rgb /= max(c.a, 0.001);
    c.a = min(1.0, c.a / 12.0);
  } else if (mode == 5.0) {
    c = vec4(0.0);
    float radius = sin(p * 3.14159) * uStrength * 0.09;
    for (int i = 0; i < 48; i++) {
      float a = float(i) * 2.39996;
      vec4 s = picture(vUv + vec2(cos(a), sin(a) * uWindow.z / uWindow.w * uTurn.z) * sqrt((float(i) + 0.5) / 48.0) * radius);
      // Bright points spread into discs, as they do through a lens.
      float w = s.a * (1.0 + 4.0 * pow(dot(s.rgb, vec3(0.333)), 4.0));
      c += vec4(s.rgb * w, w);
    }
    c = vec4(c.rgb / max(c.a, 0.001), min(1.0, c.a / 24.0));
  } else c = picture(vUv);
  c.rgb = graded(c.rgb);
  if (uMove.z > 0.5) {
    if (mode == 1.0) alpha = p;
    if (mode == 2.0) {
      float span = abs(uDirection.x) + abs(uDirection.y);
      float edge = dot(vUv - 0.5, uDirection) / span + 0.5;
      float soft = uMove.w > 0.5 ? 0.001 : 0.12;
      alpha = 1.0 - smoothstep(p * (1.0 + soft) - soft, p * (1.0 + soft), edge);
      if (uStrength < 0.0) alpha = smoothstep((1.0 - p) * (1.0 + soft) - soft, (1.0 - p) * (1.0 + soft), edge);
    }
    if (mode == 3.0 || mode == 4.0) alpha = step(0.5, p);
    if (mode == 5.0) alpha = smoothstep(0.3, 0.7, p);
  }
  if (uMix.a > 0.0) c = vec4(mix(c.rgb, uMix.rgb, uMix.a), max(c.a, uMix.a));
  c.a *= alpha;
  gl_FragColor = uFlatten > 0.5 ? vec4(c.rgb * c.a, 1.0) : c;
}
"""

private class ClipShader(private val effect: ClipEffect) : BaseGlShaderProgram(false, 1) {
    private val program = GlProgram(VERTEX, FRAGMENT).apply {
        setBufferAttribute("aPosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }
    private var clip = effect.live.edit.clip(effect.id)!!
    private var lutKey: Any? = null
    private var lutTexture = 0
    private var lutSize = 0

    override fun configure(inputWidth: Int, inputHeight: Int) = Size(effect.size.width, effect.size.height)

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val edit = effect.live.edit
        // The clip can be gone for a moment while a new composition is prepared.
        edit.clip(effect.id)?.let { clip = it }
        val grade = clip.grade ?: Grade()
        loadLut(grade)
        program.use()
        program.setSamplerTexIdUniform("uFrame", inputTexId, 0)
        program.setSamplerTexIdUniform("uLut", if (lutTexture == 0) inputTexId else lutTexture, 1)
        geometry()
        program.setFloatsUniform("uTone", floatArrayOf(grade.exposure, grade.contrast, grade.highlights, grade.shadows))
        program.setFloatsUniform("uColor", floatArrayOf(grade.saturation, grade.warmth, grade.tint))
        program.setFloatsUniform("uLook", floatArrayOf(lutSize.toFloat(), grade.amount))
        transition(edit, presentationTimeUs)
        program.setFloatUniform("uFlatten", if (effect.flatten) 1f else 0f)
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    private fun geometry() {
        val source = effect.live.sources.getValue(clip.source)
        val place = clip.placement ?: Placement(fill = false)
        val aspect = place.w * effect.size.width / (place.h * effect.size.height)
        val crop = clip.crop
        val (w, h) = visiblePart(clip, source, effect.size)
        val angle = Math.toRadians((crop?.rotation ?: 0f).toDouble())
        program.setFloatsUniform("uWindow", floatArrayOf(place.x - place.w / 2, place.y - place.h / 2, place.w, place.h))
        program.setFloatsUniform("uEdges", floatArrayOf(place.left, place.top, place.right, place.bottom))
        program.setFloatsUniform("uMap", floatArrayOf(crop?.x ?: .5f, crop?.y ?: .5f, w, h))
        program.setFloatsUniform("uTurn", floatArrayOf(cos(angle).toFloat(), sin(angle).toFloat(), aspect, 0f))
        program.setFloatsUniform("uFlip", floatArrayOf(if (clip.flipX) -1f else 1f, if (clip.flipY) -1f else 1f))
    }

    private fun transition(edit: Edit, time: Long) {
        var move = floatArrayOf(0f, 0f, 0f, 0f)
        val mix = floatArrayOf(0f, 0f, 0f, 0f)
        var direction = floatArrayOf(1f, 0f)
        var strength = 0f
        for (t in edit.transitions) {
            val incoming = t.right == clip.id
            if (!incoming && t.left != clip.id) continue
            val other = edit.clip(if (incoming) t.left else t.right)
            val begin = if (incoming) clip.start else clip.end - t.duration
            if (t.style == Style.FadeColor) {
                val length = if (other == null) t.duration else t.duration / 2
                val amount = if (incoming) 1 - (time - clip.start) / length.toFloat() else 1 - (clip.end - time) / length.toFloat()
                if (amount > 0) for (i in 0..3) mix[i] = if (i == 3) amount.coerceAtMost(1f) else (t.color shr (16 - 8 * i) and 255) / 255f
                continue
            }
            if (time < begin || time >= begin + t.duration) continue
            val p = (time - begin) / t.duration.toFloat()
            val angle = Math.toRadians(t.angle.toDouble())
            direction = floatArrayOf(cos(angle).toFloat(), sin(angle).toFloat())
            val tracks = edit.tracks()
            val upper = other == null || tracks.getValue(clip.id) < tracks.getValue(other.id)
            // The upper picture is revealed by its own progress: forward when incoming, backward when outgoing.
            var visible = if (incoming) p else 1 - p
            strength = t.strength
            when (t.style) {
                Style.Wipe -> strength = if (incoming) 1f else -1f
                Style.Flash -> visible = if (flashed(t, p) == incoming) 1f else 0f
                Style.Whip -> { visible = visible.coerceIn(0f, 1f); if (incoming) direction = direction.map { -it }.toFloatArray() }
                else -> {}
            }
            move = floatArrayOf(when (t.style) { Style.Dissolve -> 1f; Style.Wipe -> 2f; Style.Whip -> 3f; Style.Flash -> 4f; else -> 5f },
                visible, if (upper) 1f else 0f, if (t.hardEdge) 1f else 0f)
        }
        program.setFloatsUniform("uMove", move)
        program.setFloatsUniform("uMix", mix)
        program.setFloatsUniform("uDirection", direction)
        program.setFloatUniform("uStrength", strength)
    }

    private fun loadLut(grade: Grade) {
        val key: Any? = grade.lut ?: grade.look.takeIf { it != Look.Natural }
        if (key == lutKey) return
        lutKey = key
        // A missing imported LUT leaves the footage ungraded rather than failing the whole render.
        val lut = when (key) { null -> null; is Look -> lutFor(key); else -> runCatching { readCube(File(effect.live.folder, key as String)) }.getOrNull() }
        lutSize = lut?.size ?: 0
        if (lut == null) return
        if (lutTexture == 0) lutTexture = GlUtil.generateTexture()
        GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, lutTexture, GLES20.GL_LINEAR)
        val data = ByteBuffer.allocateDirect(lut.rgba.size).put(lut.rgba)
        data.rewind()
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, lut.size, lut.size * lut.size, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, data)
        GlUtil.checkGlError()
    }

    override fun release() {
        super.release()
        program.delete()
        if (lutTexture != 0) GlUtil.deleteTexture(lutTexture)
    }
}

/** Whether the incoming picture shows at [p]: brief glimpses that come closer together until the cut. */
fun flashed(t: Transition, p: Float): Boolean {
    val frames = max(1, (t.duration * 30 / SECOND).toInt())
    val now = min(frames - 1, (p * frames).toInt())
    if (now == frames - 1) return true
    val count = min(t.flashes, max(0, (frames - 1) / 2))
    var last = -2
    for (i in 1..count) {
        val u = i / (count + 1f)
        last = min(frames - 2 - 2 * (count - i), max(last + 2, ((1 - (1 - u).pow(2)) * (frames - 1)).roundToInt()))
        if (last == now) return true
    }
    return false
}

// ---------------------------------------------------------------- titles and images

private class TitleLayer(private val live: Live, private val size: Canvas) : BitmapOverlay() {
    private val scale = min(1f, 1920f / max(size.width, size.height))
    private val bitmaps = Array(2) { Bitmap.createBitmap((size.width * scale).roundToInt(), (size.height * scale).roundToInt(), Bitmap.Config.ARGB_8888) }
    private val settings = StaticOverlaySettings.Builder().setScale(size.width / bitmaps[0].width.toFloat(), size.height / bitmaps[0].height.toFloat()).build()
    private var shown: List<Overlay>? = null
    private var current = 0
    private val images = HashMap<String, Bitmap?>()

    override fun getOverlaySettings(presentationTimeUs: Long) = settings

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val wanted = live.edit.visibleOverlays(presentationTimeUs)
        if (wanted != shown) {
            shown = wanted
            current = 1 - current
            bitmaps[current].eraseColor(0)
            val canvas = android.graphics.Canvas(bitmaps[current])
            for (o in wanted) drawOverlay(canvas, o) { name -> images.getOrPut(name) { decodeImage(File(live.folder, name), 1920) } }
        }
        return bitmaps[current]
    }
}

/** Overlays at [time] with their fades already applied to the opacity. */
fun Edit.visibleOverlays(time: Long): List<Overlay> = overlaysAt(time).map { o ->
    val range = if (o.fade) overlayRange(o.id) else null
    if (range == null) o else {
        val length = min(SECOND / 3, (range.last - range.first) / 2).coerceAtLeast(1)
        o.copy(opacity = o.opacity * (min(time - range.first, range.last - time) / length.toFloat()).coerceIn(0f, 1f))
    }
}

/** Bounds on a canvas of this size, shared by rendering and touch. */
fun overlayBounds(o: Overlay, width: Int, height: Int, image: (String) -> Bitmap?): RectF {
    val (w, h) = if (o.image != null) {
        val b = image(o.image)
        val long = o.size * max(width, height)
        if (b == null) 0f to 0f else if (b.width > b.height) long to long * b.height / b.width else long * b.width / b.height to long
    } else textLayout(o, width, height).let { it.width + 2 * padding(o, width, height) to it.height + 2 * padding(o, width, height) }
    // Text and small images stay inside the frame; larger images may be cropped by it.
    fun centre(at: Float, part: Float, whole: Int) = if (part >= whole) at * whole else (at * whole).coerceIn(part / 2, whole - part / 2)
    val x = centre(o.x, w, width)
    val y = centre(o.y, h, height)
    return RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
}

private fun padding(o: Overlay, width: Int, height: Int) = o.size * min(width, height) * .3f

private fun textLayout(o: Overlay, width: Int, height: Int): StaticLayout {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    paint.textSize = max(4f, o.size * min(width, height))
    paint.typeface = Typeface.create(o.font.family, if (o.bold) Typeface.BOLD else Typeface.NORMAL)
    val text = o.text.ifEmpty { " " }
    val limit = (width * .94f - 2 * padding(o, width, height)).coerceAtLeast(1f)
    val natural = text.lines().maxOf { paint.measureText(it) }
    return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, min(limit, natural + 1).roundToInt()))
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
}

fun drawOverlay(canvas: android.graphics.Canvas, o: Overlay, image: (String) -> Bitmap?) {
    val bounds = overlayBounds(o, canvas.width, canvas.height, image)
    val alpha = (o.opacity * 255).roundToInt().coerceIn(0, 255)
    if (o.image != null) {
        image(o.image)?.let { canvas.drawBitmap(it, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }) }
        return
    }
    val layout = textLayout(o, canvas.width, canvas.height)
    val pad = padding(o, canvas.width, canvas.height)
    canvas.saveLayerAlpha(null, alpha)
    if (o.background != 0) canvas.drawRoundRect(bounds, pad * .6f, pad * .6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = o.background })
    canvas.translate(bounds.left + pad, bounds.top + pad)
    val paint = layout.paint
    if (o.outline) {
        paint.style = Paint.Style.STROKE; paint.strokeJoin = Paint.Join.ROUND; paint.strokeWidth = paint.textSize * .14f
        paint.color = if (luminance(o.color) > .4) 0xFF000000.toInt() else -1
        layout.draw(canvas)
        paint.style = Paint.Style.FILL
    } else if (o.shadow) paint.setShadowLayer(paint.textSize * .12f, 0f, paint.textSize * .04f, 0xE6000000.toInt())
    paint.color = o.color
    layout.draw(canvas)
    canvas.restore()
}

private fun luminance(color: Int) = ((color shr 16 and 255) * .3 + (color shr 8 and 255) * .59 + (color and 255) * .11) / 255

// ---------------------------------------------------------------- sound

/** Volume, fades, transitions, filters and beeps for one sound, always as stereo. */
private class SoundProcessor(private val live: Live, private val id: String) : BaseAudioProcessor() {
    private var position = 0L
    private var sound = live.edit.sound(id)!!
    private var seen: Edit? = null
    private var ramps: List<Ramp> = emptyList()
    private var stages = emptyArray<Biquad>()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, inputAudioFormat.encoding)
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        position = streamMetadata.positionOffsetUs * inputAudioFormat.sampleRate / SECOND
        seen = null
        stages = emptyArray()
    }

    private fun refresh() {
        val edit = live.edit
        if (edit === seen) return
        seen = edit
        edit.sound(id)?.let { sound = it }
        ramps = edit.ramps(sound)
        val filters = sound.filters.filter { it.enabled && it.kind != FilterKind.Denoise }
        // Keep the filter memory while a slider moves, so the sound doesn't click.
        stages = Array(filters.size) { i -> Biquad(filters[i], inputAudioFormat.sampleRate, stages.getOrNull(i)) }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        refresh()
        val channels = inputAudioFormat.channelCount
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        val out = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame)
        val rate = inputAudioFormat.sampleRate
        val samples = FloatArray(2)
        repeat(frames) {
            for (c in 0 until channels) {
                val v = if (float) inputBuffer.float else inputBuffer.short / 32768f
                if (c < 2) samples[c] = v
            }
            if (channels == 1) samples[1] = samples[0]
            for (stage in stages) for (c in 0..1) samples[c] = stage.run(samples[c], c)
            val time = position * SECOND.toDouble() / rate
            var gain = sound.gain
            for (r in ramps) gain *= r.at(time)
            var tone = 0.0
            if (sound.censors.isNotEmpty()) {
                val at = sound.from + time * sound.speed
                for (z in sound.censors) if (at >= z.from && at < z.to) { gain = 0f; tone = if (sound.muted) 0.0 else z.tone((at - z.from) / sound.speed / SECOND, (z.to - z.from) / sound.speed / SECOND, rate) }
            }
            for (c in 0..1) {
                val v = samples[c] * gain + tone.toFloat()
                if (float) out.putFloat(v) else out.putShort((v * 32767).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            position++
        }
        out.flip()
    }
}

/** A linear gain change over a local time range; [rising] goes from silence to full. */
class Ramp(val from: Double, val to: Double, val rising: Boolean) {
    fun at(time: Double): Float {
        val x = ((time - from) / max(1.0, to - from)).coerceIn(0.0, 1.0).toFloat()
        return if (rising) x else 1 - x
    }
}

/** Fades, the sound side of transitions, and a few milliseconds at hard cuts so they don't click. */
fun Edit.ramps(s: Sound): List<Ramp> = buildList {
    val length = s.length.toDouble()
    val picture = clips.find { c -> links.any { c.id in it && s.id in it } && abs(c.start - s.start) <= FRAME && abs(c.end - s.end) <= FRAME }
    val incoming = picture?.let { p -> transitions.find { it.right == p.id } }
    val outgoing = picture?.let { p -> transitions.find { it.left == p.id } }
    fun span(t: Transition) = if (t.style.overlaps || t.left == null || t.right == null) t.duration.toDouble() else t.duration / 2.0
    val click = 4000.0
    fun joined(a: Sound, b: Sound) = a.end == b.start && a.source == b.source && abs(a.to - b.from) < 1000 && a.gain == b.gain
    if (s.fadeIn > 0) add(Ramp(0.0, s.fadeIn.toDouble(), true))
    if (s.fadeOut > 0) add(Ramp(length - s.fadeOut, length, false))
    if (incoming != null) add(Ramp(0.0, span(incoming), true)) else if (sounds.none { joined(it, s) }) add(Ramp(0.0, click, true))
    if (outgoing != null) add(Ramp(length - span(outgoing), length, false)) else if (sounds.none { joined(s, it) }) add(Ramp(length - click, length, false))
}

private class Biquad(f: Filter, rate: Int, old: Biquad?) {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private val z1: DoubleArray = old?.z1 ?: DoubleArray(2)
    private val z2: DoubleArray = old?.z2 ?: DoubleArray(2)

    init {
        val w = 2 * PI * f.frequency.toDouble().coerceIn(20.0, rate * .45) / rate
        val c = cos(w)
        val s = sin(w)
        when (f.kind) {
            FilterKind.Gain -> b0 = 10.0.pow(f.amount / 20.0)
            FilterKind.LowCut -> {
                val alpha = s / (2 * sqrt(.5)); val a0 = 1 + alpha
                b0 = (1 + c) / 2 / a0; b1 = -(1 + c) / a0; b2 = b0; a1 = -2 * c / a0; a2 = (1 - alpha) / a0
            }
            else -> {
                val g = 10.0.pow(f.amount / 40.0); val alpha = s / 2; val a0 = 1 + alpha / g
                b0 = (1 + alpha * g) / a0; b1 = -2 * c / a0; b2 = (1 - alpha * g) / a0; a1 = b1; a2 = (1 - alpha / g) / a0
            }
        }
    }

    fun run(input: Float, channel: Int): Float {
        val y = b0 * input + z1[channel]
        z1[channel] = b1 * input - a1 * y + z2[channel]
        z2[channel] = b2 * input - a2 * y
        return y.toFloat()
    }
}

/** Phase comes from the time, so seeking and exporting give the same beep. Times are in seconds. */
fun Censor.tone(time: Double, duration: Double, rate: Int): Double {
    fun smooth(v: Double) = v.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
    val fade = min(duration / 2, .008).coerceAtLeast(1e-5)
    var envelope = smooth(time / fade) * smooth((duration - time) / fade)
    if (pulse) { val t = time % .25; envelope *= smooth(t / .008) * smooth((.18 - t) / .008) }
    val phase = 2 * PI * (time * frequency % 1)
    // Few enough harmonics to stay below the highest frequency the file can hold.
    val top = min(17, (rate * .45 / frequency).toInt()).coerceAtLeast(1)
    val value = when (wave) {
        Wave.Sine -> sin(phase)
        Wave.Square -> (1..top step 2).sumOf { sin(it * phase) / it } * .9
        Wave.Triangle -> (1..top step 2).sumOf { (if (it / 2 % 2 == 0) 1 else -1) * sin(it * phase) / (it * it) } * .81
    }
    return value * envelope * 10.0.pow(levelDb / 20.0)
}
