package cloud.mindbox.mobile_sdk.inapp.domain.models

import cloud.mindbox.mobile_sdk.inapp.domain.DynamicParamsResult
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarningReason
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

internal class DynamicParamsTest {

    private val strategy = InAppStub.getByOperationStrategy()
    private val params: Map<String, JsonElement> = mapOf("html" to JsonPrimitive("<p>Hello</p>"))
    private val warnings = listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_TIMEOUT))
    private val loaded = DynamicParamsResult.Loaded(params, warnings)

    private val plainPage = Layer.WebViewLayer(baseUrl = "https://inapp.local", contentUrl = "https://inapp.local/plain.html", type = "webview")
    private val personalizedPage = plainPage.copy(contentUrl = "https://inapp.local/personalized.html", dynamicParamsLoadingStrategy = strategy)

    @Test
    fun `a web view in-app takes the strategy of the page it shows`() {
        val variant = InAppStub.getWebView().copy(layers = listOf(personalizedPage, plainPage))

        assertEquals(strategy, variant.dynamicParamsStrategy())
    }

    @Test
    fun `a web view in-app ignores the strategy of a page it does not show`() {
        val variant = InAppStub.getWebView().copy(layers = listOf(plainPage, personalizedPage))

        assertNull(variant.dynamicParamsStrategy())
    }

    @Test
    fun `the loaded params go only to the page a web view in-app shows`() {
        val secondPage = personalizedPage.copy(contentUrl = "https://inapp.local/second.html")
        val variant = InAppStub.getWebView().copy(layers = listOf(personalizedPage, secondPage))

        val personalized = variant.withDynamicParams(loaded) as InAppType.WebView

        assertEquals(listOf(personalizedPage.copy(dynamicParams = params, showWarnings = warnings), secondPage), personalized.layers)
    }

    @Test
    fun `a native modal window ignores the strategy of a web view layer`() {
        val variant = InAppStub.getModalWindow().copy(layers = listOf(personalizedPage))

        assertNull(variant.dynamicParamsStrategy())
        assertSame(variant, variant.withDynamicParams(loaded))
    }

    @Test
    fun `a snackbar ignores the strategy of a web view layer`() {
        val variant = InAppStub.getSnackbar().copy(layers = listOf(personalizedPage))

        assertNull(variant.dynamicParamsStrategy())
        assertSame(variant, variant.withDynamicParams(loaded))
    }

    @Test
    fun `an embedded block takes the strategy of its page and gets the loaded params`() {
        val variant = InAppStub.getEmbedded().copy(layers = listOf(personalizedPage))

        assertEquals(strategy, variant.dynamicParamsStrategy())
        assertEquals(listOf(personalizedPage.copy(dynamicParams = params, showWarnings = warnings)), variant.withDynamicParams(loaded).layers)
    }

    @Test
    fun `the show warnings are those of the page the in-app shows`() {
        val webView = InAppStub.getWebView().copy(layers = listOf(personalizedPage, plainPage))
        val embedded = InAppStub.getEmbedded().copy(layers = listOf(personalizedPage))

        assertEquals(emptyList<InAppShowWarning>(), webView.showWarnings())
        assertEquals(warnings, webView.withDynamicParams(loaded).showWarnings())
        assertEquals(warnings, embedded.withDynamicParams(loaded).showWarnings())
        assertEquals(emptyList<InAppShowWarning>(), InAppStub.getModalWindow().showWarnings())
        assertEquals(emptyList<InAppShowWarning>(), InAppStub.getSnackbar().showWarnings())
    }
}
