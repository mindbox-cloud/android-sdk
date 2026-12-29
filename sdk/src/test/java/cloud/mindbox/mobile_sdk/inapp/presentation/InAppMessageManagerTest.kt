package cloud.mindbox.mobile_sdk.inapp.presentation

import cloud.mindbox.mobile_sdk.authentication.AppReturnWaits
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppType
import cloud.mindbox.mobile_sdk.inapp.domain.models.Form
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarningReason
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.ShowReservationOutcome
import android.util.Log
import cloud.mindbox.mobile_sdk.inapp.data.managers.SEND_INAPP_TAGS_FEATURE
import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionState
import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionStorageManager
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.InAppActionCallbacks
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.interactors.InAppInteractor
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.interactors.InAppToShow
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.FeatureToggleManager
import cloud.mindbox.mobile_sdk.inapp.domain.models.DynamicParamsLoadingStrategy
import cloud.mindbox.mobile_sdk.inapp.domain.models.InApp
import cloud.mindbox.mobile_sdk.inapp.domain.models.Layer
import cloud.mindbox.mobile_sdk.inapp.presentation.view.BridgeErrorCode
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.managers.UserVisitManager
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.Timestamp
import com.google.gson.JsonPrimitive
import cloud.mindbox.mobile_sdk.monitoring.domain.interfaces.MonitoringInteractor
import cloud.mindbox.mobile_sdk.repository.MindboxPreferences
import cloud.mindbox.mobile_sdk.sortByPriority
import cloud.mindbox.mobile_sdk.utils.LoggingExceptionHandler
import cloud.mindbox.mobile_sdk.utils.PausableStopwatch
import cloud.mindbox.mobile_sdk.utils.SystemTimeProvider
import cloud.mindbox.mobile_sdk.utils.mockLogger
import cloud.mindbox.mobile_sdk.utils.mockPreferencesConfigSetter
import com.android.volley.NetworkResponse
import com.android.volley.VolleyError
import io.mockk.*
import io.mockk.impl.annotations.MockK
import io.mockk.junit4.MockKRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class InAppMessageManagerTest {

    @get:Rule
    val mockkRule = MockKRule(this)

    @MockK
    private lateinit var inAppMessageInteractor: InAppInteractor

    @MockK
    private lateinit var inAppMessageViewDisplayer: InAppMessageViewDisplayer

    private lateinit var inAppMessageManager: InAppMessageManagerImpl

    @MockK
    private lateinit var monitoringRepository: MonitoringInteractor

    private val sessionState = SessionState()
    private val sessionStorageManager = mockk<SessionStorageManager>(relaxUnitFun = true) { every { state } returns sessionState }

    private val userVisitManager = mockk<UserVisitManager>()

    private val inAppMessageDelayedManager = mockk<InAppMessageDelayedManager>()

    private val testDispatcher = StandardTestDispatcher()

    private val timeProvider = mockk<SystemTimeProvider> {
        every { monotonicMillis() } returns Milliseconds(0L)
        every { monotonicElapsedSince(any()) } returns Milliseconds(0L)
    }

    private val featureToggleManager = mockk<FeatureToggleManager>()

    /**
     * sets a thread to be used as main dispatcher for running on JVM
     * **/
    @Before
    fun onTestStart() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(MindboxPreferences)
        mockkStatic(Log::class)
        mockLogger()
        coEvery {
            inAppMessageInteractor.listenToTargetingEvents()
        } just runs
        every { featureToggleManager.isEnabled(any()) } returns true
        coEvery { inAppMessageInteractor.withDynamicParams(any(), any()) } answers { firstArg() }
        every {
            Log.isLoggable(any(), any())
        }.answers {
            true
        }
    }

    @After
    fun onTestFinish() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    @Test
    fun `in app config is being fetched`() = runTest {
        mockPreferencesConfigSetter()
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery {
            inAppMessageInteractor.fetchMobileConfig()
        } just runs
        inAppMessageManager.requestConfig()
        advanceUntilIdle();
        {
            coVerify(exactly = 1) { inAppMessageInteractor.fetchMobileConfig() }
        }.shouldNotThrow()
    }

    @Test
    fun `a config fetch failing outside the network is logged as an error and stores nothing itself`() = runTest {
        mockPreferencesConfigSetter()
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        mockkObject(LoggingExceptionHandler)
        every { MindboxPreferences.inAppConfig } returns "test"
        val error = Error()
        coEvery {
            inAppMessageInteractor.fetchMobileConfig()
        }.throws(error)
        inAppMessageManager.requestConfig()
        advanceUntilIdle()
        verify(exactly = 1) {
            MindboxLoggerImpl.e(InAppMessageManagerImpl::class, "Failed to get config", error)
        }
        verify(exactly = 0) {
            MindboxPreferences setProperty MindboxPreferences::inAppConfig.name value any<String>()
        }
    }

    @Test
    fun `in app messages success message shown`() = runTest {
        val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
        val inApp = InAppStub.getInApp()
        every { inAppMessageViewDisplayer.isInAppActive() } returns false
        every { inAppMessageInteractor.reserveOverlayShow(any()) } returns ShowReservationOutcome.GRANTED
        every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
        every { inAppMessageDelayedManager.process(inApp, any()) } coAnswers {
            this@runTest.launch {
                inAppToShowFlow.emit(inApp to Milliseconds(0L))
            }
        }

        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery {
            inAppMessageInteractor.processEventAndConfig()
        }.answers {
            flow {
                emit(inApp to Milliseconds(0L))
            }
        }

        inAppMessageManager.listenEventAndInApp()
        advanceUntilIdle()

        verify(exactly = 1) { inAppMessageDelayedManager.process(inApp, any()) }
        verify(exactly = 1) { inAppMessageViewDisplayer.tryShowInAppMessage(inApp.form.variants.first(), any(), any(), any()) }
    }

    @Test
    fun `in app messages success message not shown when inApp already active`() = runTest {
        val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
        val inApp = InAppStub.getInApp()
        every { inAppMessageInteractor.reserveOverlayShow(any()) } returns ShowReservationOutcome.GRANTED
        every { inAppMessageViewDisplayer.isInAppActive() } returns true
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery {
            inAppMessageInteractor.listenToTargetingEvents()
        } just runs
        coEvery {
            inAppMessageInteractor.processEventAndConfig()
        }.answers {
            flow {
                emit(inApp to Milliseconds(0L))
            }
        }
        every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
        every { inAppMessageDelayedManager.process(inApp, any()) } answers {
            this@runTest.launch {
                inAppToShowFlow.emit(inApp to Milliseconds(0L))
            }
        }

        inAppMessageManager.listenEventAndInApp()
        advanceUntilIdle()
        verify(exactly = 1) { inAppMessageDelayedManager.process(inApp, any()) }
        coVerify(exactly = 1) { inAppMessageInteractor.listenToTargetingEvents() }
        verify(exactly = 0) { inAppMessageViewDisplayer.tryShowInAppMessage(inApp.form.variants.first(), any(), any(), any()) }
    }

    private fun (() -> Any?).shouldNotThrow() = try {
        invoke()
    } catch (ex: Exception) {
        throw Error("expected not to throw!", ex)
    }

    @Test
    fun `a config fetch failing on the network is logged as an error and stores nothing itself`() = runTest {
        mockPreferencesConfigSetter()
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        mockkConstructor(NetworkResponse::class)
        val networkResponse = mockk<NetworkResponse>()
        NetworkResponse::class.java.getDeclaredField("statusCode").apply {
            isAccessible = true
            setInt(networkResponse, 403)
        }
        every {
            MindboxPreferences getProperty MindboxPreferences::inAppConfig.name
        }.answers {
            "test"
        }
        val error = VolleyError(networkResponse)
        coEvery {
            inAppMessageInteractor.fetchMobileConfig()
        }.throws(error)
        inAppMessageManager.requestConfig()
        advanceUntilIdle()
        verify(exactly = 1) { MindboxLoggerImpl.e(InAppMessageManagerImpl, "Failed to get config", error) }
        assertFalse(sessionStorageManager.state.configFetchingError)
        verify(exactly = 0) {
            MindboxPreferences setProperty MindboxPreferences::inAppConfig.name value any<String>()
        }
    }

    @Test
    fun `a config fetch answered with 404 is logged as a warning and stores nothing itself`() = runTest {
        mockPreferencesConfigSetter()
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        mockkConstructor(NetworkResponse::class)
        val networkResponse = mockk<NetworkResponse>()
        NetworkResponse::class.java.getDeclaredField("statusCode").apply {
            isAccessible = true
            setInt(networkResponse, 404)
        }
        val error = VolleyError(networkResponse)
        coEvery {
            inAppMessageInteractor.fetchMobileConfig()
        }.throws(error)
        inAppMessageManager.requestConfig()
        advanceUntilIdle()
        verify(exactly = 1) { MindboxLoggerImpl.w(InAppMessageManagerImpl, "Config not found", error) }
        assertFalse(sessionStorageManager.state.configFetchingError)
        verify(exactly = 0) {
            MindboxPreferences setProperty MindboxPreferences::inAppConfig.name value any<String>()
        }
    }

    @Test
    fun `sorting by priority save order of inapps from config`() {
        val inApp1 = InAppStub.getInApp().copy(id = "inApp1_priority_false", isPriority = false)
        val inApp2 = InAppStub.getInApp().copy(id = "inApp2_priority_true", isPriority = true)
        val inApp3 = InAppStub.getInApp().copy(id = "inApp3_priority_false", isPriority = false)
        val inApp4 = InAppStub.getInApp().copy(id = "inApp4_priority_true", isPriority = true)
        val inApp5 = InAppStub.getInApp().copy(id = "inApp5_priority_false", isPriority = false)
        val inApp6 = InAppStub.getInApp().copy(id = "inApp6_priority_true", isPriority = true)
        val inappsFromConfig = listOf(inApp1, inApp2, inApp3, inApp4, inApp5, inApp6)
        val expectedInappList = listOf(inApp2, inApp4, inApp6, inApp1, inApp3, inApp5)

        val resultInappList = inappsFromConfig.sortByPriority()

        assertEquals(expectedInappList, resultInappList)
    }

    @Test
    fun `tags feature on - tags passed to show and click`() = runTest {
        val tags = mapOf("templateType" to "Popup")
        val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
        val inApp = InAppStub.getInApp().copy(tags = tags)
        val inAppMessage = inApp.form.variants.first()
        var capturedCallbacks: InAppActionCallbacks? = null
        var capturedTags: Map<String, String>? = null
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns true
        every { inAppMessageViewDisplayer.isInAppActive() } returns false
        every { inAppMessageInteractor.reserveOverlayShow(any()) } returns ShowReservationOutcome.GRANTED
        every { inAppMessageInteractor.sendInAppClicked(any(), any()) } just runs
        every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
        every { inAppMessageDelayedManager.process(inApp, any()) } coAnswers {
            this@runTest.launch { inAppToShowFlow.emit(inApp to Milliseconds(0L)) }
        }
        every { inAppMessageViewDisplayer.tryShowInAppMessage(any(), any(), any(), any()) } answers {
            capturedCallbacks = arg(1)
            capturedTags = arg(3)
        }
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery { inAppMessageInteractor.processEventAndConfig() } answers {
            flow { emit(inApp to Milliseconds(0L)) }
        }

        inAppMessageManager.listenEventAndInApp()
        advanceUntilIdle()

        assertEquals(tags, capturedTags)
        capturedCallbacks!!.onInAppClick.onClick()
        verify(exactly = 1) { inAppMessageInteractor.sendInAppClicked(inAppMessage.inAppId, tags) }
    }

    @Test
    fun `tags feature off - tags are null for show and click`() = runTest {
        val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
        val inApp = InAppStub.getInApp().copy(tags = mapOf("templateType" to "Popup"))
        val inAppMessage = inApp.form.variants.first()
        var capturedCallbacks: InAppActionCallbacks? = null
        var capturedTags: Map<String, String>? = mapOf("sentinel" to "value")
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns false
        every { inAppMessageViewDisplayer.isInAppActive() } returns false
        every { inAppMessageInteractor.reserveOverlayShow(any()) } returns ShowReservationOutcome.GRANTED
        every { inAppMessageInteractor.sendInAppClicked(any(), any()) } just runs
        every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
        every { inAppMessageDelayedManager.process(inApp, any()) } coAnswers {
            this@runTest.launch { inAppToShowFlow.emit(inApp to Milliseconds(0L)) }
        }
        every { inAppMessageViewDisplayer.tryShowInAppMessage(any(), any(), any(), any()) } answers {
            capturedCallbacks = arg(1)
            capturedTags = arg(3)
        }
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery { inAppMessageInteractor.processEventAndConfig() } answers {
            flow { emit(inApp to Milliseconds(0L)) }
        }

        inAppMessageManager.listenEventAndInApp()
        advanceUntilIdle()

        assertEquals(null, capturedTags)
        capturedCallbacks!!.onInAppClick.onClick()
        verify(exactly = 1) { inAppMessageInteractor.sendInAppClicked(inAppMessage.inAppId, null) }
    }

    @Test
    fun `an in-app that loads dynamic params goes to the displayer like any other and only when the show limits allow it`() = runTest {
        val cases = listOf(
            ShowReservationOutcome.GRANTED to 1,
            ShowReservationOutcome.REFUSED to 0,
        )
        cases.forEach { (reservation, expectedShows) ->
            clearMocks(inAppMessageViewDisplayer, answers = false)
            val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
            val inApp = webViewInApp(InAppStub.getByOperationStrategy())
            every { inAppMessageViewDisplayer.isInAppActive() } returns false
            every { inAppMessageViewDisplayer.tryShowInAppMessage(any(), any(), any(), any()) } just runs
            every { inAppMessageInteractor.reserveOverlayShow(any()) } returns reservation
            every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
            every { inAppMessageDelayedManager.process(inApp, any()) } coAnswers {
                this@runTest.launch { inAppToShowFlow.emit(inApp to Milliseconds(0L)) }
            }
            coEvery { inAppMessageInteractor.processEventAndConfig() } answers {
                flow { emit(inApp to Milliseconds(0L)) }
            }

            createManager().listenEventAndInApp()
            advanceUntilIdle()

            verify(exactly = expectedShows) {
                inAppMessageViewDisplayer.tryShowInAppMessage(inApp.form.variants.first(), any(), any(), any())
            }
        }
    }

    private fun webViewInApp(strategy: DynamicParamsLoadingStrategy?): InApp {
        val webView = InAppStub.getWebView()
        val layer = (webView.layers.single() as Layer.WebViewLayer).copy(dynamicParamsLoadingStrategy = strategy)
        return InAppStub.getInApp().copy(
            form = InAppStub.getInApp().form.copy(variants = listOf(webView.copy(layers = listOf(layer))))
        )
    }

    private fun TestScope.createManager(): InAppMessageManagerImpl = InAppMessageManagerImpl(
        inAppMessageViewDisplayer,
        inAppMessageInteractor,
        StandardTestDispatcher(testScheduler),
        monitoringRepository,
        sessionStorageManager,
        userVisitManager,
        inAppMessageDelayedManager,
        timeProvider,
        featureToggleManager,
    )

    @Test
    fun `a new session begins even when the overlay on screen cannot be dismissed`() = runTest {
        every { inAppMessageViewDisplayer.dismissCurrentInApp() } throws IllegalStateException("the overlay could not be dismissed")
        every { inAppMessageInteractor.beginNewSession() } just runs
        every { userVisitManager.saveUserVisit() } just runs
        every { inAppMessageDelayedManager.clearSession() } just runs

        createManager().handleSessionExpiration()
        advanceUntilIdle()

        verify(exactly = 1) { inAppMessageInteractor.beginNewSession() }
        verify(exactly = 1) { inAppMessageDelayedManager.clearSession() }
    }

    @Test
    fun `the new session's config is requested even when a step after the session wipe fails`() = runTest {
        every { inAppMessageViewDisplayer.dismissCurrentInApp() } just runs
        every { inAppMessageInteractor.beginNewSession() } just runs
        every { userVisitManager.saveUserVisit() } throws IllegalStateException("the visit could not be saved")
        every { inAppMessageDelayedManager.clearSession() } just runs
        coEvery { inAppMessageInteractor.fetchMobileConfig() } just runs

        createManager().handleSessionExpiration()
        advanceUntilIdle()

        coVerify(exactly = 1) { inAppMessageInteractor.fetchMobileConfig() }
    }

    @Test
    fun `showInAppById presents the variant now with its tags and the caller params`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id", tags = mapOf("key" to "value"))
        val variant = inApp.form.variants.first()
        val extraParams = mapOf("title" to JsonPrimitive("Сториз 1"))
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, variant)
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), any(), any(), any(), any())
        } just runs

        createManager().showInAppById("tap-id", extraParams, requesterIsActive = { true }) {}
        advanceUntilIdle()

        verify(exactly = 1) {
            inAppMessageViewDisplayer.showInAppMessageNow(
                variant,
                any(),
                any(),
                mapOf("key" to "value"),
                extraParams
            )
        }
    }

    @Test
    fun `showInAppById wires the ordinary show and dismiss accounting`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        val variant = inApp.form.variants.first()
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, variant)
        every { timeProvider.currentTimestamp() } returns Timestamp(100L)
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        every { inAppMessageInteractor.saveInAppDismissTime(any(), any()) } just runs
        every { inAppMessageInteractor.sendInAppClicked(any(), any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), any(), any(), any())
        } just runs

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) {}
        advanceUntilIdle()

        callbacks.captured.onInAppShown.onShown()
        verify(exactly = 1) {
            inAppMessageInteractor.saveShownInApp(
                match { show -> show.inAppId == variant.inAppId && show.tags == null && show.warnings.isEmpty() },
                100L,
            )
        }
        callbacks.captured.onInAppDismiss.onDismiss()
        verify(exactly = 1) { inAppMessageInteractor.saveInAppDismissTime(inApp, Timestamp(100L)) }
        callbacks.captured.onInAppClick.onClick()
        verify(exactly = 1) { inAppMessageInteractor.sendInAppClicked(variant.inAppId, null) }
    }

    @Test
    fun `showInAppById presents the variant the interactor filled with the data of its operation`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id", tags = mapOf("key" to "value"))
        val found = InAppToShow(inApp, inApp.form.variants.first())
        val loadedVariant = InAppStub.getWebView().copy(inAppId = "tap-id")
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns found
        coEvery { inAppMessageInteractor.withDynamicParams(found, mapOf("key" to "value")) } returns InAppToShow(inApp, loadedVariant)
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), any(), any(), any(), any())
        } just runs

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) {}
        advanceUntilIdle()

        verify(exactly = 1) {
            inAppMessageViewDisplayer.showInAppMessageNow(loadedVariant, any(), any(), any(), any())
        }
    }

    @Test
    fun `showInAppById for an in-app that got no data shows nothing and answers show_failed`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, inApp.form.variants.first())
        coEvery { inAppMessageInteractor.withDynamicParams(any(), any()) } returns null
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) { outcomes.add(it) }
        advanceUntilIdle()

        verify(exactly = 0) {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), any(), any(), any(), any())
        }
        assertEquals(listOf(ShowInAppOutcome.NotShown(BridgeErrorCode.SHOW_FAILED)), outcomes)
    }

    @Test
    fun `showInAppById for an id nothing resolves shows nothing and answers unknown_inapp`() = runTest {
        coEvery { inAppMessageInteractor.getInAppToShowById("missing") } returns null
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("missing", emptyMap(), requesterIsActive = { true }) { outcomes.add(it) }
        advanceUntilIdle()

        verify(exactly = 0) {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), any(), any(), any(), any())
        }
        assertEquals(listOf(ShowInAppOutcome.NotShown(BridgeErrorCode.UNKNOWN_INAPP)), outcomes)
    }

    @Test
    fun `showInAppById answers shown once the window is on screen, and a later dismiss is not a second answer`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        val variant = inApp.form.variants.first()
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, variant)
        every { timeProvider.currentTimestamp() } returns Timestamp(100L)
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        every { inAppMessageInteractor.saveInAppDismissTime(any(), any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), any(), any(), any())
        } just runs
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) { outcomes.add(it) }
        advanceUntilIdle()
        assertTrue(outcomes.isEmpty())

        callbacks.captured.onInAppShown.onShown()
        assertEquals(listOf(ShowInAppOutcome.Shown), outcomes)

        callbacks.captured.onInAppDismiss.onDismiss()
        assertEquals(listOf(ShowInAppOutcome.Shown), outcomes)
    }

    @Test
    fun `showInAppById sends the warnings of the data the in-app is shown with`() = runTest {
        val variant = variantWithWarnings()
        val inApp = InAppStub.getInApp().copy(id = "tap-id", form = Form(variants = listOf(variant)))
        val requested = InAppToShow(inApp, InAppStub.getWebView())
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns requested
        coEvery { inAppMessageInteractor.withDynamicParams(requested, any()) } returns InAppToShow(inApp, variant)
        every { timeProvider.currentTimestamp() } returns Timestamp(100L)
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), any(), any(), any())
        } just runs

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) {}
        advanceUntilIdle()
        callbacks.captured.onInAppShown.onShown()

        verify(exactly = 1) { inAppMessageInteractor.saveShownInApp(match { show -> show.inAppId == variant.inAppId && show.warnings == ticketTimeout }, 100L) }
    }

    @Test
    fun `showInAppById leaves the waits for the app to return out of the time to display`() = runTest {
        var clock = 1_000L
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        val requested = InAppToShow(inApp, inApp.form.variants.first())
        every { timeProvider.monotonicMillis() } answers { Milliseconds(clock) }
        every { timeProvider.monotonicElapsedSince(any()) } answers { Milliseconds(clock - 1_000L) }
        every { timeProvider.currentTimestamp() } returns Timestamp(0L)
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns requested
        coEvery { inAppMessageInteractor.withDynamicParams(any(), any()) } coAnswers {
            clock += 300L
            checkNotNull(currentCoroutineContext()[AppReturnWaits]).track { clock += 15_000L }
            clock += 400L
            requested
        }
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), any(), any(), any())
        } just runs

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) {}
        advanceUntilIdle()
        callbacks.captured.onInAppShown.onShown()

        verify(exactly = 1) { inAppMessageInteractor.saveShownInApp(match { show -> show.timeToDisplay == Milliseconds(700L) }, any()) }
    }

    @Test
    fun `the time to display takes the render time from its stopwatch and ignores a change of the system clock`() = runTest {
        var clock = 1_000L
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        every { timeProvider.monotonicMillis() } answers { Milliseconds(clock) }
        every { timeProvider.monotonicElapsedSince(any()) } returns Milliseconds(200L)
        every { timeProvider.currentTimestamp() } returns Timestamp(0L)
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, inApp.form.variants.first())
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        val renderTime = slot<PausableStopwatch>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), capture(renderTime), any(), any())
        } just runs
        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) {}
        advanceUntilIdle()

        renderTime.captured.resume()
        clock += 3_000L
        renderTime.captured.pause()
        clock += 15_000L
        renderTime.captured.resume()
        clock += 500L
        every { timeProvider.currentTimestamp() } returns Timestamp(3_600_000L)
        callbacks.captured.onInAppShown.onShown()

        verify(exactly = 1) {
            inAppMessageInteractor.saveShownInApp(match { show -> show.timeToDisplay == Milliseconds(3_700L) }, 3_600_000L)
        }
    }

    @Test
    fun `an in-app shown by its event sends the warnings of the data it is shown with`() = runTest {
        val variant = variantWithWarnings()
        val inApp = InAppStub.getInApp().copy(form = Form(variants = listOf(variant)))
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs

        managerWithCapturedCallbacks(inApp)().onInAppShown.onShown()

        verify(exactly = 1) { inAppMessageInteractor.saveShownInApp(match { show -> show.inAppId == variant.inAppId && show.warnings == ticketTimeout }, any()) }
    }

    private val ticketTimeout = listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_TIMEOUT))

    private fun variantWithWarnings(): InAppType.WebView = InAppStub.getWebView().let { webView ->
        webView.copy(layers = webView.layers.map { layer -> (layer as Layer.WebViewLayer).copy(showWarnings = ticketTimeout) })
    }

    @Test
    fun `showInAppById answers show_failed when the lookup itself blows up`() = runTest {
        coEvery { inAppMessageInteractor.getInAppToShowById("boom") } throws IllegalStateException("boom")
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("boom", emptyMap(), requesterIsActive = { true }) { outcomes.add(it) }
        advanceUntilIdle()

        assertEquals(listOf(ShowInAppOutcome.NotShown(BridgeErrorCode.SHOW_FAILED)), outcomes)
        verify(exactly = 0) { inAppMessageViewDisplayer.showInAppMessageNow(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `showInAppById answers show_failed once when the show never happens`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        val variant = inApp.form.variants.first()
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, variant)
        every { timeProvider.currentTimestamp() } returns Timestamp(100L)
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), any(), any(), any())
        } just runs
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) { outcomes.add(it) }
        advanceUntilIdle()

        callbacks.captured.onInAppNotShown.onNotShown()
        callbacks.captured.onInAppNotShown.onNotShown()
        callbacks.captured.onInAppShown.onShown()

        assertEquals(listOf(ShowInAppOutcome.NotShown(BridgeErrorCode.SHOW_FAILED)), outcomes)
    }

    @Test
    fun `showInAppById from a requester gone by the main step shows nothing and answers not_visible`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        val variant = inApp.form.variants.first()
        var isRequesterActive = true
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } coAnswers {
            isRequesterActive = false
            InAppToShow(inApp, variant)
        }
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { isRequesterActive }) { outcomes.add(it) }
        advanceUntilIdle()

        assertEquals(listOf(ShowInAppOutcome.NotShown(BridgeErrorCode.NOT_VISIBLE)), outcomes)
        verify(exactly = 0) { inAppMessageViewDisplayer.showInAppMessageNow(any(), any(), any(), any(), any()) }
    }

    private fun TestScope.managerWithCapturedCallbacks(
        inApp: InApp,
        hold: ShowReservationOutcome = ShowReservationOutcome.GRANTED,
    ): () -> InAppActionCallbacks {
        val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
        var captured: InAppActionCallbacks? = null
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns false
        every { inAppMessageViewDisplayer.isInAppActive() } returns false
        every { inAppMessageInteractor.reserveOverlayShow(any()) } returns hold
        every { inAppMessageInteractor.releaseOverlayShow(any()) } just runs
        every { inAppMessageInteractor.saveInAppDismissTime(any(), any()) } just runs
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        every { timeProvider.currentTimestamp() } returns Timestamp(1_000L)
        every { timeProvider.currentTimeMillis() } returns 1_000L
        every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
        every { inAppMessageDelayedManager.process(inApp, any()) } coAnswers {
            this@managerWithCapturedCallbacks.launch { inAppToShowFlow.emit(inApp to Milliseconds(0L)) }
        }
        every { inAppMessageViewDisplayer.tryShowInAppMessage(any(), any(), any(), any()) } answers {
            captured = arg(1)
        }
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery { inAppMessageInteractor.processEventAndConfig() } answers { flow { emit(inApp to Milliseconds(0L)) } }
        inAppMessageManager.listenEventAndInApp()
        advanceUntilIdle()
        return { captured!! }
    }

    @Test
    fun `a candidate refused by the budgets is not handed to the displayer`() = runTest {
        val inAppToShowFlow = MutableSharedFlow<Pair<InApp, Milliseconds>>()
        val inApp = InAppStub.getInApp()
        every { inAppMessageViewDisplayer.isInAppActive() } returns false
        every { inAppMessageInteractor.reserveOverlayShow(any()) } returns ShowReservationOutcome.REFUSED
        every { inAppMessageDelayedManager.inAppToShowFlow } returns inAppToShowFlow
        every { inAppMessageDelayedManager.process(inApp, any()) } coAnswers {
            this@runTest.launch { inAppToShowFlow.emit(inApp to Milliseconds(0L)) }
        }
        inAppMessageManager = InAppMessageManagerImpl(
            inAppMessageViewDisplayer,
            inAppMessageInteractor,
            testDispatcher,
            monitoringRepository,
            sessionStorageManager,
            userVisitManager,
            inAppMessageDelayedManager,
            timeProvider,
            featureToggleManager,
        )
        coEvery { inAppMessageInteractor.processEventAndConfig() } answers { flow { emit(inApp to Milliseconds(0L)) } }

        inAppMessageManager.listenEventAndInApp()
        advanceUntilIdle()

        verify(exactly = 1) { inAppMessageInteractor.reserveOverlayShow(inApp) }
        verify(exactly = 0) { inAppMessageViewDisplayer.tryShowInAppMessage(any(), any(), any(), any()) }
    }

    @Test
    fun `a candidate the displayer will never present gives its hold back`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)

        callbacks().onInAppNotShown.onNotShown()

        verify(exactly = 1) { inAppMessageInteractor.releaseOverlayShow(inApp.id) }
    }

    @Test
    fun `a dismiss before any show gives the hold back, a dismiss after the show does not`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)

        callbacks().onInAppDismiss.onDismiss()
        verify(exactly = 1) { inAppMessageInteractor.releaseOverlayShow(inApp.id) }

        val shown = managerWithCapturedCallbacks(inApp)
        shown().onInAppShown.onShown()
        shown().onInAppDismiss.onDismiss()
        verify(exactly = 1) { inAppMessageInteractor.releaseOverlayShow(inApp.id) }
    }

    @Test
    fun `a dismiss before any show does not move the cooldown, a dismiss after the show does`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)

        callbacks().onInAppDismiss.onDismiss()
        verify(exactly = 0) { inAppMessageInteractor.saveInAppDismissTime(any(), any()) }

        val shown = managerWithCapturedCallbacks(inApp)
        shown().onInAppShown.onShown()
        shown().onInAppDismiss.onDismiss()
        verify(exactly = 1) { inAppMessageInteractor.saveInAppDismissTime(inApp, Timestamp(1_000L)) }
    }

    @Test
    fun `a dismiss hands over the moment of the show, not the moment of the dismiss`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)

        every { timeProvider.currentTimestamp() } returns Timestamp(4_000L)
        callbacks().onInAppShown.onShown()
        every { timeProvider.currentTimestamp() } returns Timestamp(9_000L)
        callbacks().onInAppDismiss.onDismiss()

        verify(exactly = 1) { inAppMessageInteractor.saveInAppDismissTime(inApp, Timestamp(4_000L)) }
    }

    @Test
    fun `a candidate that found the hold already standing is shown but never gives it back`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)
        val secondCandidate = managerWithCapturedCallbacks(inApp, hold = ShowReservationOutcome.ALREADY_HELD)

        secondCandidate().onInAppNotShown.onNotShown()
        secondCandidate().onInAppDismiss.onDismiss()

        verify(exactly = 0) { inAppMessageInteractor.releaseOverlayShow(any()) }
        verify(atLeast = 1) { inAppMessageViewDisplayer.tryShowInAppMessage(any(), any(), any(), any()) }
        callbacks().onInAppNotShown.onNotShown()
        verify(exactly = 1) { inAppMessageInteractor.releaseOverlayShow(inApp.id) }
    }

    @Test
    fun `a show reported after the candidate was told it will not be shown writes nothing`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)

        callbacks().onInAppNotShown.onNotShown()
        callbacks().onInAppShown.onShown()

        verify(exactly = 0) { inAppMessageInteractor.saveShownInApp(any(), any()) }
        verify(exactly = 1) { inAppMessageInteractor.releaseOverlayShow(inApp.id) }
    }

    @Test
    fun `a second show report of the same candidate, from a paused and a restored holder, is not counted again`() = runTest {
        val inApp = InAppStub.getInApp()
        val callbacks = managerWithCapturedCallbacks(inApp)

        callbacks().onInAppShown.onShown()
        callbacks().onInAppShown.onShown()

        verify(exactly = 1) { inAppMessageInteractor.saveShownInApp(any(), any()) }
    }

    @Test
    fun `a not-shown report after the show neither gives the hold back nor answers the requester`() = runTest {
        val inApp = InAppStub.getInApp().copy(id = "tap-id")
        val variant = inApp.form.variants.first()
        coEvery { inAppMessageInteractor.getInAppToShowById("tap-id") } returns InAppToShow(inApp, variant)
        every { timeProvider.currentTimestamp() } returns Timestamp(100L)
        every { inAppMessageInteractor.saveShownInApp(any(), any()) } just runs
        every { inAppMessageInteractor.releaseOverlayShow(any()) } just runs
        val callbacks = slot<InAppActionCallbacks>()
        every {
            inAppMessageViewDisplayer.showInAppMessageNow(any(), capture(callbacks), any(), any(), any())
        } just runs
        val outcomes = mutableListOf<ShowInAppOutcome>()

        createManager().showInAppById("tap-id", emptyMap(), requesterIsActive = { true }) { outcomes.add(it) }
        advanceUntilIdle()
        callbacks.captured.onInAppShown.onShown()
        callbacks.captured.onInAppNotShown.onNotShown()

        assertEquals(listOf<ShowInAppOutcome>(ShowInAppOutcome.Shown), outcomes)
        verify(exactly = 0) { inAppMessageInteractor.releaseOverlayShow(any()) }
    }
}
