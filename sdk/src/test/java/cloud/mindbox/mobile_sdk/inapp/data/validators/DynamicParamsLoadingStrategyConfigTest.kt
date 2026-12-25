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
import org.junit.Assert.assertNull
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

    @Test
    fun `an in-app as the backend builds it for a strategy passes the sdk version filter and keeps its strategy`() {
        val strategy = """{"operation":"Template.Personalize","body":{"revisionId":"79238912-bd73-5f2e-aace-9410710f678a","type":"inapps"},""" +
            """"ticket":{"required":true,"timeout":"00:00:02"},"successCondition":{"templatePersonalization.status":"Rendered"},""" +
            """"params":{"html":"templatePersonalization.html"},"${'$'}type":"ByOperationLoadingStrategy"}"""
        val layer = """{"${'$'}type":"webview","baseUrl":"https://inapp.local/popup","contentUrl":"https://inapp.local/content.html",""" +
            """"params":{"formId":"162340"},"dynamicParamsLoadingStrategy":$strategy}"""
        val config = """{"inapps":[{"id":"inapp-id","sdkVersion":{"min":14,"max":null},"targeting":{"${'$'}type":"true"},""" +
            """"form":{"variants":[{"${'$'}type":"modal","content":{"background":{"layers":[$layer]},"elements":[]}}]}}]}"""

        val inApp = serializationManager.deserializeToConfigDtoBlank(config)?.inApps?.single()!!

        assertTrue(dataModule.inAppValidator.validateInAppVersion(inApp))
        val modal = serializationManager.deserializeToInAppFormDto(inApp.form, inApp.id)?.variants?.single() as PayloadDto.ModalWindowDto
        val webViewLayer = modal.content?.background?.layers?.single() as WebViewLayerDto
        val strategyDto = webViewLayer.dynamicParamsLoadingStrategy!!
        assertEquals(TicketDto(required = true, timeout = "00:00:02"), strategyDto.ticket)
        assertEquals("Template.Personalize", strategyDto.operation)
        assertEquals(
            JsonParser.parseString("""{"revisionId":"79238912-bd73-5f2e-aace-9410710f678a","type":"inapps"}"""),
            strategyDto.body,
        )
        assertEquals(JsonParser.parseString("""{"templatePersonalization.status":"Rendered"}"""), strategyDto.successCondition)
        assertEquals(JsonParser.parseString("""{"html":"templatePersonalization.html"}"""), strategyDto.params)
        assertTrue(modalWindowValidator.isValid(modal))
    }

    @Test
    fun `an in-app as the backend builds it for a by url strategy passes the sdk version filter and keeps its strategy`() {
        val strategy = """{"${'$'}type":"ByUrlLoadingStrategy","url":"https://inapp.local/revisions/79238912-bd73-5f2e-aace-9410710f678a.json",""" +
            """"params":{"html":"html"}}"""
        val layer = """{"${'$'}type":"webview","baseUrl":"https://inapp.local/popup","contentUrl":"https://inapp.local/inapps.html",""" +
            """"params":{"formId":"162340"},"dynamicParamsLoadingStrategy":$strategy}"""
        val config = """{"inapps":[{"id":"inapp-id","sdkVersion":{"min":14,"max":null},"targeting":{"${'$'}type":"true"},""" +
            """"form":{"variants":[{"${'$'}type":"modal","content":{"background":{"layers":[$layer]},"elements":[]}}]}}]}"""

        val inApp = serializationManager.deserializeToConfigDtoBlank(config)?.inApps?.single()!!

        assertTrue(dataModule.inAppValidator.validateInAppVersion(inApp))
        val modal = serializationManager.deserializeToInAppFormDto(inApp.form, inApp.id)?.variants?.single() as PayloadDto.ModalWindowDto
        val webViewLayer = modal.content?.background?.layers?.single() as WebViewLayerDto
        val strategyDto = webViewLayer.dynamicParamsLoadingStrategy!!
        assertEquals("https://inapp.local/revisions/79238912-bd73-5f2e-aace-9410710f678a.json", strategyDto.url)
        assertEquals(JsonParser.parseString("""{"html":"html"}"""), strategyDto.params)
        assertNull(strategyDto.ticket)
        assertTrue(modalWindowValidator.isValid(modal))
    }

    @Test
    fun `a webview modal is invalid when a field of a by url strategy is missing or has a value of another type`() {
        val cases = mapOf(
            "no url" to """"params":{"html":"html"}""",
            "url is relative" to """"url":"/revisions/revision-id.json","params":{"html":"html"}""",
            "url is an object" to """"url":{},"params":{"html":"html"}""",
            "no params" to """"url":"https://inapp.local/revisions/revision-id.json"""",
            "empty params" to """"url":"https://inapp.local/revisions/revision-id.json","params":{}""",
            "a param path is a number" to """"url":"https://inapp.local/revisions/revision-id.json","params":{"html":1}""",
        )

        cases.forEach { (name, fields) ->
            val layer = """{"${'$'}type":"webview","baseUrl":"https://inapp.local/popup","contentUrl":"https://inapp.local/inapps.html",""" +
                """"dynamicParamsLoadingStrategy":{"${'$'}type":"ByUrlLoadingStrategy",$fields}}"""

            assertFalse(name, modalWindowValidator.isValid(modalOf(layer)))
        }
    }

    @Test
    fun `a webview modal is invalid when a field of the operation is missing or has a value of another type`() {
        val cases = mapOf(
            "no operation" to operationFields(operation = null),
            "blank operation" to operationFields(operation = "\"\""),
            "operation is an object" to operationFields(operation = "{}"),
            "no body" to operationFields(body = null),
            "body is a string" to operationFields(body = "\"revision\""),
            "body is an array" to operationFields(body = "[]"),
            "no successCondition" to operationFields(successCondition = null),
            "successCondition is a string" to operationFields(successCondition = "\"Rendered\""),
            "no params" to operationFields(params = null),
            "empty params" to operationFields(params = "{}"),
            "params is an array" to operationFields(params = "[\"html\"]"),
            "a param path is a number" to operationFields(params = "{\"html\":1}"),
        )

        cases.forEach { (name, fields) ->
            val modal = modalOf(webViewLayer(ticket = """{"required":true,"timeout":"00:00:02"}""", operationFields = fields))

            assertFalse(name, modalWindowValidator.isValid(modal))
        }
    }

    private fun operationFields(
        operation: String? = "\"Template.Personalize\"",
        body: String? = "{\"revisionId\":\"revision-id\",\"type\":\"inapps\"}",
        successCondition: String? = "{\"templatePersonalization.status\":\"Rendered\"}",
        params: String? = "{\"html\":\"templatePersonalization.html\"}",
    ): String = listOfNotNull(
        operation?.let { value -> "\"operation\":$value" },
        body?.let { value -> "\"body\":$value" },
        successCondition?.let { value -> "\"successCondition\":$value" },
        params?.let { value -> "\"params\":$value" },
    ).joinToString(separator = "") { field -> ",$field" }

    private fun webViewLayer(ticket: String, operationFields: String = operationFields()): String =
        """{"${'$'}type":"webview","baseUrl":"https://inapp.local/popup","contentUrl":"https://inapp.local/content.html",""" +
            """"dynamicParamsLoadingStrategy":{"${'$'}type":"ByOperationLoadingStrategy","ticket":$ticket$operationFields}}"""

    private fun modalOf(vararg layers: String): PayloadDto.ModalWindowDto {
        val form = """{"variants":[{"${'$'}type":"modal","content":{"background":{"layers":[${layers.joinToString(",")}]},"elements":[]}}]}"""
        val formDto = serializationManager.deserializeToInAppFormDto(JsonParser.parseString(form).asJsonObject, "inapp-id")
        return formDto?.variants?.single() as PayloadDto.ModalWindowDto
    }
}
