// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

import kotlin.math.abs
import kotlin.math.floor

/** Register values that belong to one RAW frame. */
class Tuning(
    val blc: List<Int>,                                 // R, Gr, Gb, B
    val gain: List<Int>,                                // R, G, B (U4.8)
    val ccm: List<Int>,                                 // S3.8, row-major
    /** Where the values came from. */
    val blcSource: String,
    val gainSource: String,
    val ccmSource: String,
)

/**
 * What the camera says about a frame. Everything but the CFA and the white
 * level may be missing.
 */
class CaptureColour(
    val bayer: Int,
    val whiteLevel: Int,
    /** Black levels of the top-left 2x2 block in reading order. */
    val dynamicBlack: List<Float>? = null,
    val staticBlack: List<Int>? = null,
    /** Red, green in red rows, green in blue rows, blue. */
    val wbGains: List<Float>? = null,
    /** Sensor R, G, B values of a neutral surface. */
    val neutralPoint: List<Float>? = null,
    /** Sensor RGB to linear sRGB after white balance, row-major. */
    val transform: List<Float>? = null,
)

object Registers {
    fun from(c: CaptureColour): Tuning {
        val (black, blcSource) = when {
            usable(c.dynamicBlack, 4) -> c.dynamicBlack!!.map { it.toDouble() } to "SENSOR_DYNAMIC_BLACK_LEVEL"
            c.staticBlack?.size == 4 -> c.staticBlack.map { it.toDouble() } to "SENSOR_BLACK_LEVEL_PATTERN"
            else -> List(4) { 0.0 } to "missing, using 0"
        }
        val fromGains = c.wbGains?.takeIf { usable(it, 4) }?.let { gains(it[0], (it[1] + it[2]) / 2, it[3]) }
        val fromNeutral = c.neutralPoint?.takeIf { usable(it, 3) }
            ?.let { gains(1 / it[0], 1 / it[1], 1 / it[2]) }
        val (gain, gainSource) = when {
            fromGains != null -> fromGains to "COLOR_CORRECTION_GAINS"
            fromNeutral != null -> fromNeutral to "SENSOR_NEUTRAL_COLOR_POINT"
            else -> listOf(256, 256, 256) to "missing, using 1.0"
        }
        val matrix = c.transform?.let(::ccm)
        return Tuning(
            blc = blc(black, c.bayer, c.whiteLevel), gain = gain, ccm = matrix ?: IspConfig.IDENTITY_CCM,
            blcSource = blcSource, gainSource = gainSource,
            ccmSource = when {
                matrix != null -> "COLOR_CORRECTION_TRANSFORM"
                c.transform != null -> "COLOR_CORRECTION_TRANSFORM unusable, using identity"
                else -> "missing, using identity"
            })
    }

    private fun usable(v: List<Float>?, n: Int) = v != null && v.size == n && v.all { it.isFinite() && it >= 0 }

    /** From reading order of the 2x2 block to the register order R, Gr, Gb, B, in 10-bit units. */
    fun blc(readingOrder: List<Double>, bayer: Int, whiteLevel: Int): List<Int> {
        val out = IntArray(4)
        for (i in 0..3)
            out[cfaSite(i and 1, i shr 1, bayer)] =
                Math.round(readingOrder[i] * RAW_MAX / whiteLevel).toInt().coerceIn(0, RAW_MAX)
        return out.toList()
    }

    /** U4.8, relative to green. Null if the numbers make no sense. */
    private fun gains(r: Float, g: Float, b: Float): List<Int>? {
        val rel = listOf(r / g, 1f, b / g)
        if (rel.any { !it.isFinite() || it <= 0 }) return null
        return rel.map { Math.round(it * 256).coerceIn(1, 4095) }
    }

    /** S3.8 with rows that sum to exactly 256, so that grey stays grey. Null if not representable. */
    fun ccm(m: List<Float>): List<Int>? {
        if (m.size != 9) return null
        return m.chunked(3).flatMap { roundRow(it) ?: return null }
    }

    private fun roundRow(row: List<Float>): List<Int>? {
        val sum = row.sumOf { it.toDouble() }
        if (!sum.isFinite() || abs(sum - 1) > 0.5) return null      // not a white-preserving matrix
        val exact = row.map { it / sum * 256 }
        val out = exact.map { floor(it).toInt() }.toIntArray()
        // hand the missing units to the entries that lost most by rounding down
        val order = exact.indices.sortedByDescending { exact[it] - out[it] }
        for (i in 0 until 256 - out.sum()) out[order[i]]++
        return out.toList().takeIf { r -> r.all { it in -2048..2047 } }
    }
}
