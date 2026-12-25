package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto.TicketDto
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class DynamicParamsLoadingStrategyValidatorTest {

    private val ticketValidator = mockk<DynamicParamsTicketValidator>()
    private val strategyValidator = DynamicParamsLoadingStrategyValidator(ticketValidator)
    private val ticket = TicketDto(required = true, timeout = "00:00:02")

    @Test
    fun `isValid accepts a by operation strategy with a valid ticket section`() {
        every { ticketValidator.isValid(ticket) } returns true

        assertTrue(strategyValidator.isValid(byOperation()))
    }

    @Test
    fun `isValid accepts a by operation strategy without success conditions`() {
        every { ticketValidator.isValid(ticket) } returns true

        assertTrue(strategyValidator.isValid(byOperation(successCondition = json("{}"))))
    }

    @Test
    fun `isValid rejects a by operation strategy with an invalid ticket section`() {
        every { ticketValidator.isValid(ticket) } returns false

        assertFalse(strategyValidator.isValid(byOperation()))
    }

    @Test
    fun `isValid rejects a strategy of an unknown or missing type without checking its ticket section`() {
        listOf("FutureLoadingStrategy", null).forEach { type ->
            assertFalse("$type", strategyValidator.isValid(byOperation().copy(type = type)))
        }
        verify(exactly = 0) { ticketValidator.isValid(any()) }
    }

    @Test
    fun `isValid accepts a by url strategy with an http or https url and params without checking a ticket section`() {
        listOf("https://inapp.local/revisions/revision-id.json", "http://inapp.local/revision-id.json", "HTTPS://inapp.local/a").forEach { url ->
            assertTrue(url, strategyValidator.isValid(byUrl(url = url)))
        }
        verify(exactly = 0) { ticketValidator.isValid(any()) }
    }

    @Test
    fun `isValid rejects a by url strategy whose url or params cannot be used`() {
        val cases = mapOf(
            "url is missing" to byUrl(url = null),
            "url is blank" to byUrl(url = " "),
            "url is relative" to byUrl(url = "/revisions/revision-id.json"),
            "url has no scheme" to byUrl(url = "inapp.local/revisions/revision-id.json"),
            "url has another scheme" to byUrl(url = "file:///revisions/revision-id.json"),
            "url has no host" to byUrl(url = "https:///revision-id.json"),
            "url cannot be parsed" to byUrl(url = "https://inapp.local/revision id.json"),
            "params are missing" to byUrl(params = null),
            "params are empty" to byUrl(params = json("{}")),
            "params have a blank name" to byUrl(params = json("""{"":"html"}""")),
            "params have a blank path" to byUrl(params = json("""{"html":" "}""")),
            "params have a path that is not a string" to byUrl(params = json("""{"html":1}""")),
        )

        cases.forEach { (name, strategy) ->
            assertFalse(name, strategyValidator.isValid(strategy))
        }
    }

    @Test
    fun `isValid judges a by url strategy by its url whatever operation fields it carries`() {
        assertFalse(strategyValidator.isValid(byOperation().copy(type = DynamicParamsLoadingStrategyDto.BY_URL_TYPE_JSON_NAME)))
        assertTrue(
            strategyValidator.isValid(
                byOperation().copy(
                    type = DynamicParamsLoadingStrategyDto.BY_URL_TYPE_JSON_NAME,
                    url = "https://inapp.local/revisions/revision-id.json",
                )
            )
        )
    }

    @Test
    fun `isValid rejects a by operation strategy whose operation fields cannot be used`() {
        every { ticketValidator.isValid(ticket) } returns true
        val cases = mapOf(
            "operation is missing" to byOperation(operation = null),
            "operation is blank" to byOperation(operation = " "),
            "body is missing" to byOperation(body = null),
            "successCondition is missing" to byOperation(successCondition = null),
            "successCondition has a blank path" to byOperation(successCondition = json("""{" ":"Rendered"}""")),
            "params are missing" to byOperation(params = null),
            "params are empty" to byOperation(params = json("{}")),
            "params have a blank name" to byOperation(params = json("""{"":"templatePersonalization.html"}""")),
            "params have a blank path" to byOperation(params = json("""{"html":" "}""")),
            "params have a path that is not a string" to byOperation(params = json("""{"html":1}""")),
            "params have a path that is an object" to byOperation(params = json("""{"html":{"path":"a"}}""")),
        )

        cases.forEach { (name, strategy) ->
            assertFalse(name, strategyValidator.isValid(strategy))
        }
    }

    private fun json(value: String): JsonObject = JsonParser.parseString(value).asJsonObject

    private fun byOperation(
        operation: String? = "Template.Personalize",
        body: JsonObject? = json("""{"revisionId":"revision-id","type":"inapps"}"""),
        successCondition: JsonObject? = json("""{"templatePersonalization.status":"Rendered"}"""),
        params: JsonObject? = json("""{"html":"templatePersonalization.html"}"""),
    ) = DynamicParamsLoadingStrategyDto(
        type = DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME,
        ticket = ticket,
        operation = operation,
        body = body,
        successCondition = successCondition,
        url = null,
        params = params,
    )

    private fun byUrl(
        url: String? = "https://inapp.local/revisions/revision-id.json",
        params: JsonObject? = json("""{"html":"html"}"""),
    ) = DynamicParamsLoadingStrategyDto(
        type = DynamicParamsLoadingStrategyDto.BY_URL_TYPE_JSON_NAME,
        ticket = null,
        operation = null,
        body = null,
        successCondition = null,
        url = url,
        params = params,
    )
}
