package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto.TicketDto
import io.mockk.every
import io.mockk.mockk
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

        assertTrue(strategyValidator.isValid(byOperation(ticket)))
    }

    @Test
    fun `isValid rejects a by operation strategy with an invalid ticket section`() {
        every { ticketValidator.isValid(ticket) } returns false

        assertFalse(strategyValidator.isValid(byOperation(ticket)))
    }

    @Test
    fun `isValid rejects a strategy of an unknown or missing type without checking its ticket section`() {
        listOf("FutureLoadingStrategy", null).forEach { type ->
            assertFalse("$type", strategyValidator.isValid(DynamicParamsLoadingStrategyDto(type = type, ticket = ticket)))
        }
    }

    private fun byOperation(ticket: TicketDto) = DynamicParamsLoadingStrategyDto(
        type = DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME,
        ticket = ticket,
    )
}
