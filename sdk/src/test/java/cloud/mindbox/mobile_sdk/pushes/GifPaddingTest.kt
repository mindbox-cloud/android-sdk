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
    fun `sides end at a canvas 4096 pixels wide, the widest one the system animates`() {
        assertArrayEquals(
            gif.withShorts(CANVAS_WIDTH to 4096, FIRST_FRAME_LEFT to 2046, SECOND_FRAME_LEFT to 2046),
            padded(gif, imageHeight = 1025, areaWidth = 400),
        )
    }

    @Test
    fun `sides of a tall gif end where its canvas takes as much memory as 4096x2690`() {
        assertArrayEquals(
            gif.withShorts(CANVAS_WIDTH to 2048, FIRST_FRAME_LEFT to 1022, SECOND_FRAME_LEFT to 1022),
            padded(gif, imageHeight = 5380),
        )
    }

    @Test
    fun `a gif without its end mark, with a stray byte there or cut inside its last frame gets the same sides`() {
        val damagedGifs = listOf(
            gif.copyOf(gif.size - 1),
            gif.copyOf().also { it[it.lastIndex] = 0 },
            gif.copyOf(gif.size - 3),
        )

        damagedGifs.forEach { damagedGif ->
            assertArrayEquals(
                damagedGif.withShorts(CANVAS_WIDTH to 8, FIRST_FRAME_LEFT to 2, SECOND_FRAME_LEFT to 2),
                padded(damagedGif),
            )
        }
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
