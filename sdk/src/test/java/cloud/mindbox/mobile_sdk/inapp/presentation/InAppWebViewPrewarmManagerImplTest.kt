package cloud.mindbox.mobile_sdk.inapp.presentation

import androidx.lifecycle.Lifecycle
import cloud.mindbox.mobile_sdk.InitializeLock
import cloud.mindbox.mobile_sdk.Mindbox
import cloud.mindbox.mobile_sdk.annotations.InternalMindboxApi
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.PayloadBlankDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.PayloadDto
import cloud.mindbox.mobile_sdk.inapp.data.managers.MobileConfigSerializationManagerImpl
import cloud.mindbox.mobile_sdk.inapp.data.managers.PREWARM_INAPP_WEBVIEW_FEATURE
import cloud.mindbox.mobile_sdk.inapp.data.validators.WebViewLayerValidator
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.FeatureToggleManager
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.MobileConfigSerializationManager
import cloud.mindbox.mobile_sdk.inapp.domain.models.Form
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppConfig
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppType
import cloud.mindbox.mobile_sdk.inapp.domain.models.Layer
import cloud.mindbox.mobile_sdk.inapp.webview.InAppWebViewPrewarmEngine
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.managers.DbManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.repository.MindboxPreferences
import cloud.mindbox.mobile_sdk.utils.Constants
import cloud.mindbox.mobile_sdk.utils.RuntimeTypeAdapterFactory
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class, InternalMindboxApi::class)
internal class InAppWebViewPrewarmManagerImplTest {

    private val configuration = Configuration(
        previousInstallationId = "",
        previousDeviceUUID = "",
        endpointId = "Test.Endpoint",
        domain = "api.example.com",
        packageName = "test.package",
        versionName = "1.0",
        versionCode = "1",
        subscribeCustomerIfCreated = false,
        shouldCreateCustomer = false
    )

    private val webViewInApp = InAppStub.getInApp().copy(
        form = Form(
            variants = listOf(
                InAppType.WebView(
                    inAppId = "id",
                    type = "webview",
                    layers = listOf(
                        Layer.WebViewLayer(
                            baseUrl = "https://inapp.local/popup",
                            contentUrl = "https://mobile-static.mindbox.ru/content/index.html",
                            type = "webview",
                            params = emptyMap()
                        )
                    )
                )
            )
        )
    )

    private lateinit var engine: InAppWebViewPrewarmEngine
    private lateinit var gatewayManager: GatewayManager
    private lateinit var featureToggleManager: FeatureToggleManager
    private lateinit var mobileConfigSerializationManager: MobileConfigSerializationManager
    private lateinit var webViewCachePolicy: InAppWebViewCachePolicy
    private val processLifecycleState = MutableStateFlow(Lifecycle.State.STARTED)
    private lateinit var service: InAppWebViewPrewarmManagerImpl

