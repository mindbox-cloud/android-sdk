package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto.TicketDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

internal class DynamicParamsTicketValidatorTest {

    private val ticketValidator = DynamicParamsTicketValidator(TimeSpanPositiveValidator())

    @Test
    fun `isValid accepts a ticket section with required and a positive timeout and rejects any other`() {
        val cases = listOf(
            TicketDto(required = true, timeout = "00:00:02") to true,
            TicketDto(required = false, timeout = "00:00:00.5") to true,
            TicketDto(required = null, timeout = null) to false,
            TicketDto(required = null, timeout = "00:00:02") to false,
            TicketDto(required = true, timeout = null) to false,
            TicketDto(required = true, timeout = "00:00:00") to false,
            TicketDto(required = true, timeout = "-00:00:02") to false,
            TicketDto(required = true, timeout = "2 seconds") to false,
            TicketDto(required = true, timeout = "2") to false,
        )
        cases.forEach { (ticket, expected) ->
            assertEquals("$ticket", expected, ticketValidator.isValid(ticket))
        }
    }

    @Test
    fun `isValid rejects a missing ticket section`() {
        assertFalse(ticketValidator.isValid(null))
    }
}
