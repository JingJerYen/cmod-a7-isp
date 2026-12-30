// SPDX-License-Identifier: MIT
package cmoda7.ispcam.core

/**
 * Picks the still out of a stream of RAW images that may begin with leftovers
 * of the preview. Those are older than the still, whose time is only known
 * once its exposure has started, possibly after the first images came in.
 * It never holds more than one image, needs one more while it decides, and
 * closes what it does not pass on. Not thread-safe.
 *
 * @param take says whether it took the image over
 */
class StillFilter<T : AutoCloseable>(private val timeOf: (T) -> Long, private val take: (T) -> Boolean) {
    private var startedAt: Long? = null
    private var waiting: T? = null

    fun onImage(image: T) {
        val start = startedAt
        if (start == null) {
            waiting?.close()
            waiting = image
        } else if (timeOf(image) < start || !take(image)) {
            image.close()
        }
    }

    fun onStarted(time: Long) {
        startedAt = time
        waiting?.let(::onImage)
        waiting = null
    }

    /** Nobody wants the still any more. */
    fun giveUp() = onStarted(Long.MAX_VALUE)
}
