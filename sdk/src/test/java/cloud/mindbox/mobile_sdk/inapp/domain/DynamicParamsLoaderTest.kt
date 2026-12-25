package cloud.mindbox.mobile_sdk.inapp.domain

import com.google.gson.JsonNull
import cloud.mindbox.mobile_sdk.authentication.TicketManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.models.Milliseconds
import com.android.volley.NetworkResponse
import com.android.volley.ServerError
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class DynamicParamsLoaderTest {

    private val ticketManager = mockk<TicketManager>()
    private val gatewayManager = mockk<GatewayManager>()
    private val configuration = mockk<Configuration>()
    private val operationTimeout = Milliseconds(3_000L)
    private val fileTimeout = Milliseconds(3_000L)
    private var isFileCacheEnabled = true
    private val loader =
        DynamicParamsLoader(ticketManager, gatewayManager, { isFileCacheEnabled }, operationTimeout, fileTimeout) { configuration }

    private val strategy = InAppStub.getByOperationStrategy(withTicket = true, ticketTimeout = Milliseconds(2_000L))
    private val rendered = """{"status":"Success","templatePersonalization":{"status":"Rendered","html":"<p>personal</p>"}}"""

    private val urlStrategy = InAppStub.getByUrlStrategy()
    private val fileUrl = urlStrategy.url
    private val file = """{"html":"<p>form</p>"}"""

    private val sentBody = slot<String>()

    private fun givenFile(content: String) {
        coEvery { gatewayManager.fetchDynamicParamsFile(fileUrl, fileTimeout, any()) } returns content
    }

    private fun givenAnswer(answer: String) {
        coEvery {
            gatewayManager.sendDynamicParamsOperation(configuration, "Template.Personalize", capture(sentBody), operationTimeout)
        } returns answer
    }

    @Test
    fun `the ticket goes into customer of a copy of the body and the answer gives the params by their paths`() = runTest {
        coEvery { ticketManager.requestTicket(Milliseconds(2_000L)) } returns "ticket-value"
        givenAnswer(rendered)

        val result = loader.load(strategy)

        assertEquals(DynamicParamsResult.Loaded(mapOf("html" to JsonPrimitive("<p>personal</p>"))), result)
        assertEquals(
            JsonParser.parseString("""{"revisionId":"revision-id","type":"inapps","customer":{"authenticationTicket":"ticket-value"}}"""),
            JsonParser.parseString(sentBody.captured),
        )
        assertFalse(strategy.body.has("customer"))
    }

    @Test
    fun `a by url strategy loads its file without a ticket or an operation and gives the params by their paths`() = runTest {
        givenFile("""{"html":"<p>form</p>","meta":{"revision":7,"tags":["a"]}}""")
        val strategy = urlStrategy.copy(params = mapOf("html" to "html", "revision" to "meta.revision", "tags" to "meta.tags"))

        val result = loader.load(strategy)

        assertEquals(
            DynamicParamsResult.Loaded(
                mapOf(
                    "html" to JsonPrimitive("<p>form</p>"),
                    "revision" to JsonPrimitive(7),
                    "tags" to JsonParser.parseString("""["a"]"""),
                )
            ),
            result,
        )
        coVerify(exactly = 1) { gatewayManager.fetchDynamicParamsFile(fileUrl, fileTimeout, any()) }
        coVerify(exactly = 0) { ticketManager.requestTicket(any()) }
        coVerify(exactly = 0) { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) }
    }

    @Test
    fun `the file is cached only while the webview cache toggle is on`() = runTest {
        givenFile(file)

        isFileCacheEnabled = true
        loader.load(urlStrategy)
        isFileCacheEnabled = false
        loader.load(urlStrategy)

        coVerifyOrder {
            gatewayManager.fetchDynamicParamsFile(fileUrl, fileTimeout, shouldCache = true)
            gatewayManager.fetchDynamicParamsFile(fileUrl, fileTimeout, shouldCache = false)
        }
    }

    @Test
    fun `a file that cannot be shown fails the load and names why without quoting the file`() = runTest {
        val cases = mapOf(
            """{"html":""}""" to "File $fileUrl has no value at html for param html",
            """{"html":null}""" to "File $fileUrl has no value at html for param html",
            """{"html":"   "}""" to "File $fileUrl has no value at html for param html",
            """{"html":[]}""" to "File $fileUrl has no value at html for param html",
            """{"html":{}}""" to "File $fileUrl has no value at html for param html",
            """{"content":"<p>form</p>"}""" to "File $fileUrl has no value at html for param html",
            """["not","an","object"]""" to "File $fileUrl is something other than a JSON object",
            "<html><p>form</p></html>" to "File $fileUrl is something other than a JSON object",
            "" to "File $fileUrl is something other than a JSON object",
        )

        cases.forEach { (content, expectedDescription) ->
            givenFile(content)

            assertEquals(content, DynamicParamsResult.Failed(expectedDescription, isNetworkError = false), loader.load(urlStrategy))
        }
    }

    @Test
    fun `a file that the server refuses fails the load with the status code`() = runTest {
        val error = ServerError(NetworkResponse(404, "<Error>NoSuchKey</Error>".toByteArray(), false, 10L, emptyList()))
        coEvery { gatewayManager.fetchDynamicParamsFile(any(), any(), any()) } throws error

        val result = loader.load(urlStrategy)

        assertEquals(DynamicParamsResult.Failed("File $fileUrl failed: ServerError, statusCode=404", isNetworkError = true), result)
    }

    @Test
    fun `a file that does not load within its own limit fails the load`() = runTest {
        coEvery { gatewayManager.fetchDynamicParamsFile(any(), any(), any()) } coAnswers { awaitCancellation() }

        val result = async { loader.load(urlStrategy) }
        advanceUntilIdle()

        assertEquals(
            DynamicParamsResult.Failed("File $fileUrl did not load within 3000 ms", isNetworkError = true),
            result.await(),
        )
        assertEquals(3_000L, testScheduler.currentTime)
    }

    @Test
    fun `a file that loads just within its limit gives the params`() = runTest {
        coEvery { gatewayManager.fetchDynamicParamsFile(any(), any(), any()) } coAnswers {
            delay(2_900L)
            file
        }

        val result = loader.load(urlStrategy)

        assertEquals(DynamicParamsResult.Loaded(mapOf("html" to JsonPrimitive("<p>form</p>"))), result)
        assertEquals(2_900L, testScheduler.currentTime)
    }

    @Test
    fun `a cancelled load cancels the file request and gives no result`() = runTest {
        var isRequestCancelled = false
        coEvery { gatewayManager.fetchDynamicParamsFile(any(), any(), any()) } coAnswers {
            try {
                awaitCancellation()
            } finally {
                isRequestCancelled = true
            }
        }
        val result = async { loader.load(urlStrategy) }
        runCurrent()

        result.cancel()
        runCurrent()

        assertTrue(isRequestCancelled)
        assertTrue(result.isCancelled)
    }

    @Test
    fun `the ticket is added to a customer the body already has`() = runTest {
        val withCustomer = strategy.copy(
            body = JsonParser.parseString("""{"revisionId":"revision-id","customer":{"ids":{"websiteId":"1"}}}""").asJsonObject
        )
        coEvery { ticketManager.requestTicket(any()) } returns "ticket-value"
        givenAnswer(rendered)

        loader.load(withCustomer)

        assertEquals(
            JsonParser.parseString("""{"revisionId":"revision-id","customer":{"ids":{"websiteId":"1"},"authenticationTicket":"ticket-value"}}"""),
            JsonParser.parseString(sentBody.captured),
        )
    }

    @Test
    fun `without a ticket the operation is called with the body as it is in the config`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } returns null
        givenAnswer(rendered)

        val result = loader.load(strategy)

        assertTrue(result is DynamicParamsResult.Loaded)
        assertEquals(strategy.body, JsonParser.parseString(sentBody.captured))
    }

    @Test
    fun `a strategy that needs no ticket does not ask for one`() = runTest {
        givenAnswer(rendered)

        val result = loader.load(strategy.copy(withTicket = false))

        assertTrue(result is DynamicParamsResult.Loaded)
        assertEquals(strategy.body, JsonParser.parseString(sentBody.captured))
        coVerify(exactly = 0) { ticketManager.requestTicket(any()) }
    }

    @Test
    fun `the ticket is requested before the operation is sent`() = runTest {
        val order = mutableListOf<String>()
        coEvery { ticketManager.requestTicket(any()) } coAnswers {
            order += "ticket"
            null
        }
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } coAnswers {
            order += "operation"
            rendered
        }

        loader.load(strategy)

        assertEquals(listOf("ticket", "operation"), order)
    }

    @Test
    fun `an answer that cannot be shown fails the load and names why without quoting the body of the answer`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } returns null
        val cases = mapOf(
            """{"status":"ValidationError","templatePersonalization":{"status":"Rendered","html":"<p>personal</p>"}}""" to
                "Operation Template.Personalize answered with status ValidationError",
            """{"templatePersonalization":{"status":"Rendered","html":"<p>personal</p>"}}""" to
                "Operation Template.Personalize answered with status null",
            """{"status":"Success","templatePersonalization":{"status":"HiddenDueToEmptyVariable","html":"<p>personal</p>"}}""" to
                "Operation Template.Personalize answer does not meet the success condition: templatePersonalization.status is not Rendered",
            """{"status":"Success","templatePersonalization":{"html":"<p>personal</p>"}}""" to
                "Operation Template.Personalize answer does not meet the success condition: templatePersonalization.status is not Rendered",
            """{"status":"Success","templatePersonalization":{"status":"Rendered","html":""}}""" to
                "Operation Template.Personalize answer has no value at templatePersonalization.html for param html",
            """{"status":"Success","templatePersonalization":{"status":"Rendered","html":null}}""" to
                "Operation Template.Personalize answer has no value at templatePersonalization.html for param html",
            """{"status":"Success","templatePersonalization":{"status":"Rendered"}}""" to
                "Operation Template.Personalize answer has no value at templatePersonalization.html for param html",
            """["not","an","object"]""" to
                "Operation Template.Personalize answered with something other than a JSON object",
            "<html>gateway error</html>" to
                "Operation Template.Personalize answered with something other than a JSON object",
        )

        cases.forEach { (answer, expectedDescription) ->
            givenAnswer(answer)

            assertEquals(answer, DynamicParamsResult.Failed(expectedDescription, isNetworkError = false), loader.load(strategy))
        }
    }

    @Test
    fun `a network error fails the load with the status code and without the answer body`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } returns null
        val error = ServerError(NetworkResponse(500, """{"errorMessage":"personal details"}""".toByteArray(), false, 10L, emptyList()))
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } throws error

        val result = loader.load(strategy)

        assertEquals(DynamicParamsResult.Failed("Operation Template.Personalize failed: ServerError, statusCode=500", isNetworkError = true), result)
    }

    @Test
    fun `an operation that does not answer within the limit fails the load`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } returns null
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } coAnswers { awaitCancellation() }

        val result = async { loader.load(strategy) }
        advanceUntilIdle()

        assertEquals(
            DynamicParamsResult.Failed("Operation Template.Personalize did not answer within 3000 ms", isNetworkError = true),
            result.await(),
        )
        assertEquals(3_000L, testScheduler.currentTime)
    }

    @Test
    fun `the ticket request does not count toward the operation limit`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } coAnswers {
            delay(60_000L)
            "ticket-value"
        }
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } coAnswers {
            delay(2_500L)
            rendered
        }

        val result = loader.load(strategy)

        assertTrue(result is DynamicParamsResult.Loaded)
        assertEquals(62_500L, testScheduler.currentTime)
    }

    @Test
    fun `the operation limit starts after the ticket request`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } coAnswers {
            delay(2_000L)
            null
        }
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } coAnswers { awaitCancellation() }

        val result = async { loader.load(strategy) }
        advanceUntilIdle()

        assertEquals(
            DynamicParamsResult.Failed("Operation Template.Personalize did not answer within 3000 ms", isNetworkError = true),
            result.await(),
        )
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun `a crash inside the load fails it as an internal error`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } returns null
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } throws IllegalStateException("boom")

        val result = loader.load(strategy)

        assertEquals(
            DynamicParamsResult.Failed("Operation Template.Personalize failed: IllegalStateException", isNetworkError = false),
            result,
        )
    }

    @Test
    fun `a cancelled load cancels the operation and gives no result`() = runTest {
        var isOperationCancelled = false
        coEvery { ticketManager.requestTicket(any()) } returns null
        coEvery { gatewayManager.sendDynamicParamsOperation(any(), any(), any(), any()) } coAnswers {
            try {
                awaitCancellation()
            } finally {
                isOperationCancelled = true
            }
        }
        val result = async { loader.load(strategy) }
        runCurrent()

        result.cancel()
        runCurrent()

        assertTrue(isOperationCancelled)
        assertTrue(result.isCancelled)
    }

    @Test
    fun `a success condition that expects null is met by a missing or null value`() = runTest {
        coEvery { ticketManager.requestTicket(any()) } returns null
        val expectsNoError = strategy.copy(
            successCondition = strategy.successCondition + ("templatePersonalization.error" to JsonNull.INSTANCE),
        )
        listOf(
            """{"status":"Success","templatePersonalization":{"status":"Rendered","html":"<p>personal</p>"}}""",
            """{"status":"Success","templatePersonalization":{"status":"Rendered","html":"<p>personal</p>","error":null}}""",
        ).forEach { answer ->
            givenAnswer(answer)

            assertEquals(answer, DynamicParamsResult.Loaded(mapOf("html" to JsonPrimitive("<p>personal</p>"))), loader.load(expectsNoError))
        }
        givenAnswer("""{"status":"Success","templatePersonalization":{"status":"Rendered","html":"<p>personal</p>","error":"Broken"}}""")

        assertEquals(
            DynamicParamsResult.Failed(
                "Operation Template.Personalize answer does not meet the success condition: templatePersonalization.error is not null",
                isNetworkError = false,
            ),
            loader.load(expectsNoError),
        )
    }
}
