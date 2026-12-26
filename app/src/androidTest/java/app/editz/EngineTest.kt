@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)

package app.editz

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Exports real edits and measures the resulting pixels and samples. */
class EngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.cacheDir, "engine").apply { deleteRecursively(); File(this, "cache").mkdirs() }
    private val sources = HashMap<String, Source>()
    private val size = Canvas(640, 360)

    private fun photo(id: String, color: Int) {
        File(folder, "$id.png").outputStream().use { Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        sources[id] = describe(File(folder, "$id.png"), id, id, true)
    }

    @Before fun media() {
        photo("red", Color.RED); photo("blue", Color.BLUE); photo("grey", Color.rgb(128, 128, 128))
        File(folder, "v.mp4").outputStream().use { instrumentation.context.assets.open("fixture.mp4").copyTo(it) }
        sources["v"] = describe(File(folder, "v.mp4"), "v", "v", false)
    }

    private fun photos(vararg ids: String) = Edit(canvas = size).paste(clipsFor(ids.map(sources::getValue)), 0).first

    private fun export(edit: Edit): File {
        val out = File(folder, "out-${System.nanoTime()}.mp4")
        val done = CountDownLatch(1)
        var failure: Exception? = null
        instrumentation.runOnMainSync {
            Transformer.Builder(context).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) = done.countDown()
                override fun onError(composition: Composition, result: ExportResult, exception: ExportException) { failure = exception; done.countDown() }
            }).build().start(compose(context, Live(edit, folder, sources), size), out.path)
        }
        assertTrue("export timed out", done.await(50, TimeUnit.SECONDS))
        failure?.let { throw it }
        return out
    }

    private fun frame(file: File, time: Double): Bitmap = MediaMetadataRetriever().run {
        setDataSource(file.path)
        getFrameAtTime((time * SECOND).toLong(), MediaMetadataRetriever.OPTION_CLOSEST)!!.also { release() }
    }
    private fun assertColor(want: Int, bitmap: Bitmap, x: Float = .5f, y: Float = .5f) {
        val got = bitmap.getPixel((x * bitmap.width).toInt().coerceAtMost(bitmap.width - 1), (y * bitmap.height).toInt().coerceAtMost(bitmap.height - 1))
        fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)
        assertTrue("want ${hex(want)}, got ${hex(got)}", listOf(0, 8, 16).all { abs((want shr it and 255) - (got shr it and 255)) < 40 })
    }
    private fun seconds(file: File) = MediaMetadataRetriever().run { setDataSource(file.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong().also { release() } / 1000.0 }
    private fun rms(file: File): Waveform = Waveform.load(file, folder)

    @Test fun dissolveMixesBothPicturesAndShortensTheProject() {
        val e = photos("red", "blue")
        val (a, b) = e.clips.sortedBy { it.start }.map { it.id }
        val out = export(e.setTransition(a, b, Transition(left = a, right = b, duration = SECOND)))
        assertEquals(5.0, seconds(out), .1)
        assertColor(Color.RED, frame(out, 1.0)); assertColor(Color.rgb(128, 0, 128), frame(out, 2.5)); assertColor(Color.BLUE, frame(out, 4.0))
    }

    @Test fun fadeThroughColourKeepsTheLength() {
        val e = photos("red", "blue")
        val (a, b) = e.clips.sortedBy { it.start }.map { it.id }
        val out = export(e.setTransition(a, b, Transition(left = a, right = b, style = Style.FadeColor, duration = SECOND, color = Color.WHITE)))
        assertEquals(6.0, seconds(out), .1)
        assertColor(Color.RED, frame(out, 1.0)); assertColor(Color.WHITE, frame(out, 3.0)); assertColor(Color.BLUE, frame(out, 5.0))
    }

    @Test fun wipeRevealsFromTheLeft() {
        val e = photos("red", "blue")
        val (a, b) = e.clips.sortedBy { it.start }.map { it.id }
        val out = frame(export(e.setTransition(a, b, Transition(left = a, right = b, style = Style.Wipe, duration = SECOND, hardEdge = true))), 2.5)
        assertColor(Color.BLUE, out, x = .2f); assertColor(Color.RED, out, x = .8f)
    }

    @Test fun placementShowsTheVideoBelowAndGapsAreBlack() {
        val base = photos("red")
        val e = base.copy(clips = base.clips + Clip(id = "top", source = "blue", start = SECOND, length = 3 * SECOND, layer = 5, silent = true,
            placement = Placement(x = .75f, y = .25f, w = .5f, h = .5f)))
        val out = export(e)
        val both = frame(out, 2.0)
        assertColor(Color.RED, frame(out, .5), x = .75f, y = .25f)
        assertColor(Color.BLUE, both, x = .75f, y = .25f); assertColor(Color.RED, both, x = .25f, y = .75f)
        assertColor(Color.BLACK, frame(out, 3.5), x = .25f, y = .75f); assertColor(Color.BLUE, frame(out, 3.5), x = .75f, y = .25f)
    }

    @Test fun gradesAndTitlesAreDrawn() {
        val e = photos("grey").let { p -> p.editClips(p.allIds) { it.copy(grade = Grade(exposure = 1f)) } }
            .setOverlay("t", Overlay(text = "I", color = Color.GREEN, background = Color.GREEN, size = .3f, y = .5f), SECOND..2 * SECOND)
        val out = export(e)
        assertColor(Color.rgb(175, 175, 175), frame(out, .5)); assertColor(Color.GREEN, frame(out, 1.5)); assertColor(Color.rgb(175, 175, 175), frame(out, 2.5))
    }

    @Test fun soundFollowsVolumeSpeedAndCensor() {
        val v = Edit(canvas = size).paste(clipsFor(listOf(sources.getValue("v"))), 0).first
        val short = v.removeRange(v.allIds, 4 * SECOND..v.duration).first
        val muted = short.split(2 * SECOND).first.let { s -> s.editSounds(setOf(s.sounds.maxBy { it.start }.id)) { it.copy(muted = true) } }
        val wave = rms(export(muted))
        val loud = wave.rms.slice(20..180).average()
        assertTrue("first half is audible: $loud", loud > .001)
        assertTrue("second half is silent", wave.rms.slice(215..380).average() < loud / 50)
        val beep = export(short.editSounds(short.allIds) { it.copy(muted = false, volumeDb = -60f, censors = listOf(Censor(from = 1.0 * SECOND, to = 2.0 * SECOND))) })
        val b = rms(beep).rms
        assertEquals("a -18 dB sine", .126 * .707, b.slice(120..180).average(), .015)
        assertTrue(b.slice(220..380).average() < .005)
        assertEquals(2.0, seconds(export(short.setSpeed(short.allIds, 2f))), .15)
    }

    @Test fun denoiserKeepsTimeAndRemovesNoise() {
        val out = File(folder, "clean.wav")
        denoise(File(folder, "v.mp4"), out, 0f) { false }
        val before = rms(File(folder, "v.mp4")).rms
        val same = rms(out).rms
        assertEquals("zero amount leaves the levels alone", before.slice(50..1500).average(), same.slice(50..1500).average(), .003)
        assertEquals(before.size.toDouble(), same.size.toDouble(), 6.0)
        val frame = FloatArray(480)
        val state = Denoiser.create()
        val random = java.util.Random(1)
        var level = 0.0
        repeat(300) { n -> for (i in frame.indices) frame[i] = random.nextGaussian().toFloat() * .05f; Denoiser.process(state, frame); if (n > 200) level += frame.sumOf { (it * it).toDouble() } }
        Denoiser.destroy(state)
        val left = Math.sqrt(level / (99 * 480))
        assertTrue("steady noise is reduced from .05 to $left", left < .025)
    }

    private inner class Preview(live: Live) {
        @Volatile var pixel = 0
        @Volatile var error: Exception? = null
        lateinit var player: androidx.media3.transformer.CompositionPlayer
        private val reader = android.media.ImageReader.newInstance(size.width, size.height, android.graphics.PixelFormat.RGBA_8888, 3)

        init {
            reader.setOnImageAvailableListener({ r ->
                r.acquireLatestImage()?.use { i ->
                    val p = i.planes[0]
                    val at = p.rowStride * size.height / 2 + p.pixelStride * size.width / 2
                    pixel = Color.rgb(p.buffer.get(at).toInt() and 255, p.buffer.get(at + 1).toInt() and 255, p.buffer.get(at + 2).toInt() and 255)
                }
            }, android.os.Handler(android.os.HandlerThread("reader").apply { start() }.looper))
            main { open(live) }
        }
        fun open(live: Live) {
            player = previewPlayer(context)
            player.addListener(object : androidx.media3.common.Player.Listener { override fun onPlayerError(x: androidx.media3.common.PlaybackException) { error = x } })
            player.setVideoSurface(reader.surface, androidx.media3.common.util.Size(size.width, size.height))
            player.setComposition(compose(context, live, size)); player.prepare()
        }
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun expect(what: String, color: Int) {
            fun near() = listOf(0, 8, 16).all { abs((color shr it and 255) - (pixel shr it and 255)) <= 40 }
            val limit = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < limit && !near()) Thread.sleep(20)
            error?.let { throw it }
            assertTrue("$what: got #%06X".format(pixel and 0xFFFFFF), near())
        }
    }

    private fun dissolve(): Pair<Live, String> {
        val e = photos("red", "blue")
        val (a, b) = e.clips.sortedBy { it.start }.map { it.id }
        return Live(e.setTransition(a, b, Transition(left = a, right = b, duration = SECOND)), folder, sources) to b
    }

    /** The preview must show the same picture as the export, after seeks and after live changes. */
    @Test fun previewShowsSeeksLiveChangesAndPlays() {
        val (live, b) = dissolve()
        val preview = Preview(live)
        with(preview) {
            expect("first frame", Color.RED)
            main { player.seekTo(2500) }; expect("inside the dissolve", Color.rgb(128, 0, 128))
            main { player.seekTo(4000) }; expect("second clip", Color.BLUE)
            main { live.edit = live.edit.editClips(setOf(b)) { it.copy(grade = Grade(look = Look.Mono)) }; player.redraw() }; expect("live grade", Color.rgb(18, 18, 18))
            main { player.release(); open(Live(photos("grey"), folder, sources)) }; expect("a new player on the same surface", Color.GRAY)
            var from = 0L; var to = 0L
            main { player.play(); from = player.currentPosition }
            Thread.sleep(1200)
            main { to = player.currentPosition; player.release() }
            error?.let { throw it }
            assertTrue("playback advances: $from to $to", to - from in 500..1600)
        }
    }

    @Test fun previewSurvivesFastSeeks() {
        with(Preview(dissolve().first)) {
            expect("first frame", Color.RED)
            repeat(12) { round ->
                repeat(8) { n -> main { player.seekTo((n * 613L + round * 97) % 4900) }; Thread.sleep(15) }
                val blue = round % 2 == 0
                main { player.seekTo(if (blue) 4000 else 1000) }; expect("round $round", if (blue) Color.BLUE else Color.RED)
            }
            main { player.seekTo(4700); player.play() }; Thread.sleep(1200)
            main { player.pause(); player.seekTo(1000) }; expect("after the end", Color.RED)
            main { player.release() }
        }
    }

    /** A split leaves a cut under the playhead, and a title often starts at zero. */
    @Test fun previewHandlesCutsAndTitlesAtThePlayhead() {
        val v = Edit(canvas = size).paste(clipsFor(listOf(sources.getValue("v"))), 0).first.split(4_790_123).first.split(6 * SECOND).first
        val live = Live(v, folder, sources)
        with(Preview(live)) {
            Thread.sleep(1500)
            main { player.seekTo(4790) }; Thread.sleep(1000)
            var at = 0L
            main { at = player.currentPosition }; assertEquals(4790.0, at.toDouble(), 2.0)
            main { player.play() }
            // Software decoding on an emulator can take seconds to start, so wait for progress, not for a clock.
            val limit = System.currentTimeMillis() + 12_000
            while (at < 6200 && System.currentTimeMillis() < limit) { Thread.sleep(100); main { val now = player.currentPosition; assertTrue("$at then $now", now >= at); at = now } }
            assertTrue("plays on across both cuts: $at", at >= 6200)
            main { player.release(); open(live) }; Thread.sleep(1000)
            main { live.edit = v.setOverlay("t", Overlay(text = "I", color = Color.GREEN, background = Color.GREEN, size = .3f, y = .5f), 0..3 * SECOND); player.redraw() }
            expect("a title at zero", Color.GREEN)
            main { player.release() }
        }
    }

    /** Real decoders on several tracks: seeking must never leave the player's thread waiting. */
    @Test fun previewWithLayeredVideosNeverHangs() {
        val v = Edit(canvas = size).paste(clipsFor(listOf(sources.getValue("v"))), 0).first.split(5 * SECOND).first
        val (a, b) = v.clips.sortedBy { it.start }.map { it.id }
        val e = v.setTransition(a, b, Transition(left = a, right = b, style = Style.Wipe))
        val top = e.copy(clips = e.clips + Clip(id = "top", source = "v", start = 4 * SECOND, length = 6 * SECOND, layer = 9, placement = Placement(.74f, .26f, .4f, .4f)))
        for ((what, edit) in listOf("transition" to e, "layer" to top)) with(Preview(Live(edit, folder, sources))) {
            fun ready(step: String) {
                val begin = System.currentTimeMillis()
                var state = 0
                // Software decoders on an emulator need seconds. This looks for a player that never recovers.
                while (state != 3 && System.currentTimeMillis() - begin < 15_000) { Thread.sleep(30); main { state = player.playbackState } }
                assertEquals("$what $step", 3, state)
            }
            ready("start")
            for (t in listOf(4540L, 4539, 4540, 900, 4600, 7000, 6999, 4540)) { main { player.seekTo(t) }; ready("seek $t") }
            var took = 0L
            main { val t = System.nanoTime(); player.release(); took = (System.nanoTime() - t) / 1_000_000 }
            assertTrue("$what: release took $took ms", took < 2000)
        }
    }
}
