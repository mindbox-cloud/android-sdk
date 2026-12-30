package cloud.mindbox.mobile_sdk.pushes.handler.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object GifPadding {

    private const val MAX_CANVAS_WIDTH = 4096
    private const val MAX_CANVAS_PIXELS = 4096 * 2690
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

    fun addTransparentSides(
        gif: ByteArray,
        imageWidth: Int,
        imageHeight: Int,
        areaWidth: Int,
        areaHeight: Int,
    ): Boolean {
        val wholeImageWidth = (imageHeight * areaWidth + areaHeight - 1) / areaHeight
        val paddedWidth = minOf(wholeImageWidth, MAX_CANVAS_WIDTH, MAX_CANVAS_PIXELS / imageHeight)
        val sideWidth = (paddedWidth - imageWidth) / 2
        if (sideWidth <= 0) return false
        with(ByteBuffer.wrap(gif).order(ByteOrder.LITTLE_ENDIAN)) {
            frameLeftIndexes().forEach { putShort(it, (unsignedShort(it) + sideWidth).toShort()) }
            putShort(CANVAS_WIDTH_INDEX, paddedWidth.toShort())
        }
        return true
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

    private fun ByteBuffer.unsignedByte(index: Int): Int = get(index).toInt() and 0xFF

    private fun ByteBuffer.unsignedShort(index: Int): Int = getShort(index).toInt() and 0xFFFF
}
