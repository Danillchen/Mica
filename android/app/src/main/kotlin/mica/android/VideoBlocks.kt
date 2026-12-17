package mica.android

import java.io.IOException

/** Small read-through window for the video extractor. Keep recent seeks off the network. */
internal class VideoBlocks(
    val length: Long,
    private val blockSize: Int = 128 * 1024,
    private val capacity: Int = 32,
    private val readBlock: (Long, ByteArray) -> Unit
) {
    init { require(length > 0 && blockSize > 0 && capacity > 0) }

    private val recent = LinkedHashMap<Long, ByteArray>(capacity, .75f, true)

    @Synchronized
    fun read(position: Long, target: ByteArray, offset: Int, count: Int): Int {
        if (position < 0 || offset < 0 || count < 0 || offset > target.size - count) {
            throw IOException("Invalid video read")
        }
        if (count == 0) return 0
        if (position >= length) return -1
        val n = minOf(count.toLong(), length - position).toInt()
        var copied = 0
        while (copied < n) {
            val point = position + copied
            val start = point - point % blockSize
            val bytes = recent[start] ?: run {
                val fresh = ByteArray(minOf(blockSize.toLong(), length - start).toInt())
                readBlock(start, fresh)
                recent[start] = fresh
                if (recent.size > capacity) recent.remove(recent.keys.first())
                fresh
            }
            val begin = (point - start).toInt()
            val take = minOf(bytes.size - begin, n - copied)
            bytes.copyInto(target, offset + copied, begin, begin + take)
            copied += take
        }
        return n
    }

    @Synchronized fun clear() = recent.clear()
}
