package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal class WebViewLayerValidatorTest {

    private val strategyValidator = mockk<DynamicParamsLoadingStrategyValidator>()
    private val webViewLayerValidator = WebViewLayerValidator(strategyValidator)
    private val validLayer = BackgroundDto.LayerDto.WebViewLayerDto(
        baseUrl = "https://inapp.local/popup",
        contentUrl = "https://inapp-dev.html",
        type = "webview",
        params = null,
        dynamicParamsLoadingStrategy = null
    )

    @Test
    fun `isValid returns true for valid WebViewLayerDto`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "https://inapp.local/popup",
            contentUrl = "https://inapp-dev.html",
            type = "webview",
            params = mapOf("formId" to "73379"),
            dynamicParamsLoadingStrategy = null
        )
        assertTrue(webViewLayerValidator.isValid(webViewLayerDto))
    }

    @Test
    fun `isValid returns true for valid WebViewLayerDto with empty params`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "https://inapp.local/popup",
            contentUrl = "https://inapp-dev.html",
            type = "webview",
            params = null,
            dynamicParamsLoadingStrategy = null
        )
        assertTrue(webViewLayerValidator.isValid(webViewLayerDto))
    }

    @Test
    fun `isValid returns false when baseUrl is null`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = null,
            contentUrl = "https://inapp-dev.html",
            type = "webview",
            params = null,
            dynamicParamsLoadingStrategy = null
        )
        assertFalse(webViewLayerValidator.isValid(webViewLayerDto))
    }

    @Test
    fun `isValid returns false when baseUrl is blank`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "   ",
            contentUrl = "https://inapp-dev.html",
            type = "webview",
            params = null,
            dynamicParamsLoadingStrategy = null
        )
        assertFalse(webViewLayerValidator.isValid(webViewLayerDto))
    }

    @Test
    fun `isValid returns false when contentUrl is null`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "https://inapp.local/popup",
            contentUrl = null,
            type = "webview",
            params = null,
            dynamicParamsLoadingStrategy = null
        )
        assertFalse(webViewLayerValidator.isValid(webViewLayerDto))
    }

    @Test
    fun `isValid returns false when type is not webview`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "https://inapp.local/popup",
            contentUrl = "https://inapp-dev.html",
            type = "image",
            params = null,
            dynamicParamsLoadingStrategy = null
        )
        assertFalse(webViewLayerValidator.isValid(webViewLayerDto))
    }

    @Test
    fun `isValid returns false when item is null`() {
        assertFalse(webViewLayerValidator.isValid(null))
    }

    @Test
    fun `isValid does not check a strategy the layer does not have`() {
        assertTrue(webViewLayerValidator.isValid(validLayer))
        verify(exactly = 0) { strategyValidator.isValid(any()) }
    }

    @Test
    fun `isValid accepts a layer with a valid strategy and rejects a layer with an invalid one`() {
        val strategy = DynamicParamsLoadingStrategyDto(
            type = DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME,
            ticket = null,
            operation = null,
            body = null,
            successCondition = null,
            url = null,
            params = null,
        )
        val layer = validLayer.copy(dynamicParamsLoadingStrategy = strategy)

        every { strategyValidator.isValid(strategy) } returns true
        assertTrue(webViewLayerValidator.isValid(layer))

        every { strategyValidator.isValid(strategy) } returns false
        assertFalse(webViewLayerValidator.isValid(layer))
    }

    @Test
    fun `isValid returns false when contentUrl is blank`() {
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "https://inapp.local/popup",
            contentUrl = "   ",
            type = "webview",
            params = null,
            dynamicParamsLoadingStrategy = null
        )
        assertFalse(webViewLayerValidator.isValid(webViewLayerDto))
    }
}
