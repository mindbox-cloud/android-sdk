package cloud.mindbox.mobile_sdk.network

import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.models.Milliseconds
import com.android.volley.Header
import com.android.volley.NetworkResponse
import com.android.volley.Request
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DynamicParamsFileRequestTest {

    private val url = "https://inapp.local/revisions/revision-id.json"

    private fun request(shouldCache: Boolean = true) = DynamicParamsFileRequest(
        url = url,
        timeout = Milliseconds(3_000L),
        shouldCache = shouldCache,
        listener = {},
        errorListener = {},
    )

    @Before
    fun setUp() {
        mockkObject(MindboxLoggerImpl)
    }

    @After
    fun tearDown() {
        unmockkObject(MindboxLoggerImpl)
    }

    @Test
    fun `the request gets the file once within the given limit and without the headers of the SDK`() {
        val request = request()

        assertEquals(Request.Method.GET, request.method)
        assertEquals(url, request.url)
        assertEquals(3_000, request.timeoutMs)
        assertEquals(0, request.retryPolicy.currentRetryCount)
        assertTrue(request.headers.isEmpty())
    }

    @Test
    fun `the request is cached only when it is asked to`() {
        assertTrue(request(shouldCache = true).shouldCache())
        assertFalse(request(shouldCache = false).shouldCache())
    }

    @Test
    fun `a file is stored for as long as its cache headers allow`() {
        val response = NetworkResponse(
            200,
            """{"html":"<p>form</p>"}""".toByteArray(),
            false,
            87L,
            listOf(Header("Cache-Control", "public, max-age=3600")),
        )
        val now = System.currentTimeMillis()

        val entry = request().parseNetworkResponse(response).cacheEntry!!

        assertTrue(entry.ttl in (now + 3_599_000L)..(now + 3_660_000L))
        assertFalse(entry.isExpired)
    }

    @Test
    fun `a file without a charset is read as utf-8`() {
        val file = """{"html":"<p>Привет</p>"}"""
        val response = NetworkResponse(
            200,
            file.toByteArray(Charsets.UTF_8),
            false,
            87L,
            listOf(Header("Content-Type", "application/json")),
        )

        val parsed = request().parseNetworkResponse(response)

        assertTrue(parsed.isSuccess)
        assertEquals(file, parsed.result)
    }

    @Test
    fun `the log line of a file carries status, time and size but not its content`() {
        val file = """{"html":"<p>form</p>"}"""
        val response = NetworkResponse(200, file.toByteArray(), false, 87L, emptyList())

        request().parseNetworkResponse(response)

        verify(exactly = 1) { MindboxLoggerImpl.d(any(), "<--- 200 $url in 87 ms, ${file.toByteArray().size} bytes") }
        verify(exactly = 0) { MindboxLoggerImpl.d(any(), match { message -> "form" in message }) }
    }
}
