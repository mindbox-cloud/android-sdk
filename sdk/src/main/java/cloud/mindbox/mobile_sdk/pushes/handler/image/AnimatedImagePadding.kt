package cloud.mindbox.mobile_sdk.pushes.handler.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal abstract class AnimatedImagePadding {

    private companion object {
        const val MAX_CANVAS_WIDTH = 4096
        const val MAX_CANVAS_PIXELS = 4096 * 2690
    }

    fun addTransparentSides(
        image: ByteArray,
        imageWidth: Int,
        imageHeight: Int,
        areaWidth: Int,
        areaHeight: Int,
    ): Boolean {
        val wholeImageWidth = (imageHeight * areaWidth + areaHeight - 1) / areaHeight
        val paddedWidth = minOf(wholeImageWidth, MAX_CANVAS_WIDTH, MAX_CANVAS_PIXELS / imageHeight)
        val sideWidth = (paddedWidth - imageWidth) / 2
        if (sideWidth <= 0) return false
        ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN).widenCanvas(paddedWidth, sideWidth)
        return true
    }

    protected abstract fun ByteBuffer.widenCanvas(canvasWidth: Int, sideWidth: Int)

    protected fun ByteBuffer.unsignedByte(index: Int): Int = get(index).toInt() and 0xFF

    protected fun ByteBuffer.unsignedShort(index: Int): Int = getShort(index).toInt() and 0xFFFF
}
