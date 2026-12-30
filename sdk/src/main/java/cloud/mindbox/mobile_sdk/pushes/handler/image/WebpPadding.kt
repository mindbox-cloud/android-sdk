package cloud.mindbox.mobile_sdk.pushes.handler.image

import java.io.IOException
import java.nio.ByteBuffer

internal object WebpPadding : AnimatedImagePadding() {

    private const val RIFF_SIZE_INDEX = 4
    private const val FIRST_CHUNK_INDEX = 12
    private const val CANVAS_WIDTH_INDEX = 24
    private const val CHUNK_HEADER_SIZE = 8
    private const val CHUNK_SIZE_OFFSET = 4
    private const val FRAME_CHUNK = 0x464D4E41
    private const val PIXELS_PER_OFFSET_UNIT = 2
    private const val BITS_PER_SHORT = 16

    override fun ByteBuffer.widenCanvas(canvasWidth: Int, sideWidth: Int) {
        frameLeftIndexes().forEach { putUInt24(it, uint24(it) + sideWidth / PIXELS_PER_OFFSET_UNIT) }
        putUInt24(CANVAS_WIDTH_INDEX, canvasWidth - 1)
    }

    private fun ByteBuffer.frameLeftIndexes(): List<Int> {
        val indexes = mutableListOf<Int>()
        val end = minOf(getInt(RIFF_SIZE_INDEX) + CHUNK_HEADER_SIZE, limit())
        var index = FIRST_CHUNK_INDEX
        while (index < end) {
            if (getInt(index) == FRAME_CHUNK) indexes += index + CHUNK_HEADER_SIZE
            val size = getInt(index + CHUNK_SIZE_OFFSET)
            if (size < 0) throw IOException("WebP chunk of $size bytes at $index")
            index += CHUNK_HEADER_SIZE + size + size % 2
        }
        return indexes
    }

    private fun ByteBuffer.uint24(index: Int): Int = unsignedShort(index) or (unsignedByte(index + 2) shl BITS_PER_SHORT)

    private fun ByteBuffer.putUInt24(index: Int, value: Int) {
        putShort(index, value.toShort())
        put(index + 2, (value shr BITS_PER_SHORT).toByte())
    }
}
