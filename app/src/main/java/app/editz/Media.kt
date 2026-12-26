package app.editz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

object Denoiser {
    init { System.loadLibrary("editz") }
    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(state: Long)
    @JvmStatic external fun process(state: Long, frame: FloatArray)
}

/** Copy picked media into [folder], then read what the timeline needs to know about it. */
fun importMedia(context: Context, uri: Uri, folder: File): Source {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: uri.lastPathSegment ?: tr("Media")
    val type = resolver.getType(uri).orEmpty()
    val id = newId()
    val extension = name.substringAfterLast('.', "").filter { it.isLetterOrDigit() }.take(5).ifEmpty { type.substringAfter('/', "bin").filter { it.isLetterOrDigit() } }
    val file = File(folder, "$id.$extension")
    try {
        (resolver.openInputStream(uri) ?: throw IOException(tr("Can't open %s", name))).use { input -> file.outputStream().use { input.copyTo(it) } }
        return describe(file, id, name, type.startsWith("image/"))
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

fun describe(file: File, id: String, name: String, image: Boolean): Source {
    if (image) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) throw IOException(tr("%s isn't a supported image", name))
        val turned = android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) >= 5
        val (w, h) = if (turned) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        return Source(id, name, file.name, Kind.PHOTO, 3 * SECOND, w, h)
    }
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(file.path)
        fun number(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0
        val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION) * 1000
        val video = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
        val audio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
        if (duration <= 0 || !video && !audio) throw IOException(tr("%s isn't a supported video or sound", name))
        val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
        val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
        val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
        return Source(id, name, file.name, if (video) Kind.VIDEO else Kind.AUDIO, duration, if (turned) h else w, if (turned) w else h, audio)
    } catch (e: RuntimeException) {
        throw IOException(tr("%s isn't a supported video or sound", name), e)
    } finally { r.release() }
}

