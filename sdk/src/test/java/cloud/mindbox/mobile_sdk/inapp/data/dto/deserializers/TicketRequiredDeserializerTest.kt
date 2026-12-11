package cloud.mindbox.mobile_sdk.inapp.data.dto.deserializers

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto.TicketDto
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Test

internal class TicketRequiredDeserializerTest {

    private val gson = Gson()

    @Test
    fun `required of a ticket section is read only from a json boolean`() {
        val cases = listOf(
            """{"required":true}""" to true,
            """{"required":false}""" to false,
            """{"required":"true"}""" to null,
            """{"required":"false"}""" to null,
            """{"required":1}""" to null,
            """{"required":{}}""" to null,
            """{"required":[]}""" to null,
            """{"required":null}""" to null,
            """{}""" to null,
        )
        cases.forEach { (ticketJson, expected) ->
            assertEquals(ticketJson, expected, gson.fromJson(ticketJson, TicketDto::class.java).required)
        }
    }
}
