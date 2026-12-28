package cloud.mindbox.mobile_sdk.pushes

import cloud.mindbox.mobile_sdk.pushes.handler.image.WebpPadding
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WebpPaddingTest {

    private val webp = twoFramesWebp

    @Test
    fun `sides widen the canvas and move every frame to its middle, the rest of the file stays`() {
        val canvasWidthMinusOne = 24
        val firstFrameHalvedLeft = 64
        val secondFrameHalvedLeft = 112
        val expected = webp.copyOf().also {
            it[canvasWidthMinusOne] = 15
            it[firstFrameHalvedLeft] = 2
            it[secondFrameHalvedLeft] = 2
        }

        val padded = webp.copyOf()
        val hasNewSides = WebpPadding.addTransparentSides(padded, imageWidth = 8, imageHeight = 8, areaWidth = 200, areaHeight = 100)

        assertTrue(hasNewSides)
        assertArrayEquals(expected, padded)
    }

    @Test(timeout = 5_000L)
    fun `a chunk of a negative size after the frames is an error, not an endless loop`() {
        val riffSizeIndex = 4
        val minusEight = byteArrayOf(-8, -1, -1, -1)
        val brokenWebp = webp + "JUNK".toByteArray() + minusEight
        brokenWebp[riffSizeIndex] = (brokenWebp.size - 8).toByte()

        assertThrows(IOException::class.java) {
            WebpPadding.addTransparentSides(brokenWebp, imageWidth = 8, imageHeight = 8, areaWidth = 200, areaHeight = 100)
        }
    }
}
