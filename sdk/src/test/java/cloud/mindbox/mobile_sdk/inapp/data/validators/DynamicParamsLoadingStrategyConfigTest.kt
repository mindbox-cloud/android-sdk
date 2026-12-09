package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.di.modules.DataModule
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.ImageLayerDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto.TicketDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.PayloadDto
import com.google.gson.JsonParser
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class DynamicParamsLoadingStrategyConfigTest {

    private val dataModule = DataModule(mockk(relaxed = true), mockk(relaxed = true))
    private val serializationManager = dataModule.mobileConfigSerializationManager
    private val modalWindowValidator = dataModule.modalWindowValidator

    private val imageLayer = """{"${'$'}type":"image","action":{"${'$'}type":"redirectUrl","intentPayload":"","value":""},""" +
        """"source":{"${'$'}type":"url","value":"https://inapp.local/image.png"}}"""

    @Test
    fun `a webview modal with a boolean required and a positive timeout is parsed and valid`() {
        val modal = modalOf(webViewLayer(ticket = """{"required":true,"timeout":"00:00:02"}"""))

        val webViewLayer = modal.content?.background?.layers?.single() as WebViewLayerDto
        assertEquals(TicketDto(required = true, timeout = "00:00:02"), webViewLayer.dynamicParamsLoadingStrategy?.ticket)
        assertTrue(modalWindowValidator.isValid(modal))
    }

    @Test
    fun `a webview modal is invalid when required is a string`() {
        val modal = modalOf(webViewLayer(ticket = """{"required":"true","timeout":"00:00:02"}"""))

        assertFalse(modalWindowValidator.isValid(modal))
    }

    @Test
    fun `a modal loses only its webview layer and stays valid when timeout is a number`() {
        val modal = modalOf(webViewLayer(ticket = """{"required":true,"timeout":2}"""), imageLayer)

        assertEquals(listOf(ImageLayerDto::class), modal.content?.background?.layers?.map { layer -> layer!!::class })
        assertTrue(modalWindowValidator.isValid(modal))
    }

    private fun webViewLayer(ticket: String): String =
        """{"${'$'}type":"webview","baseUrl":"https://inapp.local/popup","contentUrl":"https://inapp.local/content.html",""" +
            """"dynamicParamsLoadingStrategy":{"${'$'}type":"ByOperationLoadingStrategy","ticket":$ticket}}"""

    private fun modalOf(vararg layers: String): PayloadDto.ModalWindowDto {
        val form = """{"variants":[{"${'$'}type":"modal","content":{"background":{"layers":[${layers.joinToString(",")}]},"elements":[]}}]}"""
        val formDto = serializationManager.deserializeToInAppFormDto(JsonParser.parseString(form).asJsonObject, "inapp-id")
        return formDto?.variants?.single() as PayloadDto.ModalWindowDto
    }
}
