package cloud.mindbox.mobile_sdk.inapp.presentation.view

import android.app.Application
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.di.modules.AppModule
import cloud.mindbox.mobile_sdk.di.modules.DataModule
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.InAppActionCallbacks
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.InAppFailureTracker
import cloud.mindbox.mobile_sdk.inapp.domain.models.DynamicParamsLoadingStrategy
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppTypeWrapper
import cloud.mindbox.mobile_sdk.inapp.domain.models.Layer
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppCallback
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppWebViewCachePolicy
import cloud.mindbox.mobile_sdk.inapp.presentation.MindboxView
import cloud.mindbox.mobile_sdk.inapp.presentation.stubRenderTime
import cloud.mindbox.mobile_sdk.inapp.webview.WebViewController
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.managers.DbManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.utils.SystemTimeProvider
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import org.json.JSONTokener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class WebViewInAppViewHolderDynamicParamsTest {

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val realGson = DataModule(mockk(relaxed = true), mockk(relaxed = true)).gson

    private val gatewayManager: GatewayManager = mockk()
    private val inAppFailureTracker: InAppFailureTracker = mockk(relaxed = true)
    private val inAppCallback: InAppCallback = mockk(relaxed = true)
    private val inAppActionCallbacks: InAppActionCallbacks = mockk(relaxed = true)
    private val backPressRegistrar: BackPressRegistrar = mockk {
        every { register(any(), any()) } returns BackRegistration {}
    }

    private val strategy = InAppStub.getByOperationStrategy()
    private val loaded = mapOf("html" to JsonPrimitive("<p>personal</p>"))

    private var closeCount = 0
    private lateinit var holder: WebViewInAppViewHolder

    @Before
    fun setUp() {
        MindboxDI.appModule = mockk<AppModule>(relaxed = true) {
            every { gson } returns realGson
            every { gatewayManager } returns this@WebViewInAppViewHolderDynamicParamsTest.gatewayManager
            every { appContext } returns application
            every { timeProvider } returns SystemTimeProvider()
            every { inAppFailureTracker } returns this@WebViewInAppViewHolderDynamicParamsTest.inAppFailureTracker
            every { webViewCachePolicy } returns mockk<InAppWebViewCachePolicy> {
                every { isCacheEnabled } returns false
            }
            stubBridgeHelpers(application)
        }
        mockkObject(DbManager)
        mockkObject(MindboxLoggerImpl)
        every { DbManager.listenConfigurations() } returns flowOf(mockk<Configuration>(relaxed = true))
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } returns "<html>inapp</html>"
    }

    @After
    fun tearDown() {
        holder.onClose()
        unmockkObject(DbManager)
        unmockkObject(MindboxLoggerImpl)
    }

    @Test
    fun `ready is answered at once with the params loaded at selection and they stay out of the log`() {
        show(strategy, loaded)
        val webView = awaitPageLoad()

        postFromPage(webView, action = "ready", id = "ready-1")

        assertEquals("ready-1", lastOutgoingMessage(webView)?.get("id")?.asString)
        val payload = lastOutgoingPayload(webView)!!
        assertEquals("<p>personal</p>", payload.get("html").asString)
        assertEquals("inapp-id", payload.get("inappId").asString)
        verify(exactly = 0) { MindboxLoggerImpl.i(any(), match { message -> "<p>personal</p>" in message }) }
        postFromPage(webView, action = "init", id = "init-1")
        verify(exactly = 1) { inAppActionCallbacks.onInAppShown.onShown() }
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
        assertEquals(0, closeCount)
    }

    @Test
    fun `an in-app without a strategy answers ready without params`() {
        show(strategy = null, params = null)
        val webView = awaitPageLoad()

        postFromPage(webView, action = "ready", id = "ready-1")

        assertEquals("ready-1", lastOutgoingMessage(webView)?.get("id")?.asString)
        assertFalse(lastOutgoingPayload(webView)!!.has("html"))
        postFromPage(webView, action = "init", id = "init-1")
        idleFor(8_000)
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
        assertTrue(closeCount == 0)
    }

    private fun show(strategy: DynamicParamsLoadingStrategy?, params: Map<String, JsonElement>?) {
        val webView = InAppStub.getWebView()
        val layer = (webView.layers.single() as Layer.WebViewLayer).copy(dynamicParamsLoadingStrategy = strategy, dynamicParams = params)
        holder = WebViewInAppViewHolder(
            wrapper = InAppTypeWrapper(
                inAppType = webView.copy(inAppId = "inapp-id", layers = listOf(layer)),
                inAppActionCallbacks = inAppActionCallbacks,
                renderTime = stubRenderTime(),
            ),
            controller = InAppViewHolder.InAppController {
                closeCount++
                holder.onClose()
            },
            inAppCallback = inAppCallback,
        )
        holder.show(object : MindboxView {
            override val container: ViewGroup = FrameLayout(application)
            override val backPressRegistrar: BackPressRegistrar = this@WebViewInAppViewHolderDynamicParamsTest.backPressRegistrar

            override fun requestPermission() = Unit
        })
    }

    private fun webViewController(): WebViewController? {
        val field = WebViewInAppViewHolder::class.java.getDeclaredField("webViewController")
        field.isAccessible = true
        return field.get(holder) as WebViewController?
    }

    private fun awaitPageLoad(): WebView {
        await { webViewController() != null }
        val webView = webViewController()!!.view as WebView
        await { shadowOf(webView).lastLoadDataWithBaseURL != null }
        return webView
    }

    private fun idleFor(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
    }

    private fun await(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Condition not met within ${timeoutMs}ms")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun postFromPage(webView: WebView, action: String, id: String) {
        val json = """{"type":"request","action":"$action","payload":${Gson().toJson("{}")},"id":"$id","version":1,"timestamp":1}"""
        val bridge = shadowOf(webView).getJavascriptInterface("SdkBridge")
        val postMessage = bridge.javaClass.getDeclaredMethod("postMessage", String::class.java)
        postMessage.isAccessible = true
        postMessage.invoke(bridge, json)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun lastOutgoingMessage(webView: WebView): JsonObject? {
        val script = shadowOf(webView).lastEvaluatedJavascript ?: return null
        val quoted = Regex("""emit\((".*")\);return""").find(script)?.groupValues?.get(1) ?: return null
        val json = JSONTokener(quoted).nextValue() as String
        return JsonParser.parseString(json).asJsonObject
    }

    private fun lastOutgoingPayload(webView: WebView): JsonObject? =
        lastOutgoingMessage(webView)?.get("payload")?.asString?.let { payload -> JsonParser.parseString(payload).asJsonObject }
}
