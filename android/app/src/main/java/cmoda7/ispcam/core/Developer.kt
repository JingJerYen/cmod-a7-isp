// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/** A RAW frame with everything needed to turn it into a picture. */
class Shot(
    val mosaic: Mosaic,
    /** The same scene in small, for the ISP's white balance loop. */
    val thumbnail: Mosaic,
    val tuning: Tuning,
    /** Clockwise turn that makes the picture upright: 0, 90, 180 or 270. */
    val rotation: Int,
)

/** Outcome of comparing the board's bytes with the model's. */
class Check(val compared: Int, val different: Int, val firstDifferent: Int) {
    val identical get() = different == 0

    operator fun plus(o: Check) = Check(
        compared + o.compared, different + o.different,
        if (firstDifferent >= 0) firstDifferent else if (o.firstDifferent >= 0) compared + o.firstDifferent else -1)

    companion object {
        fun compare(got: ByteArray, expected: ByteArray): Check {
            require(got.size == expected.size)
            val different = got.indices.count { got[it] != expected[it] }
            return Check(got.size, different, if (different == 0) -1 else got.indices.first { got[it] != expected[it] })
        }
    }
}

class Developed(
    val rgb: ByteArray, val config: IspConfig, val check: Check?,
    val statuses: List<Int>, val extraBytes: Int,
)

/** Runs a [Shot] through the ISP at the other end of an [IspLink]. */
class Developer(private val link: IspLink) {
    interface Listener {
        fun onProgress(received: Int, total: Int) {}
        fun onChecking() {}
    }

    /**
     * With [ispAwb] the board first finds the gains itself: its grey-world loop
     * moves a step per frame, so a thumbnail is sent [AWB_PASSES] times before
     * the real frame goes through once with the gains it arrived at.
     */
    fun develop(shot: Shot, ispAwb: Boolean, check: Boolean, listener: Listener = object : Listener {}): Developed {
        val total = resultBytes(shot.mosaic, shot.thumbnail, ispAwb)
        var done = 0
        val statuses = mutableListOf<Int>()
        var extra = 0
        var checked: Check? = null

        fun pass(m: Mosaic, awb: Boolean, gain: List<Int>, repeat: Int): Pair<IspConfig, IspLink.Result> {
            val cfg = config(m, shot.tuning).copy(awbEn = awb, gain = gain)
            val r = link.process(cfg, m.data, repeat) { listener.onProgress(done + it, total) }
            done += r.rgb.size
            statuses += r.status
            extra += r.extraBytes
            if (check) {
                listener.onChecking()
                val model = IspModel(cfg)
                for (i in 0 until repeat) {
                    val size = cfg.pixels * 3
                    val c = Check.compare(r.rgb.copyOfRange(i * size, (i + 1) * size), model.process(m.data))
                    checked = checked?.plus(c) ?: c
                }
            }
            return cfg to r
        }

        var gain = shot.tuning.gain
        if (ispAwb) {
            val (r, b) = pass(shot.thumbnail, true, listOf(256, 256, 256), AWB_PASSES).second.awbGain
            gain = listOf(r, 256, b)
        }
        val (cfg, result) = pass(shot.mosaic, false, gain, 1)
        return Developed(result.rgb, cfg, checked, statuses, extra)
    }

    companion object {
        const val AWB_PASSES = 24
        const val THUMB_WIDTH = 80
        const val THUMB_HEIGHT = 60

        fun config(m: Mosaic, t: Tuning) =
            IspConfig(width = m.width, height = m.height, bayer = m.bayer, blc = t.blc, gain = t.gain, ccm = t.ccm)

        private fun resultBytes(frame: Mosaic, thumb: Mosaic, ispAwb: Boolean) =
            3 * (frame.data.size + if (ispAwb) thumb.data.size * AWB_PASSES else 0)

        /** Transfer time of a [width] x [height] picture. */
        fun seconds(width: Int, height: Int, ispAwb: Boolean) = Protocol.transferSeconds(width, height) +
            if (ispAwb) Protocol.transferSeconds(THUMB_WIDTH, THUMB_HEIGHT, AWB_PASSES) else 0.0
    }
}
