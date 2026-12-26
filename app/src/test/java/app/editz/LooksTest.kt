package app.editz

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LooksTest {
    @Test fun naturalIsIdentity() {
        val lut = lutFor(Look.Natural)
        val i = (32 + 33 * (16 + 33 * 0)) * 4
        assertEquals(listOf(255, 128, 0), (0..2).map { lut.rgba[i + it].toInt() and 255 })
    }

    @Test fun cubeFilesAreCheckedBeforeUse() {
        val body = (0 until 8).map { "${it and 1} ${it shr 1 and 1} ${it shr 2}" }
        val good = parseCube((listOf("TITLE \"x\"", "# note", "LUT_3D_SIZE 2", "DOMAIN_MIN 0 0 0") + body).asSequence())
        assertEquals(-1, good.rgba[7 * 4].toInt())
        for (bad in listOf(body, listOf("LUT_3D_SIZE 2") + body.drop(1), listOf("LUT_3D_SIZE 900"), listOf("LUT_3D_SIZE 2", "1 nan 0"), listOf("LUT_1D_SIZE 2")))
            assertThrows(IOException::class.java) { parseCube(bad.asSequence()) }
    }

    @Test fun pausesAreFoundInTheQuietParts() {
        val rms = FloatArray(300) { if (it in 100 until 200) .001f else .2f }
        val wave = Waveform(rms, rms)
        assertEquals(listOf(1.0 * SECOND..2.0 * SECOND), wave.pauses(0.0, 3.0 * SECOND, wave.quietDb(), .6 * SECOND))
        assertTrue(wave.pauses(0.0, 3.0 * SECOND, wave.quietDb(), 1.5 * SECOND).isEmpty())
    }

    @Test fun flashesEndOnTheIncomingPicture() {
        val t = Transition(left = "a", right = "b", style = Style.Flash, duration = SECOND, flashes = 3)
        val frames = (0 until 30).filter { flashed(t, (it + .5f) / 30) }
        assertEquals(4, frames.size); assertEquals(29, frames.last())
    }
}
