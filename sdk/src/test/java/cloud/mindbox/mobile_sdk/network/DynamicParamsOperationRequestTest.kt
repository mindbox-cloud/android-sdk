package cloud.mindbox.mobile_sdk.network

import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.models.Milliseconds
import com.android.volley.Header
import com.android.volley.NetworkResponse
import com.android.volley.Request
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DynamicParamsOperationRequestTest {

    private val url = "https://api.mindbox.ru/v3/operations/sync?operation=Template.Personalize"
    private val body = """{"revisionId":"revision-id","customer":{"authenticationTicket":"secret-ticket"}}"""

    private val request = DynamicParamsOperationRequest(
        url = url,
        body = body,
        configuration = mockk(relaxed = true),
        timeout = Milliseconds(7_000L),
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
    fun `the request posts the body as json once within the given limit and is never cached`() {
        assertEquals(Request.Method.POST, request.method)
        assertEquals(body, String(request.body, Charsets.UTF_8))
        assertEquals("application/json; charset=utf-8", request.bodyContentType)
        assertEquals(7_000, request.timeoutMs)
        assertEquals(0, request.retryPolicy.currentRetryCount)
        assertFalse(request.shouldCache())
    }

    @Test
    fun `an answer without a charset is read as utf-8`() {
        val answer = """{"templatePersonalization":{"html":"<p>Привет</p>"}}"""
        val response = NetworkResponse(
            200,
            answer.toByteArray(Charsets.UTF_8),
            false,
            87L,
            listOf(Header("Content-Type", "application/json")),
        )

        val parsed = request.parseNetworkResponse(response)

        assertTrue(parsed.isSuccess)
        assertEquals(answer, parsed.result)
    }

    @Test
    fun `the log line of an answer carries status, time and size but neither of the bodies`() {
        val answer = """{"templatePersonalization":{"html":"<p>personal</p>"}}"""
        val response = NetworkResponse(200, answer.toByteArray(), false, 87L, emptyList())

        request.parseNetworkResponse(response)

        verify(exactly = 1) { MindboxLoggerImpl.d(any(), "<--- 200 $url in 87 ms, ${answer.toByteArray().size} bytes") }
        verify(exactly = 0) { MindboxLoggerImpl.d(any(), match { message -> "personal" in message || "secret-ticket" in message }) }
    }
}
