package cloud.mindbox.mobile_sdk.inapp.presentation.view

import cloud.mindbox.mobile_sdk.inapp.presentation.stubRenderTime
import cloud.mindbox.mobile_sdk.models.operation.request.FailureReason
import cloud.mindbox.mobile_sdk.utils.setMindboxScope
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.CompletableDeferred
import cloud.mindbox.mobile_sdk.Mindbox
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.di.modules.AppModule
import cloud.mindbox.mobile_sdk.di.modules.DataModule
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.InAppActionCallbacks
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.interactors.InAppInteractor
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.InAppFailureTracker
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppTypeWrapper
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppCallback
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppMessageManager
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppWebViewCachePolicy
import cloud.mindbox.mobile_sdk.inapp.presentation.MindboxView
import cloud.mindbox.mobile_sdk.inapp.presentation.OnShowInAppOutcome
import cloud.mindbox.mobile_sdk.inapp.presentation.ShowInAppOutcome
import cloud.mindbox.mobile_sdk.inapp.webview.WebViewController
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.managers.DbManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.InAppStub
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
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

@RunWith(RobolectricTestRunner::class)
class WebViewInAppViewHolderTest {

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val realGson = DataModule(mockk(relaxed = true), mockk(relaxed = true)).gson

    private val gatewayManager: GatewayManager = mockk()
    private val inAppFailureTracker: InAppFailureTracker = mockk(relaxed = true)
    private val inAppCallback: InAppCallback = mockk(relaxed = true)
    private val inAppActionCallbacks: InAppActionCallbacks = mockk(relaxed = true)
    private val inAppInteractor: InAppInteractor = mockk()
    private val inAppMessageManager: InAppMessageManager = mockk()
    private val webViewCachePolicy: InAppWebViewCachePolicy = mockk {
        every { isCacheEnabled } returns false
    }
    private val onBackPress = slot<() -> Unit>()
    private val backPressRegistrar: BackPressRegistrar = mockk {
        every { register(any(), capture(onBackPress)) } returns BackRegistration {}
    }

    private var closeCount = 0
    private lateinit var holder: WebViewInAppViewHolder
    private lateinit var webView: WebView

    @Before
    fun setUp() {
        MindboxDI.appModule = mockk<AppModule>(relaxed = true) {
            every { gson } returns realGson
            every { gatewayManager } returns this@WebViewInAppViewHolderTest.gatewayManager
            every { appContext } returns application
            every { inAppFailureTracker } returns this@WebViewInAppViewHolderTest.inAppFailureTracker
            every { inAppInteractor } returns this@WebViewInAppViewHolderTest.inAppInteractor
            every { inAppMessageManager } returns this@WebViewInAppViewHolderTest.inAppMessageManager
            every { webViewCachePolicy } returns this@WebViewInAppViewHolderTest.webViewCachePolicy
            stubBridgeHelpers(application)
        }
        mockkObject(DbManager)
        mockkObject(MindboxLoggerImpl)
        every { DbManager.listenConfigurations() } returns flowOf(mockk<Configuration>(relaxed = true))
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } returns "<html>inapp</html>"

