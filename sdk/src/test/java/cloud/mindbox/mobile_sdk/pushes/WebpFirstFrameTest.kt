package cloud.mindbox.mobile_sdk.pushes

import cloud.mindbox.mobile_sdk.pushes.handler.image.readWebpToEndOfFirstFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebpFirstFrameTest {

    @Test
    fun `a first frame that ends above the limit is not read into memory`() {
        val startOfFirstFrame = 64
        val endOfFirstFrame = 104
        assertArrayEquals(twoFramesWebp.copyOf(endOfFirstFrame), twoFramesWebp.inputStream().readWebpToEndOfFirstFrame(limit = 104))

        val input = twoFramesWebp.inputStream()
        assertNull(input.readWebpToEndOfFirstFrame(limit = 103))
        assertEquals(twoFramesWebp.size - startOfFirstFrame, input.available())
    }
}
