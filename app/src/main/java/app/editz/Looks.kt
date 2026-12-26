package app.editz

import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** An RGB cube, red fastest, stored as opaque RGBA bytes. */
class Lut(val size: Int, val rgba: ByteArray)

fun look(look: Look, r: Double, g: Double, b: Double): DoubleArray {
    val c = doubleArrayOf(r, g, b)
    val luma = r * .2126 + g * .7152 + b * .0722
    fun each(f: (Double) -> Double) { for (i in 0..2) c[i] = f(c[i]) }
    when (look) {
        Look.Natural -> {}
        Look.Warm -> { c[0] = r.pow(.92); c[2] = b.pow(1.10) }
        Look.Cool -> { c[0] = r.pow(1.08); c[2] = b.pow(.92) }
        Look.Mono -> each { luma }
        Look.Cinema -> {
            each { (.5 + (it - .5) * 1.12).coerceIn(0.0, 1.0) }
            c[0] += .035 * luma; c[1] += .012 * (1 - luma); c[2] += .035 * (1 - luma)
            each { luma + (it - luma) * .85 }
        }
        Look.Portrait -> {
            each { luma + (it - luma) * .92 }
            c[0] += .018 * luma * (1 - luma); c[2] -= .025 * luma * (1 - luma)
            each { it * .95 + .025 }
        }
        Look.Daylight -> { each { .5 + (it - .5) * 1.04 }; each { luma + (it - luma) * 1.08 } }
        Look.GoldenHour -> {
            c[0] += .12 * luma * (1 - luma); c[1] += .025 * luma; c[2] *= .86
            each { max(0.0, it).pow(.95) }
        }
        Look.MutedFilm -> { each { .055 + .89 * (luma + (it - luma) * .72) }; c[2] += .018 * (1 - luma) }
        Look.RichContrast -> each { val x = it.coerceIn(0.0, 1.0); x * x * (3 - 2 * x) * .55 + x * .45 }
        Look.Pastel -> each { .075 + .88 * max(0.0, luma + (it - luma) * .65).pow(.91) }
        Look.Night -> { each { max(0.0, it * .94 - .012) }; c[2] += .045 * (1 - luma); c[1] += .012 * (1 - luma) }
        Look.Silver -> { val y = max(0.0, r * .3 + g * .6 + b * .1).pow(.92); c[0] = y * .98; c[1] = y; c[2] = min(1.0, y * 1.015) }
        Look.Ink -> { val y = ((luma - .08) / .84).coerceIn(0.0, 1.0); each { y * y * (3 - 2 * y) } }
    }
    return c
}

private fun ByteArray.put(i: Int, r: Double, g: Double, b: Double) {
    this[i * 4] = (r.coerceIn(0.0, 1.0) * 255).roundToInt().toByte()
    this[i * 4 + 1] = (g.coerceIn(0.0, 1.0) * 255).roundToInt().toByte()
    this[i * 4 + 2] = (b.coerceIn(0.0, 1.0) * 255).roundToInt().toByte()
    this[i * 4 + 3] = -1
}

fun lutFor(look: Look): Lut {
    val n = 33
    val data = ByteArray(n * n * n * 4)
    for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
        val c = look(look, r / (n - 1.0), g / (n - 1.0), b / (n - 1.0))
        data.put(r + n * (g + n * b), c[0], c[1], c[2])
    }
    return Lut(n, data)
}

/** Read a 3D .cube file. Anything malformed is refused instead of guessed. */
fun parseCube(lines: Sequence<String>): Lut {
    var size = 0
    var data = ByteArray(0)
    var n = 0
    for (raw in lines) {
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty() || line.startsWith("TITLE")) continue
        val words = line.split(Regex("\\s+"))
        when {
            words[0] == "LUT_3D_SIZE" -> {
                size = words.getOrNull(1)?.toIntOrNull() ?: 0
                if (size !in 2..64) throw IOException(tr("This LUT's size isn't supported (2 to 64)"))
                data = ByteArray(size * size * size * 4)
            }
            words[0] == "LUT_1D_SIZE" -> throw IOException(tr("1D LUTs aren't supported"))
            words[0] == "DOMAIN_MIN" || words[0] == "DOMAIN_MAX" ->
                if (words.drop(1).any { it.toDoubleOrNull() != if (words[0] == "DOMAIN_MIN") 0.0 else 1.0 }) throw IOException(tr("Only 0 to 1 LUTs are supported"))
            else -> {
                val v = words.mapNotNull { it.toDoubleOrNull() }
                if (size == 0 || v.size != 3 || v.any { !it.isFinite() } || n >= size * size * size) throw IOException(tr("This isn't a valid .cube file"))
                data.put(n++, v[0], v[1], v[2])
            }
        }
    }
    if (size == 0 || n != size * size * size) throw IOException(tr("This .cube file is incomplete"))
    return Lut(size, data)
}

fun readCube(file: File): Lut = file.useLines { parseCube(it) }
