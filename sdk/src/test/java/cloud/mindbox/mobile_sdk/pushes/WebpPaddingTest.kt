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
        val padded = webp.copyOf()
        val hasNewSides = WebpPadding.addTransparentSides(padded, imageWidth = 8, imageHeight = 8, areaWidth = 200, areaHeight = 100)

        assertTrue(hasNewSides)
        assertArrayEquals(webp.withSides(), padded)
    }

    @Test
    fun `a webp that claims to be longer than it is gets the same sides`() {
        val longerByItsHeader = webp.copyOf().also { it[RIFF_SIZE] = (it[RIFF_SIZE] + 8).toByte() }

        val padded = longerByItsHeader.copyOf()
        WebpPadding.addTransparentSides(padded, imageWidth = 8, imageHeight = 8, areaWidth = 200, areaHeight = 100)

        assertArrayEquals(longerByItsHeader.withSides(), padded)
    }

    @Test(timeout = 5_000L)
    fun `a chunk of a negative size after the frames is an error, not an endless loop`() {
        val minusEight = byteArrayOf(-8, -1, -1, -1)
        val brokenWebp = webp + "JUNK".toByteArray() + minusEight
        brokenWebp[RIFF_SIZE] = (brokenWebp.size - 8).toByte()

        assertThrows(IOException::class.java) {
            WebpPadding.addTransparentSides(brokenWebp, imageWidth = 8, imageHeight = 8, areaWidth = 200, areaHeight = 100)
        }
    }

    private fun ByteArray.withSides(): ByteArray = copyOf().also {
        it[CANVAS_WIDTH_MINUS_ONE] = 15
        it[FIRST_FRAME_HALVED_LEFT] = 2
        it[SECOND_FRAME_HALVED_LEFT] = 2
    }

    private companion object {
        const val RIFF_SIZE = 4
        const val CANVAS_WIDTH_MINUS_ONE = 24
        const val FIRST_FRAME_HALVED_LEFT = 64
        const val SECOND_FRAME_HALVED_LEFT = 112
    }
}
