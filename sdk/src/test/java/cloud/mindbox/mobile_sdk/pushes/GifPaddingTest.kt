package cloud.mindbox.mobile_sdk.pushes

import cloud.mindbox.mobile_sdk.pushes.handler.image.GifPadding
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GifPaddingTest {

    private val gif = twoFramesGif

    @Test
    fun `sides widen the canvas and move every frame to its middle, the rest of the file stays`() {
        assertArrayEquals(
            gif.withShorts(CANVAS_WIDTH to 8, FIRST_FRAME_LEFT to 2, SECOND_FRAME_LEFT to 2),
            padded(gif),
        )
    }

    @Test
    fun `a gif that already fills the width keeps its canvas`() {
        assertArrayEquals(gif, padded(gif, imageWidth = 9))
    }

    @Test
    fun `the canvas is rounded up, so the system has no height to crop`() {
        assertArrayEquals(
            gif.withShorts(CANVAS_WIDTH to 9, FIRST_FRAME_LEFT to 2, SECOND_FRAME_LEFT to 2),
            padded(gif, areaWidth = 201),
        )
    }

    private fun padded(
        bytes: ByteArray,
        imageWidth: Int = 4,
        imageHeight: Int = 4,
        areaWidth: Int = 200,
    ): ByteArray = bytes.copyOf().also {
        GifPadding.addTransparentSides(it, imageWidth, imageHeight, areaWidth, areaHeight = 100)
    }

    private fun ByteArray.withShorts(vararg values: Pair<Int, Int>): ByteArray = copyOf().also { copy ->
        val buffer = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { (index, value) -> buffer.putShort(index, value.toShort()) }
    }

    private companion object {
        const val CANVAS_WIDTH = 6
        const val FIRST_FRAME_LEFT = 53
        const val SECOND_FRAME_LEFT = 83
    }
}