/** Decode the first sound track to interleaved floats. [cancelled] is polled between buffers. */
fun decodeAudio(file: File, cancelled: () -> Boolean = { false }, onPcm: (samples: FloatArray, count: Int, channels: Int, rate: Int, timeUs: Long) -> Unit) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") } ?: return
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply { configure(format, null, null, 0); start() }
        val info = MediaCodec.BufferInfo()
        var ended = false
        var out = codec.outputFormat
        var samples = FloatArray(0)
        while (!cancelled()) {
            if (!ended) {
                val i = codec.dequeueInputBuffer(5000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    ended = n < 0
                    codec.queueInputBuffer(i, 0, max(0, n), max(0, extractor.sampleTime), if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    extractor.advance()
                }
            }
            val o = codec.dequeueOutputBuffer(info, 5000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) out = codec.outputFormat
            if (o < 0) continue
            val buffer = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
            buffer.position(info.offset).limit(info.offset + info.size)
            val float = out.containsKey(MediaFormat.KEY_PCM_ENCODING) && out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            val count = info.size / if (float) 4 else 2
            if (samples.size < count) samples = FloatArray(count)
            if (float) buffer.asFloatBuffer().get(samples, 0, count) else for (k in 0 until count) samples[k] = buffer.short / 32768f
            if (count > 0) onPcm(samples, count, out.getInteger(MediaFormat.KEY_CHANNEL_COUNT), out.getInteger(MediaFormat.KEY_SAMPLE_RATE), info.presentationTimeUs)
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}

/** Peak and RMS of the loudest channel for every 10 ms. */
class Waveform(val peaks: FloatArray, val rms: FloatArray) {
    companion object {
        const val BIN = 10_000L

        fun load(source: File, cache: File): Waveform {
            val file = File(cache, source.name + ".wave")
            if (file.exists() && file.length() % 8 == 0L) {
                val data = ByteBuffer.wrap(file.readBytes()).asFloatBuffer()
                val n = data.remaining() / 2
                return Waveform(FloatArray(n).also { data.get(it) }, FloatArray(n).also { data.get(it) })
            }
            val peaks = ArrayList<Float>()
            val rms = ArrayList<Float>()
            decodeAudio(source) { samples, count, channels, rate, time ->
                val frames = count / channels
                val perBin = rate / 100
                var f = 0
                while (f < frames) {
                    val bin = ((time + f * SECOND / rate) / BIN).toInt()
                    while (peaks.size <= bin) { peaks += 0f; rms += 0f }
                    val end = min(frames, f + perBin)
                    for (c in 0 until channels) {
                        var peak = 0f
                        var sum = 0f
                        for (k in f until end) { val v = samples[k * channels + c]; peak = max(peak, abs(v)); sum += v * v }
                        peaks[bin] = max(peaks[bin], peak)
                        rms[bin] = max(rms[bin], sqrt(sum / (end - f)))
                    }
                    f = end
                }
            }
            val bytes = ByteBuffer.allocate(peaks.size * 8)
            bytes.asFloatBuffer().put(peaks.toFloatArray()).put(rms.toFloatArray())
            file.writeBytesSafely(bytes.array())
            return Waveform(peaks.toFloatArray(), rms.toFloatArray())
        }
    }

    /** Room tone plus headroom, kept well below the stronger voice. */
    fun quietDb(): Float {
        if (rms.isEmpty()) return -38f
        val sorted = rms.sortedArray()
        fun db(p: Int) = 20 * log10(max(1e-8f, sorted[(sorted.size - 1) * p / 100]))
        return min(db(10) + 8, db(90) - 18).coerceIn(-56f, -27f).roundToInt().toFloat()
    }

    /** Quiet stretches of at least [minimum] inside a source range, in source time. */
    fun pauses(from: Double, to: Double, thresholdDb: Float, minimum: Double): List<ClosedFloatingPointRange<Double>> {
        val threshold = 10f.pow(thresholdDb / 20)
        val result = ArrayList<ClosedFloatingPointRange<Double>>()
        var begin = -1
        val last = min(rms.size, (to / BIN).toInt())
        for (i in max(0, (from / BIN).toInt())..last) {
            val quiet = i < last && rms[i] <= threshold
            if (quiet && begin < 0) begin = i
            if (!quiet && begin >= 0) {
                if ((i - begin) * BIN >= minimum) result += (begin * BIN).toDouble()..(i * BIN).toDouble()
                begin = -1
            }
        }
        return result
    }
}

fun File.writeBytesSafely(bytes: ByteArray) {
    val temp = File(parentFile, "$name.tmp")
    temp.outputStream().use { it.write(bytes); it.fd.sync() }
    java.nio.file.Files.move(temp.toPath(), toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
}

fun denoisedFile(source: Source, amount: Float, cache: File) = File(cache, "${source.id}-denoise-${(amount * 100).roundToInt()}.wav")

/** Run RNNoise over the whole source, so the model keeps its context across cuts. */
fun denoise(input: File, output: File, amount: Float, cancelled: () -> Boolean) {
    val temp = File(output.path + ".tmp")
    var states = LongArray(0)
    try {
        RandomAccessFile(temp, "rw").use { file ->
            file.setLength(0)
            file.write(ByteArray(44))
            var dry = emptyArray<FloatArray>()
            var previous = emptyArray<FloatArray>()
            var fill = 0
            var written = 0L
            var first = true
            val bytes = ByteBuffer.allocate(480 * 8 * 2).order(ByteOrder.LITTLE_ENDIAN)
            fun frame() {
                val wet = Array(dry.size) { c -> dry[c].copyOf().also { Denoiser.process(states[c], it) } }
                // The model answers one frame late, so mix it with the frame before and drop the first.
                if (!first) {
                    bytes.clear()
                    for (k in 0 until 480) for (c in dry.indices)
                        bytes.putShort(((previous[c][k] * (1 - amount) + wet[c][k] * amount) * 32767).roundToInt().coerceIn(-32768, 32767).toShort())
                    file.write(bytes.array(), 0, bytes.position())
                    written += bytes.position()
                }
                first = false
                previous = Array(dry.size) { dry[it].copyOf() }
                fill = 0
            }
            var position = 0.0
            var last = FloatArray(0)
            decodeAudio(input, cancelled) { samples, count, channels, rate, time ->
                val used = min(channels, 2)
                if (states.isEmpty()) {
                    states = LongArray(used) { Denoiser.create() }
                    dry = Array(used) { FloatArray(480) }
                    last = FloatArray(used)
                    // Keep a late-starting track aligned with the original file.
                    repeat((time * 48 / 1000).coerceIn(0, 48_000L * 60).toInt()) { for (c in 0 until used) dry[c][fill] = 0f; if (++fill == 480) frame() }
                }
                // shortcut: linear resampling to 48 kHz, use a windowed filter if 44.1 kHz voices sound dull.
                val step = rate / 48000.0
                val frames = count / channels
                while (position < frames) {
                    val i = position.toInt()
                    val t = (position - i).toFloat()
                    for (c in 0 until used) {
                        val b = samples[i * channels + c]
                        val a = if (i == 0) last[c] else samples[(i - 1) * channels + c]
                        dry[c][fill] = if (step == 1.0) b else a + (b - a) * t
                    }
                    if (++fill == 480) frame()
                    position += step
                }
                position -= frames
                if (frames > 0) for (c in 0 until used) last[c] = samples[(frames - 1) * channels + c]
            }
            if (cancelled()) throw InterruptedException()
            if (states.isEmpty()) throw IOException(tr("No sound to process"))
            repeat(2) { for (c in dry.indices) dry[c].fill(0f, fill, 480); frame() }
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt((written + 36).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1)
                .putShort(dry.size.toShort()).putInt(48000).putInt(48000 * 2 * dry.size).putShort((2 * dry.size).toShort()).putShort(16)
                .put("data".toByteArray()).putInt(written.toInt())
            file.seek(0)
            file.write(header.array())
        }
        if (!temp.renameTo(output)) throw IOException(tr("Can't save the processed sound"))
    } finally {
        states.forEach(Denoiser::destroy)
        temp.delete()
    }
}

/** Small frames for the filmstrip, decoded one at a time off the main thread. */
class Thumbnails(private val folder: File) {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val retrievers = LinkedHashMap<String, MediaMetadataRetriever>()

    fun cached(source: Source, time: Long): Bitmap? = cache.get(key(source, time))
    fun key(source: Source, time: Long) = "${source.id}@${if (source.kind == Kind.PHOTO) 0 else time}"

    @Synchronized fun load(source: Source, time: Long): Bitmap? {
        cached(source, time)?.let { return it }
        val file = File(folder, source.file)
        val h = 120
        val w = max(1, h * source.width / max(1, source.height))
        val bitmap = runCatching {
            if (source.kind == Kind.PHOTO) decodeImage(file, 240)
            else {
                val r = retrievers.getOrPut(source.id) {
                    if (retrievers.size >= 4) retrievers.remove(retrievers.keys.first())?.release()
                    MediaMetadataRetriever().apply { setDataSource(file.path) }
                }
                if (android.os.Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h)
                else r.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { Bitmap.createScaledBitmap(it, w, h, true) }
            }
        }.getOrNull() ?: return null
        cache.put(key(source, time), bitmap)
        return bitmap
    }

    @Synchronized fun release() { retrievers.values.forEach { it.release() }; retrievers.clear() }
}

/** Decode upright, no larger than about [limit] on its long side. */
fun decodeImage(file: File, limit: Int): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    options.inJustDecodeBounds = false
    options.inSampleSize = max(1, Integer.highestOneBit(max(1, max(options.outWidth, options.outHeight) / limit)))
    val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
    val degrees = when (android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> return bitmap }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, android.graphics.Matrix().apply { postRotate(degrees) }, true)
}
