// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/** Reads src/test/resources/isp_vectors.txt, written by android/tools/gen_vectors.py. */
object Vectors {
    class Frame(val raw: ShortArray) {
        lateinit var rgb: ByteArray
        lateinit var sums: List<Long>
        lateinit var awbGain: Pair<Int, Int>
    }

    class Case(val name: String, val fields: Map<String, String>, val frames: List<Frame>) {
        private fun ints(key: String) = fields.getValue(key).split(" ").map { it.toInt() }
        val width get() = ints("size")[0]
        val height get() = ints("size")[1]
        val config: IspConfig get() {
            val c = ints("ctrl")[0]
            fun on(bit: Int) = c shr bit and 1 == 1
            return IspConfig(
                width, height, c and 3, ints("blc"), on(2), ints("dpc_thr")[0], on(3),
                ints("gain"), on(4), ints("ccm"), on(5), on(6))
        }
    }

    private val lines = checkNotNull(javaClass.getResourceAsStream("/isp_vectors.txt")).bufferedReader()
        .readLines().filterNot { it.startsWith("#") }.map { it.substringBefore(' ') to it.substringAfter(' ') }

    val lut = hex(lines.first { it.first == "lut" }.second)

    private val all: List<Case> = buildList {
        var i = lines.indexOfFirst { it.first == "case" }
        while (i < lines.size) {
            val name = lines[i++].second
            val fields = mutableMapOf<String, String>()
            val frames = mutableListOf<Frame>()
            while (i < lines.size && lines[i].first != "case") {
                val (key, value) = lines[i++]
                when (key) {
                    "raw" -> frames += Frame(hex(value).let { b ->
                        ShortArray(b.size / 2) { ((b[2 * it].toInt() shl 8) or (b[2 * it + 1].toInt() and 0xff)).toShort() }
                    })
                    "rgb" -> frames.last().rgb = hex(value)
                    "state" -> value.split(" ").map { it.toLong() }.let {
                        frames.last().sums = it.take(3)
                        frames.last().awbGain = Pair(it[3].toInt(), it[4].toInt())
                    }
                    else -> fields[key] = value
                }
            }
            add(Case(name, fields, frames))
        }
    }

    val stream = all.single { it.name == "stream" }
    val cases = all - stream

    fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
