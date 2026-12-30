// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import java.util.Random
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A synthetic RAW frame for trying the app without a RAW camera: a drawn scene
 * seen through the crude sensor model of tools/make_raw.py and web/sensor.js
 * (colour matrix, white balance, black level, noise, stuck pixels, mosaic).
 */
object TestPattern {
    private const val BLACK = 64
    private val WB = doubleArrayOf(1.86, 1.0, 1.52)
    private val CCM = listOf(1.64f, -0.52f, -0.12f, -0.27f, 1.56f, -0.29f, -0.08f, -0.62f, 1.70f)
    private val INVERSE = inverse(CCM.map { it.toDouble() })
    private const val DEFECTS = 0.0005

    /** Register values that undo the sensor model. */
    val tuning = Tuning(
        blc = List(4) { BLACK }, gain = WB.map { Math.round(it * 256).toInt() }, ccm = Registers.ccm(CCM)!!,
        blcSource = "test pattern", gainSource = "test pattern", ccmSource = "test pattern")

    fun mosaic(width: Int, height: Int, bayer: Int = 0): Mosaic {
        val rnd = Random(1)
        val full = RAW_MAX - BLACK
        val data = ShortArray(width * height) { i ->
            val x = i % width
            val y = i / width
            val rgb = scene((x + 0.5) / width, (y + 0.5) / height)
            val ch = intArrayOf(0, 1, 1, 2)[cfaSite(x, y, bayer)]
            val light = (0..2).sumOf { INVERSE[ch * 3 + it] * linear(rgb[it]) } / WB[ch]
            val v = light.coerceIn(0.0, 1.0) * full
            val noisy = v + rnd.nextGaussian() * sqrt(v * 0.25 + 2.0)
            Math.round(noisy + BLACK).toInt().coerceIn(0, RAW_MAX).toShort()
        }
        repeat((data.size * DEFECTS).toInt()) {
            data[rnd.nextInt(data.size)] = if (rnd.nextBoolean()) 0 else RAW_MAX.toShort()
        }
        return Mosaic(width, height, bayer, data)
    }

    /** sRGB colour (0..1) at relative position (u, v). */
    private fun scene(u: Double, v: Double): DoubleArray = when {
        v < 0.35 -> BARS[(u * BARS.size).toInt()]
        v < 0.5 -> DoubleArray(3) { (u * 16).toInt() / 15.0 }                   // grey steps
        u < 0.4 -> {                                                            // rings, ever finer
            val r = hypot((u - 0.2) * 4 / 3, v - 0.75)
            DoubleArray(3) { 0.5 + 0.35 * cos(900 * r * r) }
        }
        u < 0.7 -> {                                                            // fan of thin lines
            val a = Math.atan2(v - 0.5, u - 0.55)
            val dark = sin(a * 60) > 0
            doubleArrayOf(if (dark) 0.15 else 0.9, if (dark) 0.2 else 0.85, if (dark) 0.35 else 0.7)
        }
        else -> doubleArrayOf((u - 0.7) / 0.3, 0.45, (v - 0.5) / 0.5)           // smooth colours
    }

    private val BARS = listOf(
        doubleArrayOf(0.92, 0.92, 0.92), doubleArrayOf(0.85, 0.80, 0.15), doubleArrayOf(0.20, 0.72, 0.78),
        doubleArrayOf(0.25, 0.68, 0.25), doubleArrayOf(0.75, 0.25, 0.62), doubleArrayOf(0.78, 0.20, 0.18),
        doubleArrayOf(0.18, 0.28, 0.70), doubleArrayOf(0.08, 0.08, 0.08))

    private fun linear(s: Double) = if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)

    private fun inverse(m: List<Double>): List<Double> {
        val (a, b, c, d, e) = m
        val (f, g, h, i) = m.drop(5)
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        return listOf(
            e * i - f * h, c * h - b * i, b * f - c * e,
            f * g - d * i, a * i - c * g, c * d - a * f,
            d * h - e * g, b * g - a * h, a * e - b * d).map { it / det }
    }
}