        holder = WebViewInAppViewHolder(
            wrapper = InAppTypeWrapper(
                inAppType = InAppStub.getWebView().copy(inAppId = "inapp-id"),
                inAppActionCallbacks = inAppActionCallbacks,
                renderTime = stubRenderTime(),
            ),
            controller = InAppViewHolder.InAppController {
                closeCount++
                holder.onClose()
            },
            inAppCallback = inAppCallback,
        )
    }

    @After
    fun tearDown() {
        holder.onClose()
        unmockkObject(DbManager)
        unmockkObject(MindboxLoggerImpl)
    }

    private fun showAndAwaitPageLoad() {
        holder.show(object : MindboxView {
            override val container: ViewGroup = FrameLayout(application)
            override val backPressRegistrar: BackPressRegistrar = this@WebViewInAppViewHolderTest.backPressRegistrar

            override fun requestPermission() = Unit
        })
        val field = WebViewInAppViewHolder::class.java.getDeclaredField("webViewController")
        field.isAccessible = true
        webView = (field.get(holder) as WebViewController).view as WebView
        await { shadowOf(webView).lastLoadDataWithBaseURL != null }
    }

    @Test
    fun `the page is fetched through the cache when the cache toggle is on`() {
        every { webViewCachePolicy.isCacheEnabled } returns true

        showAndAwaitPageLoad()

        coVerify(exactly = 1) { gatewayManager.fetchWebViewContent(any(), shouldCache = true) }
    }

    @Test
    fun `the page is fetched past the cache when the cache toggle is off`() {
        showAndAwaitPageLoad()

        coVerify(exactly = 1) { gatewayManager.fetchWebViewContent(any(), shouldCache = false) }
    }

    @Test
    fun `a soft re-initialization of the SDK does not cancel an in-app's page load`() {
        val page = CompletableDeferred<String>()
        var isFetching = false
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } coAnswers {
            isFetching = true
            page.await()
        }
        holder.show(object : MindboxView {
            override val container: ViewGroup = FrameLayout(application)
            override val backPressRegistrar: BackPressRegistrar = this@WebViewInAppViewHolderTest.backPressRegistrar

            override fun requestPermission() = Unit
        })
        await { isFetching }

        Mindbox.mindboxScope.cancel()
        setMindboxScope(CoroutineScope(Dispatchers.Default + SupervisorJob() + Mindbox.coroutineExceptionHandler))
        page.complete("<html>inapp</html>")

        val field = WebViewInAppViewHolder::class.java.getDeclaredField("webViewController")
        field.isAccessible = true
        val shownWebView = (field.get(holder) as WebViewController).view as WebView
        await { shadowOf(shownWebView).lastLoadDataWithBaseURL != null }
    }

    @Test
    fun `pushes reach the page in the order they were made even before the sdk dispatcher runs`() {
        showAndAwaitPageLoad()
        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idle()
        val originalScope = Mindbox.mindboxScope
        try {
            setMindboxScope(CoroutineScope(StandardTestDispatcher()))

            holder.push(WebViewAction.CART_CHANGED, """{"cart":[1]}""")
            holder.push(WebViewAction.CART_CHANGED, """{"cart":[2]}""")

            mainLooper.runOneTask()
            assertEquals("""{"cart":[1]}""", lastOutgoingMessage()?.get("payload")?.asString)
            mainLooper.runOneTask()
            assertEquals("""{"cart":[2]}""", lastOutgoingMessage()?.get("payload")?.asString)
        } finally {
            setMindboxScope(originalScope)
        }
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

    private fun postFromPage(
        action: String,
        id: String,
        type: String = "request",
        payload: String = "{}",
    ) {
        queueFromPage(action = action, id = id, type = type, payload = payload)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun queueFromPage(
        action: String,
        id: String,
        type: String = "request",
        payload: String = "{}",
    ) {
        val json = """{"type":"$type","action":"$action","payload":${Gson().toJson(payload)},"id":"$id","version":1,"timestamp":1}"""
        val bridge = shadowOf(webView).getJavascriptInterface("SdkBridge")
        val postMessage = bridge.javaClass.getDeclaredMethod("postMessage", String::class.java)
        postMessage.isAccessible = true
        postMessage.invoke(bridge, json)
    }

    private fun lastOutgoingMessage(): JsonObject? {
        val script = shadowOf(webView).lastEvaluatedJavascript ?: return null
        val quoted = Regex("""emit\((".*")\);return""").find(script)?.groupValues?.get(1) ?: return null
        val json = JSONTokener(quoted).nextValue() as String
        return JsonParser.parseString(json).asJsonObject
    }

    private fun lastOutgoingPayload(): JsonObject? =
        lastOutgoingMessage()?.get("payload")?.asString?.let { JsonParser.parseString(it).asJsonObject }

    private fun failLastDelivery() {
        shadowOf(webView).lastEvaluatedJavascriptCallback.onReceiveValue("false")
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `a message the page did not take after the show sends no failure and keeps the in-app`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")
        verify(exactly = 1) { inAppActionCallbacks.onInAppShown.onShown() }
        postFromPage(action = "log", id = "log-1")
        await { lastOutgoingMessage()?.get("id")?.asString == "log-1" }

        failLastDelivery()

        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
        assertEquals(0, closeCount)
    }

    @Test
    fun `a back the page did not take still closes the in-app and sends no failure`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        onBackPress.captured()
        await { lastOutgoingMessage()?.get("action")?.asString == "back" }
        failLastDelivery()

        assertEquals(1, closeCount)
        verify(exactly = 1) { inAppCallback.onInAppDismissed("inapp-id") }
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `a page error closes the in-app, tells the host once and sends no failure`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        postFromPage(action = "localState.changed", id = "changed-1", type = "error")

        assertEquals(1, closeCount)
        verify(exactly = 1) { inAppCallback.onInAppDismissed("inapp-id") }
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `a page close and a page error queued together tell the host once`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        queueFromPage(action = "close", id = "close-1")
        queueFromPage(action = "localState.changed", id = "changed-1", type = "error")
        shadowOf(Looper.getMainLooper()).idle()

        verify(exactly = 1) { inAppCallback.onInAppDismissed("inapp-id") }
    }

    @Test
    fun `a request the overlay does not serve is answered with not_served, and its detail goes to the log`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        postFromPage(action = "navigationIntercepted", id = "navigation-1")
        await { lastOutgoingMessage()?.get("id")?.asString == "navigation-1" }

        assertEquals("error", lastOutgoingMessage()?.get("type")?.asString)
        assertEquals("""{"error":"not_served"}""", lastOutgoingPayload().toString())
        verify(exactly = 1) {
            MindboxLoggerImpl.e(
                holder,
                "[WebView] Bridge: 'NAVIGATION_INTERCEPTED' navigation-1 refused with not_served for 'inapp-id': " +
                    "Action NAVIGATION_INTERCEPTED is not served on this surface",
            )
        }
    }

    @Test
    fun `filterShowableInapps from the overlay page is answered with the selection made for the overlay`() {
        coEvery { inAppInteractor.filterShowableInAppIds("inapp-id", listOf("story-2", "story-3")) } returns listOf("story-2")
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        postFromPage(action = "filterShowableInapps", id = "filter-1", payload = """{"inappIds":["story-2","story-3"]}""")
        await { lastOutgoingMessage()?.get("id")?.asString == "filter-1" }

        assertEquals("response", lastOutgoingMessage()?.get("type")?.asString)
        assertEquals(listOf("story-2"), lastOutgoingPayload()?.getAsJsonArray("inappIds")?.map { id -> id.asString })
    }

    @Test
    fun `showInApp of an in-app the overlay cannot open keeps the overlay and refuses the page`() {
        val outcome = slot<OnShowInAppOutcome>()
        every { inAppMessageManager.showInAppById("missing", any(), any(), capture(outcome)) } just runs
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        postFromPage(action = "showInApp", id = "show-1", payload = """{"inappId":"missing"}""")
        await { outcome.isCaptured }
        outcome.captured.onOutcome(ShowInAppOutcome.NotShown(BridgeErrorCode.UNKNOWN_INAPP))
        await { lastOutgoingMessage()?.get("id")?.asString == "show-1" }

        assertEquals("error", lastOutgoingMessage()?.get("type")?.asString)
        assertEquals("""{"error":"unknown_inapp"}""", lastOutgoingPayload().toString())
        assertEquals(0, closeCount)
    }

    @Test
    fun `showInApp without an inappId is refused as invalid_payload and keeps the overlay`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        postFromPage(action = "showInApp", id = "show-1", payload = """{"params":{}}""")
        await { lastOutgoingMessage()?.get("id")?.asString == "show-1" }

        assertEquals("""{"error":"invalid_payload"}""", lastOutgoingPayload().toString())
        verify(exactly = 0) { inAppMessageManager.showInAppById(any(), any(), any(), any()) }
        assertEquals(0, closeCount)
    }

    @Test
    fun `the overlay stops being the requester of its showInApp once it closes`() {
        val requesterIsActive = slot<() -> Boolean>()
        every { inAppMessageManager.showInAppById("story-2", any(), capture(requesterIsActive), any()) } just runs
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")
        postFromPage(action = "showInApp", id = "show-1", payload = """{"inappId":"story-2"}""")
        await { requesterIsActive.isCaptured }
        assertTrue(requesterIsActive.captured())

        postFromPage(action = "close", id = "close-1")

        assertFalse(requesterIsActive.captured())
    }

    @Test
    fun `back sent by the page is refused as not_served`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        postFromPage(action = "back", id = "back-1")
        await { lastOutgoingMessage()?.get("id")?.asString == "back-1" }

        assertEquals("error", lastOutgoingMessage()?.get("type")?.asString)
        assertEquals("back", lastOutgoingMessage()?.get("action")?.asString)
        assertEquals("""{"error":"not_served"}""", lastOutgoingMessage()?.get("payload")?.asString)
        assertEquals(0, closeCount)
    }

    @Test
    fun `an action this SDK does not know is refused with the name the page sent`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")

        listOf("show", "", "OPEN_LINK").forEachIndexed { index, action ->
            postFromPage(action = action, id = "unknown-$index")
            await { lastOutgoingMessage()?.get("id")?.asString == "unknown-$index" }

            assertEquals("type for '$action'", "error", lastOutgoingMessage()?.get("type")?.asString)
            assertEquals("action for '$action'", action, lastOutgoingMessage()?.get("action")?.asString)
            assertEquals("payload for '$action'", """{"error":"unknown_action"}""", lastOutgoingMessage()?.get("payload")?.asString)
        }
        assertEquals(0, closeCount)
    }

    @Test
    fun `a message the page did not take is logged with its action and id`() {
        showAndAwaitPageLoad()
        postFromPage(action = "init", id = "init-1")
        postFromPage(action = "log", id = "log-1")
        await { lastOutgoingMessage()?.get("id")?.asString == "log-1" }

        failLastDelivery()

        verify(exactly = 1) {
            MindboxLoggerImpl.w(holder, "[WebView] Bridge: 'LOG' log-1 (response) did not reach the page: false")
        }
    }

    @Test
    fun `an init still queued when the in-app closes is dropped before any handler`() {
        showAndAwaitPageLoad()

        queueFromPage(action = "init", id = "init-1")
        holder.onClose()
        shadowOf(Looper.getMainLooper()).idle()

        verify(exactly = 1) {
            MindboxLoggerImpl.w(any(), "Dropping a page message that reached WebView In-App inapp-id after it was closed")
        }
    }

    private val mindboxView = object : MindboxView {
        override val container: ViewGroup = FrameLayout(application)
        override val backPressRegistrar: BackPressRegistrar = this@WebViewInAppViewHolderTest.backPressRegistrar

        override fun requestPermission() = Unit
    }

    private fun holdPageHtml(): CompletableDeferred<String> {
        val html = CompletableDeferred<String>()
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } coAnswers { html.await() }
        return html
    }

    private fun idleFor(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)

    private fun verifyTimedOut(description: String) {
        verify(exactly = 1) {
            inAppFailureTracker.sendFailure("inapp-id", FailureReason.WEBVIEW_LOAD_FAILED, match { details -> description in details }, any())
        }
        assertEquals(1, closeCount)
    }

    private fun verifyStillWaiting() {
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
        assertEquals(0, closeCount)
    }

    @Test
    fun `a page whose HTML does not arrive in 7 seconds is closed with a failure`() {
        holdPageHtml()
        holder.show(mindboxView)

        idleFor(6_900)
        verifyStillWaiting()
        idleFor(200)

        verifyTimedOut("Page HTML was not fetched within 7s.")
    }

    @Test
    fun `the 7 seconds cover the HTML and the page together`() {
        val html = holdPageHtml()
        holder.show(mindboxView)
        idleFor(5_000)
        html.complete("<html>inapp</html>")
        await { shadowOf(shownWebView()).lastLoadDataWithBaseURL != null }

        idleFor(1_800)
        verifyStillWaiting()
        idleFor(300)

        verifyTimedOut("Page did not send init within 7s.")
    }

    @Test
    fun `the background does not time the page out and the return gives it the whole 7 seconds again`() {
        showAndAwaitPageLoad()
        idleFor(5_000)

        holder.onStop()
        idleFor(60_000)
        verifyStillWaiting()

        holder.reattach(mindboxView)
        idleFor(6_900)
        verifyStillWaiting()
        idleFor(200)
        verifyTimedOut("Page did not send init within 7s.")
    }

    @Test
    fun `HTML that arrives in the background does not start the wait for init`() {
        val html = holdPageHtml()
        holder.show(mindboxView)
        holder.onStop()
        html.complete("<html>inapp</html>")
        await { shadowOf(shownWebView()).lastLoadDataWithBaseURL != null }

        idleFor(60_000)

        verifyStillWaiting()
    }

    @Test
    fun `a return from a dialog that did not stop the screen does not start the 7 seconds over`() {
        showAndAwaitPageLoad()
        idleFor(5_000)

        holder.reattach(mindboxView)
        idleFor(2_100)

        verifyTimedOut("Page did not send init within 7s.")
    }

    @Test
    fun `a page that sent init in the background is not timed out after the return`() {
        showAndAwaitPageLoad()
        holder.onStop()
        postFromPage(action = "init", id = "init-1")

        holder.reattach(mindboxView)
        idleFor(60_000)

        verify(exactly = 1) { inAppActionCallbacks.onInAppShown.onShown() }
        verifyStillWaiting()
    }

    @Test
    fun `the no-cache retry gives the page the whole 7 seconds again`() {
        every { webViewCachePolicy.isCacheEnabled } returns true
        showAndAwaitPageLoad()
        idleFor(5_000)

        failScriptWithHttpError()
        idleFor(6_900)
        verifyStillWaiting()
        idleFor(200)

        verifyTimedOut("no-cache retry attempted: true")
    }

    @Test
    fun `the no-cache retry made in the background waits for the return`() {
        every { webViewCachePolicy.isCacheEnabled } returns true
        showAndAwaitPageLoad()
        holder.onStop()

        failScriptWithHttpError()
        idleFor(60_000)
        verifyStillWaiting()

        holder.reattach(mindboxView)
        idleFor(7_100)
        verifyTimedOut("no-cache retry attempted: true")
    }

    private fun shownWebView(): WebView {
        val field = WebViewInAppViewHolder::class.java.getDeclaredField("webViewController")
        field.isAccessible = true
        return (field.get(holder) as WebViewController).view as WebView
    }

    private fun failScriptWithHttpError() {
        val request = mockk<WebResourceRequest>(relaxed = true) {
            every { url } returns Uri.parse("https://mobile-static.mindbox.ru/tracker.js")
            every { isForMainFrame } returns false
        }
        val response = mockk<WebResourceResponse>(relaxed = true) { every { statusCode } returns 404 }
        shadowOf(webView).webViewClient.onReceivedHttpError(webView, request, response)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
