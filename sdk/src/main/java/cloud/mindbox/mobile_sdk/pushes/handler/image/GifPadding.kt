package cloud.mindbox.mobile_sdk.pushes.handler.image

import java.nio.ByteBuffer

internal object GifPadding : AnimatedImagePadding() {

    private const val CANVAS_WIDTH_INDEX = 6
    private const val CANVAS_FLAGS_INDEX = 10
    private const val HEADER_SIZE = 13
    private const val EXTENSION_BLOCK = 0x21
    private const val EXTENSION_HEADER_SIZE = 2
    private const val FRAME_BLOCK = 0x2C
    private const val FRAME_LEFT_OFFSET = 1
    private const val FRAME_FLAGS_OFFSET = 9
    private const val FRAME_HEADER_SIZE = 11
    private const val COLOR_TABLE_FLAG = 0x80
    private const val COLOR_TABLE_SIZE_MASK = 0x07
    private const val BYTES_PER_COLOR = 3

    override fun ByteBuffer.widenCanvas(canvasWidth: Int, sideWidth: Int) {
        frameLeftIndexes().forEach { putShort(it, (unsignedShort(it) + sideWidth).toShort()) }
        putShort(CANVAS_WIDTH_INDEX, canvasWidth.toShort())
    }

    private fun ByteBuffer.frameLeftIndexes(): List<Int> {
        val indexes = mutableListOf<Int>()
        var index = HEADER_SIZE + colorTableSize(CANVAS_FLAGS_INDEX)
        while (index < limit()) {
            when (unsignedByte(index)) {
                EXTENSION_BLOCK -> index += EXTENSION_HEADER_SIZE
                FRAME_BLOCK -> {
                    indexes += index + FRAME_LEFT_OFFSET
                    index += FRAME_HEADER_SIZE + colorTableSize(index + FRAME_FLAGS_OFFSET)
                }
                else -> return indexes
            }
            index = endOfBlockData(index)
        }
        return indexes
    }

    private fun ByteBuffer.endOfBlockData(start: Int): Int {
        var index = start
        while (index < limit() && unsignedByte(index) != 0) index += unsignedByte(index) + 1
        return index + 1
    }

    private fun ByteBuffer.colorTableSize(flagsIndex: Int): Int {
        val flags = unsignedByte(flagsIndex)
        if (flags and COLOR_TABLE_FLAG == 0) return 0
        return BYTES_PER_COLOR shl ((flags and COLOR_TABLE_SIZE_MASK) + 1)
    }
}
