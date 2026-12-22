package cloud.mindbox.mobile_sdk.network

import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import com.android.volley.Header
import com.android.volley.NetworkResponse
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebViewContentRequestTest {

    private val url = "https://cdn.example/stories.html"

    private val request = request()

    private fun request(shouldCache: Boolean = false) =
        WebViewContentRequest(url = url, shouldCache = shouldCache, listener = {}, errorListener = {})

    @Before
    fun setUp() {
        mockkObject(MindboxLoggerImpl)
    }

    @After
    fun tearDown() {
        unmockkObject(MindboxLoggerImpl)
    }

    @Test
    fun `a successful answer is logged at debug with status, time, size and the CDN cache headers`() {
        val response = NetworkResponse(
            200,
            "<html>".toByteArray(),
            false,
            143L,
            listOf(
                Header("Age", "0"),
                Header("Cache-Status", "HIT"),
                Header("Cache-Host", "cdn-msk-2"),
                Header("ETag", "\"abc\""),
                Header("Content-Type", "text/html"),
            ),
        )

        val parsed = request.parseNetworkResponse(response)

        assertTrue(parsed.isSuccess)
        assertEquals("<html>", parsed.result)
        verify(exactly = 1) {
            MindboxLoggerImpl.d(any(), "<--- 200 $url in 143 ms, 6 bytes [Cache-Status: HIT, Cache-Host: cdn-msk-2, ETag: \"abc\"]")
        }
    }

    @Test
    fun `without cache headers the line has no bracket part`() {
        val response = NetworkResponse(304, ByteArray(0), true, 12L, emptyList())

        request.parseNetworkResponse(response)

        verify(exactly = 1) { MindboxLoggerImpl.d(any(), "<--- 304 $url in 12 ms, 0 bytes") }
    }

    @Test
    fun `the page is cached only when it is asked to`() {
        assertTrue(request(shouldCache = true).shouldCache())
        assertFalse(request(shouldCache = false).shouldCache())
    }

    @Test
    fun `a page is stored for as long as its cache headers allow`() {
        val response = NetworkResponse(
            200,
            "<html>".toByteArray(),
            false,
            143L,
            listOf(Header("Cache-Control", "public, max-age=600"), Header("ETag", "\"abc\"")),
        )
        val now = System.currentTimeMillis()

        val entry = request(shouldCache = true).parseNetworkResponse(response).cacheEntry!!

        assertTrue(entry.ttl in (now + 599_000L)..(now + 660_000L))
        assertFalse(entry.isExpired)
        assertEquals("\"abc\"", entry.etag)
    }
}