    @Before
    fun setUp() {
        mockkObject(Mindbox)
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher())
        mockkObject(DbManager)
        every { DbManager.listenConfigurations() } returns flowOf(configuration)
        mockkObject(MindboxPreferences)
        every { MindboxPreferences.deviceUuid } returns "test-device-uuid"
        mockkObject(InitializeLock)
        coEvery { InitializeLock.await(any()) } returns Unit
        mockkObject(MindboxLoggerImpl)
        engine = mockk(relaxed = true)
        gatewayManager = mockk(relaxed = true)
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } returns "<html></html>"
        featureToggleManager = mockk(relaxed = true) {
            every { isEnabled(any()) } returns true
        }
        // spyk, not a plain instance: lets tests verify the cached config blank is
        // deserialized only once and shared with the cache policy, not parsed twice.
        mobileConfigSerializationManager = spyk(MobileConfigSerializationManagerImpl(gson = configGson()))
        webViewCachePolicy = InAppWebViewCachePolicy(mobileConfigSerializationManager)
        service = InAppWebViewPrewarmManagerImpl(
            engine = engine,
            mobileConfigSerializationManager = mobileConfigSerializationManager,
            gatewayManager = lazyOf(gatewayManager),
            inAppValidator = mockk(relaxed = true) {
                every { validateInAppVersion(any()) } returns true
            },
            webViewLayerValidator = WebViewLayerValidator(dynamicParamsLoadingStrategyValidator = mockk()),
            learnedHostsStore = mockk(relaxed = true) {
                every { hosts(any()) } returns listOf("learned-cdn.mindbox.ru")
            },
            featureToggleManager = featureToggleManager,
            webViewCachePolicy = webViewCachePolicy,
            processLifecycleState = processLifecycleState
        )
    }

    @After
    fun tearDown() {
        unmockkObject(Mindbox)
        unmockkObject(DbManager)
        unmockkObject(MindboxPreferences)
        unmockkObject(InitializeLock)
        unmockkObject(MindboxLoggerImpl)
    }

    private fun configWith(vararg inApps: cloud.mindbox.mobile_sdk.inapp.domain.models.InApp) = InAppConfig(
        inApps = inApps.toList(),
        monitoring = emptyList(),
        operations = emptyMap(),
        abtests = emptyList()
    )

    @Test
    fun `prewarmResources loads preconnect and content page once`() {
        service.prewarmResources(configWith(webViewInApp))
        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 1) {
            engine.loadPreconnectPage(
                html = match { html ->
                    html.contains("https://mobile-static.mindbox.ru") &&
                        html.contains("https://api.example.com") &&
                        html.contains("https://learned-cdn.mindbox.ru")
                },
                baseUrl = "https://inapp.local/popup",
                userAgentSuffix = any()
            )
        }
        coVerify(exactly = 1) {
            gatewayManager.fetchWebViewContent("https://mobile-static.mindbox.ru/content/index.html", shouldCache = true)
        }
        verify(exactly = 1) {
            engine.loadContentPage(
                html = "<html></html>",
                // Official prewarm contract: the content page's document URL carries the params.
                baseUrl = "https://inapp.local/popup?prewarm=1&endpointId=Test.Endpoint&deviceUuid=test-device-uuid",
                userAgentSuffix = any()
            )
        }
    }

    @Test
    fun `prewarm webview is released by network idle well before the hard cap`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        // Page reports a stable resource list whose last download finished long ago.
        every { engine.evaluateJavaScript(any(), any()) } answers {
            secondArg<(String?) -> Unit>().invoke("\"6:5000\"")
        }

        service.prewarmResources(configWith(webViewInApp))
        verify(exactly = 0) { engine.release() }

        // Two stable polls after the baseline one -> idle at the third second, not at 30s.
        advanceTimeBy(3_100)
        verify(exactly = 1) { engine.release() }
        verify(exactly = 0) { engine.abort() }
    }

    @Test
    fun `garbage probes are charged the probe timeout and drain the cap budget early`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        every { engine.evaluateJavaScript(any(), any()) } answers {
            secondArg<(String?) -> Unit>().invoke("\"\"")
        }

        service.prewarmResources(configWith(webViewInApp))

        // Each 1s poll yields a garbage (null) probe charged the 2s probe timeout on top of
        // its own second, so the 30-unit budget drains after 10 polls — the cap is a
        // wall-clock bound even when the page never answers usefully.
        advanceTimeBy(9_500)
        verify(exactly = 0) { engine.release() }
        advanceTimeBy(1_000)
        verify(exactly = 1) { engine.release() }
    }

    @Test
    fun `a real show during the settle poll stops the poller at the next tick`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        // The page keeps downloading (entry count grows every poll), so the poll never
        // goes idle by itself.
        var count = 0
        every { engine.evaluateJavaScript(any(), any()) } answers {
            count++
            secondArg<(String?) -> Unit>().invoke("\"$count:100\"")
        }

        service.prewarmResources(configWith(webViewInApp))
        advanceTimeBy(2_500)
        service.onRealShowWillStart()
        advanceTimeBy(60_000)

        // The poller stops (job cancelled; the per-tick hasAborted guard is the backstop):
        // the terminal abort stays the only teardown, no second release lands mid-show.
        verify(exactly = 1) { engine.abort() }
        verify(exactly = 0) { engine.release() }
    }

    @Test
    fun `terminal preempt during the content fetch prevents both the content load and the settle poll`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        // The real show starts while the prewarm is suspended in the content fetch.
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } coAnswers {
            service.onRealShowWillStart()
            "<html></html>"
        }

        service.prewarmResources(configWith(webViewInApp))
        advanceTimeBy(31_000)

        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
        // Only the terminal abort released the engine; no zombie poll produced a second one.
        verify(exactly = 1) { engine.abort() }
        verify(exactly = 0) { engine.release() }
    }

    @Test
    fun `a no-layers config arriving mid-fetch stops the content load from resurrecting a webview`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        coEvery { gatewayManager.fetchWebViewContent(any(), any()) } coAnswers {
            service.prewarmResources(configWith(InAppStub.getInApp()))
            "<html></html>"
        }

        service.prewarmResources(configWith(webViewInApp))
        advanceTimeBy(31_000)

        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
        // The resumed prewarm must RELEASE, not bare-return: its preconnect load already
        // created a WebView, and this path schedules no settle poll to free it later.
        // (First release comes from the no-layers branch itself, second from the resume.)
        verify(exactly = 2) { engine.release() }
    }

    @Test
    fun `a no-layers config arriving before the preconnect load keeps the webview from being created`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        // The fresh no-layers config lands while the prewarm is suspended reading the
        // saved configuration — before it has touched the engine at all.
        every { DbManager.listenConfigurations() } answers {
            service.prewarmResources(configWith(InAppStub.getInApp()))
            flowOf(configuration)
        }

        service.prewarmResources(configWith(webViewInApp))
        advanceTimeBy(31_000)

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `an attempt without a saved configuration does not consume the one-shot`() {
        every { DbManager.listenConfigurations() } returnsMany listOf(
            kotlinx.coroutines.flow.emptyFlow(),
            flowOf(configuration)
        )

        // First attempt: configuration read fails -> skipped, one-shot must survive.
        service.prewarmResources(configWith(webViewInApp))
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }

        // Second attempt with a readable configuration warms normally.
        service.prewarmResources(configWith(webViewInApp))
        verify(exactly = 1) {
            engine.loadContentPage(
                any(),
                "https://inapp.local/popup?prewarm=1&endpointId=Test.Endpoint&deviceUuid=test-device-uuid",
                any()
            )
        }
    }

    @Test
    fun `an attempt that trips the no-layers recheck does not consume the one-shot`() {
        // The fresh no-layers config lands while this attempt is suspended reading the
        // saved configuration — before the CAS. Per the doc comment, only an attempt that
        // reaches the engine may consume the one-shot: this one must not.
        every { DbManager.listenConfigurations() } answers {
            service.prewarmResources(configWith(InAppStub.getInApp()))
            flowOf(configuration)
        }

        service.prewarmResources(configWith(webViewInApp))
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }

        // A later, valid attempt must still be able to warm — the one-shot survived.
        every { DbManager.listenConfigurations() } returns flowOf(configuration)
        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 1) {
            engine.loadContentPage(
                any(),
                "https://inapp.local/popup?prewarm=1&endpointId=Test.Endpoint&deviceUuid=test-device-uuid",
                any()
            )
        }
    }

    @Test
    fun `prewarmResources releases warm webview when config has no webview inapps`() {
        service.prewarmResources(configWith(InAppStub.getInApp()))

        verify(exactly = 1) { engine.release() }
        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `prewarmResources releases warm webview and skips warming when the feature toggle is off`() {
        every { featureToggleManager.isEnabled(PREWARM_INAPP_WEBVIEW_FEATURE) } returns false

        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 1) { engine.release() }
        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
        coVerify(exactly = 0) { gatewayManager.fetchWebViewContent(any(), any()) }
    }

    @Test
    fun `prewarmResources warms normally once the feature toggle turns back on`() {
        every { featureToggleManager.isEnabled(PREWARM_INAPP_WEBVIEW_FEATURE) } returns false
        service.prewarmResources(configWith(webViewInApp))
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }

        every { featureToggleManager.isEnabled(PREWARM_INAPP_WEBVIEW_FEATURE) } returns true
        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 1) {
            engine.loadContentPage(
                any(),
                "https://inapp.local/popup?prewarm=1&endpointId=Test.Endpoint&deviceUuid=test-device-uuid",
                any()
            )
        }
    }

    @Test
    fun `real show preempts prewarm terminally and blocks later attempts`() {
        service.onRealShowWillStart()
        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 1) { engine.abort() }
        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `terminate aborts the engine and blocks later attempts, same as a real show`() {
        service.terminate()
        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 1) { engine.abort() }
        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `terminate stops an in-flight settle poll like onRealShowWillStart does`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        var count = 0
        every { engine.evaluateJavaScript(any(), any()) } answers {
            count++
            secondArg<(String?) -> Unit>().invoke("\"$count:100\"")
        }

        service.prewarmResources(configWith(webViewInApp))
        advanceTimeBy(2_500)
        service.terminate()
        advanceTimeBy(60_000)

        verify(exactly = 1) { engine.abort() }
        verify(exactly = 0) { engine.release() }
    }

    @Test
    fun `prewarmOnInit warms from cached config without validation pipeline`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()

        service.prewarmOnInit()

        verify(exactly = 1) { engine.loadPreconnectPage(any(), "https://inapp.local/popup", any()) }
        verify(exactly = 1) {
            engine.loadContentPage(
                any(),
                "https://inapp.local/popup?prewarm=1&endpointId=Test.Endpoint&deviceUuid=test-device-uuid",
                any()
            )
        }
    }

    @Test
    fun `prewarmOnInit awaits the migration lock before reading the cached config`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()

        service.prewarmOnInit()

        coVerify(exactly = 1) { InitializeLock.await(InitializeLock.State.MIGRATION) }
    }

    @Test
    fun `prewarmOnInit is a no-op once a prior attempt already reached the engine`() {
        // Reaches the engine and consumes the one-shot.
        service.prewarmResources(configWith(webViewInApp))
        clearMocks(MindboxPreferences, answers = false)

        service.prewarmOnInit()

        // Not even the cheap cached-config read happens on the short-circuited path.
        verify(exactly = 0) { MindboxPreferences.inAppConfig }
        coVerify(exactly = 0) { InitializeLock.await(any()) }
    }

    @Test
    fun `prewarmOnInit does not warm a modal whose first layer is not webview`() {
        // Same gate as the real pipeline (InAppMapper): webview must be the FIRST layer of
        // the modal to ever become a WebView in-app; an image-then-webview modal never will.
        every { MindboxPreferences.inAppConfig } returns """
        {
          "inapps": [
            {
              "id": "cached-webview",
              "sdkVersion": { "min": 1, "max": null },
              "targeting": { "${'$'}type": "true" },
              "form": {
                "variants": [
                  {
                    "${'$'}type": "modal",
                    "content": {
                      "background": {
                        "layers": [
                          { "${'$'}type": "image" },
                          {
                            "${'$'}type": "webview",
                            "baseUrl": "https://inapp.local/popup",
                            "contentUrl": "https://mobile-static.mindbox.ru/content/index.html",
                            "params": { "formId": "159510" }
                          }
                        ]
                      },
                      "elements": []
                    }
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

        service.prewarmOnInit()

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `prewarmOnInit does nothing without cached config`() {
        every { MindboxPreferences.inAppConfig } returns ""

        service.prewarmOnInit()

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
    }

    @Test
    fun `prewarmOnInit does nothing when the cached config disables the feature toggle`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson(prewarmToggle = false)

        service.prewarmOnInit()

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `prewarmOnInit warms when the cached config explicitly enables the feature toggle`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson(prewarmToggle = true)

        service.prewarmOnInit()

        verify(exactly = 1) { engine.loadPreconnectPage(any(), "https://inapp.local/popup", any()) }
    }

    @Test
    fun `the page is warmed past the volley cache when the cached config turns the cache toggle off`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson(prewarmToggle = true, cacheToggle = false)

        service.prewarmOnInit()

        coVerify(exactly = 1) { gatewayManager.fetchWebViewContent(any(), shouldCache = false) }
    }

    @Test
    fun `prewarmOnInit primes the cache toggle from its own parse instead of a second deserialize`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson(prewarmToggle = true, cacheToggle = false)

        service.prewarmOnInit()

        assertEquals(false, webViewCachePolicy.isCacheEnabled)
        verify(exactly = 1) { mobileConfigSerializationManager.deserializeToConfigDtoBlank(any()) }
    }

    @Test
    fun `no-cache retry restarts the settle budget so the healing load gets its own 30s`() = runTest {
        every { Mindbox.mindboxScope } returns CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        // The page never goes idle (entry count keeps growing) -> only the hard cap releases.
        var count = 0
        every { engine.evaluateJavaScript(any(), any()) } answers {
            count++
            secondArg<(String?) -> Unit>().invoke("\"$count:100\"")
        }

        service.prewarmResources(configWith(webViewInApp))
        val retryCallback = io.mockk.slot<() -> Unit>()
        verify { engine.onNoCacheRetryStarted = capture(retryCallback) }

        // The engine reports a no-cache reload just before the original budget would expire.
        advanceTimeBy(29_000)
        verify(exactly = 0) { engine.release() }
        retryCallback.captured.invoke()

        // Old budget (would fire at 30s) is cancelled; the fresh one runs a full 30s more.
        advanceTimeBy(29_000)
        verify(exactly = 0) { engine.release() }
        advanceTimeBy(2_000)
        verify(exactly = 1) { engine.release() }
    }

    @Test
    fun `prewarmOnInit primes the cache toggle even when the prewarm toggle is off`() {
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson(prewarmToggle = false, cacheToggle = false)

        service.prewarmOnInit()

        assertEquals(false, webViewCachePolicy.isCacheEnabled)
    }

    @Test
    fun `prewarmOnInit in a background process creates no webview until the app comes to the foreground`() {
        processLifecycleState.value = Lifecycle.State.CREATED
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()

        service.prewarmOnInit()

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        coVerify(exactly = 0) { gatewayManager.fetchWebViewContent(any(), any()) }

        processLifecycleState.value = Lifecycle.State.STARTED

        verify(exactly = 1) { engine.loadPreconnectPage(any(), "https://inapp.local/popup", any()) }
        verify(exactly = 1) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `prewarmResources in a background process creates no webview until the app comes to the foreground`() {
        processLifecycleState.value = Lifecycle.State.CREATED

        service.prewarmResources(configWith(webViewInApp))

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        coVerify(exactly = 0) { gatewayManager.fetchWebViewContent(any(), any()) }

        processLifecycleState.value = Lifecycle.State.STARTED

        verify(exactly = 1) { engine.loadPreconnectPage(any(), "https://inapp.local/popup", any()) }
        verify(exactly = 1) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `terminate during the background wait keeps the prewarm from ever reaching the engine`() {
        processLifecycleState.value = Lifecycle.State.CREATED
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()
        service.prewarmOnInit()

        service.terminate()
        processLifecycleState.value = Lifecycle.State.STARTED

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `a no-layers config during the background wait keeps the prewarm from creating a webview`() {
        processLifecycleState.value = Lifecycle.State.CREATED
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()
        service.prewarmOnInit()

        service.prewarmResources(configWith(InAppStub.getInApp()))
        processLifecycleState.value = Lifecycle.State.STARTED

        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
        verify(exactly = 0) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `both prewarm stages waiting in the background reach the engine once when the app comes to the foreground`() {
        processLifecycleState.value = Lifecycle.State.CREATED
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()
        service.prewarmOnInit()
        service.prewarmResources(configWith(webViewInApp))

        processLifecycleState.value = Lifecycle.State.STARTED

        verify(exactly = 1) { engine.loadPreconnectPage(any(), any(), any()) }
        coVerify(exactly = 1) { gatewayManager.fetchWebViewContent(any(), any()) }
        verify(exactly = 1) { engine.loadContentPage(any(), any(), any()) }
    }

    @Test
    fun `a scope cancelled while a stage waits for the foreground ends the stage without reporting an error`() {
        val scope = CoroutineScope(UnconfinedTestDispatcher())
        every { Mindbox.mindboxScope } returns scope
        processLifecycleState.value = Lifecycle.State.CREATED
        every { MindboxPreferences.inAppConfig } returns cachedConfigJson()
        service.prewarmOnInit()

        scope.cancel()
        processLifecycleState.value = Lifecycle.State.STARTED

        verify(exactly = 0) { MindboxLoggerImpl.e(any(), any(), any()) }
        verify(exactly = 0) { engine.loadPreconnectPage(any(), any(), any()) }
    }

    @Test
    fun `a stage that fails is still reported as an error`() {
        coEvery { InitializeLock.await(any()) } throws IllegalStateException("migration failed")

        service.prewarmOnInit()

        verify(exactly = 1) { MindboxLoggerImpl.e(any(), any(), any<IllegalStateException>()) }
    }

    /** Same `${'$'}type` adapters the production gson registers for the form payload path. */
    private fun configGson(): Gson = GsonBuilder()
        .registerTypeAdapterFactory(
            RuntimeTypeAdapterFactory
                .of(PayloadBlankDto::class.java, Constants.TYPE_JSON_NAME, true)
                .registerSubtype(PayloadBlankDto.ModalWindowBlankDto::class.java, PayloadDto.ModalWindowDto.MODAL_JSON_NAME)
                .registerSubtype(PayloadBlankDto.SnackBarBlankDto::class.java, PayloadDto.SnackbarDto.SNACKBAR_JSON_NAME)
        )
        .registerTypeAdapterFactory(
            RuntimeTypeAdapterFactory
                .of(BackgroundDto.LayerDto::class.java, Constants.TYPE_JSON_NAME, true)
                .registerSubtype(
                    BackgroundDto.LayerDto.ImageLayerDto::class.java,
                    BackgroundDto.LayerDto.ImageLayerDto.IMAGE_TYPE_JSON_NAME
                )
                .registerSubtype(
                    BackgroundDto.LayerDto.WebViewLayerDto::class.java,
                    BackgroundDto.LayerDto.WebViewLayerDto.WEBVIEW_TYPE_JSON_NAME
                )
        )
        .create()

    private fun cachedConfigJson(prewarmToggle: Boolean? = null, cacheToggle: Boolean? = null): String {
        val toggles = listOfNotNull(
            prewarmToggle?.let { "\"MobileSdkShouldPrewarmInAppWebView\": $it" },
            cacheToggle?.let { "\"MobileSdkShouldCacheInAppWebView\": $it" }
        )
        val settings = toggles.takeIf { it.isNotEmpty() }
            ?.let { ", \"settings\": { \"featureToggles\": { ${it.joinToString(", ")} } }" }
            .orEmpty()
        return """
        {
          "inapps": [
            {
              "id": "cached-webview",
              "sdkVersion": { "min": 1, "max": null },
              "targeting": { "${'$'}type": "true" },
              "form": {
                "variants": [
                  {
                    "${'$'}type": "modal",
                    "content": {
                      "background": {
                        "layers": [
                          {
                            "${'$'}type": "webview",
                            "baseUrl": "https://inapp.local/popup",
                            "contentUrl": "https://mobile-static.mindbox.ru/content/index.html",
                            "params": { "formId": "159510" }
                          }
                        ]
                      },
                      "elements": []
                    }
                  }
                ]
              }
            }
          ]$settings
        }
            """.trimIndent()
    }
}
