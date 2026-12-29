package cloud.mindbox.mobile_sdk.embedded

import cloud.mindbox.mobile_sdk.inapp.domain.models.showWarnings
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarningReason
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning
import com.google.gson.JsonElement
import android.app.Activity
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.interactors.PlaceShowReservation
import cloud.mindbox.mobile_sdk.inapp.data.managers.InAppFailureTrackerImpl
import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionStorageManager
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.FeatureToggleManager
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.InAppRepository
import cloud.mindbox.mobile_sdk.utils.TimeProvider
import io.mockk.every
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.InAppFailureTracker
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.WaitBudgetPhase
import cloud.mindbox.mobile_sdk.managers.LifecycleManager
import cloud.mindbox.mobile_sdk.models.PlaceKey
import cloud.mindbox.mobile_sdk.models.operation.request.FailureReason
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import android.os.Looper
import android.os.SystemClock
import android.view.View
import cloud.mindbox.mobile_sdk.embedded.webview.DataPushOutcome
import cloud.mindbox.mobile_sdk.embedded.webview.EmbeddedUpdatableContentProvider
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppType
import cloud.mindbox.mobile_sdk.inapp.domain.models.Layer
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.SessionEpoch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.Closeable
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class EmbeddedBlockContentControllerTest {

    private class FakeBlocksRegistry : EmbeddedBlocksRegistry {
        val droppedPlaces = mutableListOf<String>()

        override fun onBlockContentDropped(placeSystemName: PlaceKey) {
            droppedPlaces.add(placeSystemName.value)
        }

        val appearedPlaces = mutableListOf<String>()
        var lastHandle: EmbeddedBlockHandle? = null

        override fun register(placeSystemName: PlaceKey, handle: EmbeddedBlockHandle): Closeable {
            lastHandle = handle
            return Closeable { lastHandle = null }
        }

        override fun onBlockAppeared(placeSystemName: PlaceKey) {
            appearedPlaces.add(placeSystemName.value)
        }

        override fun startListening() = Unit

        var endedSessions = setOf<SessionEpoch>()

        override fun isLiveSession(sessionEpoch: SessionEpoch): Boolean = sessionEpoch !in endedSessions

        var isReturnCheckPending = false
        var areChannelsDead = false

        override fun deferUntilReturnChecked(): Boolean {
            if (areChannelsDead && !isReturnCheckPending) lastHandle?.onReturnChecked()
            return isReturnCheckPending
        }

        override fun onAppResumedOn(activity: Activity) = Unit

        val reservedShows = mutableListOf<Pair<String, SessionEpoch>>()
        var reservation = PlaceShowReservation.RESERVED

        override fun reserveShow(placeSystemName: PlaceKey, content: InAppType.Embedded, answer: EmbeddedPlaceAnswer): PlaceShowReservation {
            reservedShows.add(content.inAppId to answer.sessionEpoch)
            return reservation
        }

        val givenBackShows = mutableListOf<Pair<String, SessionEpoch>>()

        override fun giveBackParkedShow(placeSystemName: PlaceKey, sessionEpoch: SessionEpoch) {
            givenBackShows.add(placeSystemName.value to sessionEpoch)
        }

        override fun onReturnCheckOver() = Unit

        fun pushContent(
            placeSystemName: String,
            content: InAppType.Embedded,
            selectionTime: Milliseconds = Milliseconds(0L),
        ) {
            lastHandle?.onContentResolved(content, selectionTime)
        }
    }

    private class FakeProvider(
        override val contentView: View? = View(RuntimeEnvironment.getApplication()),
        private val onStart: FakeProvider.() -> Unit = { onStateChange?.invoke(EmbeddedBlockState.Ready) },
    ) : EmbeddedContentProvider {
        override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
        var startCount = 0
        var releaseCount = 0

        override fun start() {
            startCount++
            onStart()
        }

        override fun pause() = Unit

        override fun release() {
            releaseCount++
        }
    }

    private open class ReadyUpdatableProvider : EmbeddedUpdatableContentProvider {
        override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
        override val contentView: View? = View(RuntimeEnvironment.getApplication())

        override fun start() {
            onStateChange?.invoke(EmbeddedBlockState.Ready)
        }

        override fun pause() = Unit

        override fun release() = Unit

        override fun refreshForSession(
            params: Map<String, String>,
            sessionEpoch: SessionEpoch,
            selectionTime: Milliseconds,
            dynamicParams: Map<String, JsonElement>?,
            onResult: (DataPushOutcome) -> Unit,
        ) = updateParams(params, dynamicParams, onResult)

        override fun scheduleSessionRefresh(sessionEpoch: SessionEpoch, selectionTime: Milliseconds) = Unit

        override fun confirmForSession(sessionEpoch: SessionEpoch) = Unit

        override fun timeToDisplaySoFar(sessionEpoch: SessionEpoch): Milliseconds? = null

        override fun withholdShow(isWithheld: Boolean) = Unit

        override val rendersNothing: Boolean = false

        override var onRendersNothing: (() -> Unit)? = null

        override val hasRenderedLastData: Boolean = true

        override fun setCovered(isCovered: Boolean) = Unit

        override fun refreshMetricsSnapshot(content: InAppType.Embedded) = Unit

        override fun updateParams(params: Map<String, String>, dynamicParams: Map<String, JsonElement>?, onResult: (DataPushOutcome) -> Unit) = onResult(DataPushOutcome.CONFIRMED)
    }

    private val blocksRegistry = FakeBlocksRegistry()
    private val createdProviders = mutableListOf<FakeProvider>()
    private val states = mutableListOf<EmbeddedBlockState>()
    private val networkError = EmbeddedBlockState.Failed(MindboxEmbeddedBlockFailReason.NETWORK_ERROR)
    private val internalError = EmbeddedBlockState.Failed(MindboxEmbeddedBlockFailReason.INTERNAL_ERROR)

    private var isAppInForeground = true

    private fun controller(
        configTimeout: Milliseconds = Milliseconds(30_000L),
        tracker: InAppFailureTracker? = null,
        monotonicNow: () -> Milliseconds = { Milliseconds(SystemClock.elapsedRealtime()) },
        hostActivity: () -> Activity? = { null },
        providerFactory: (InAppType.Embedded, Milliseconds) -> EmbeddedContentProvider? = { _, _ ->
            FakeProvider().also { createdProviders.add(it) }
        },
    ): EmbeddedBlockContentController =
        EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = configTimeout,
            providerFactory = providerFactory,
            blocksRegistry = { blocksRegistry },
            monotonicNow = monotonicNow,
            failureTracker = { tracker },
            isTagsFeatureEnabled = { true },
            isAppInForeground = { isAppInForeground },
            hostActivity = hostActivity,
        ).apply {
            onStateChange = { state -> states.add(state) }
        }

    private fun idleFor(duration: Duration) {
        shadowOf(Looper.getMainLooper()).idleFor(duration)
    }

    private val content = InAppStub.getEmbedded()

    private class SessionAwareProvider(private val rendersOnStart: Boolean = true) : ReadyUpdatableProvider() {
        val confirmedSessions = mutableListOf<SessionEpoch>()
        val withheldShows = mutableListOf<Boolean>()
        val sessionRefreshes = mutableListOf<SessionEpoch>()
        val sessionRefreshSelectionTimes = mutableListOf<Milliseconds>()
        val sessionRefreshParams = mutableListOf<Map<String, String>>()
        val scheduledSessionRefreshes = mutableListOf<Pair<SessionEpoch, Milliseconds>>()
        val paramUpdates = mutableListOf<Map<String, String>>()
        var pushResult: ((DataPushOutcome) -> Unit)? = null
        var releaseCount = 0
        val timeToDisplayBySession = mutableMapOf<SessionEpoch, Milliseconds>()
        override var rendersNothing = false
            set(value) {
                field = value
                if (value) onRendersNothing?.invoke()
            }

        override fun start() {
            if (rendersOnStart) onStateChange?.invoke(EmbeddedBlockState.Ready)
        }

        override fun release() {
            releaseCount++
        }

        override var isDataPushAbandoned = false

        override var hasRenderedLastData = true

        val coverChanges = mutableListOf<Boolean>()

        override fun setCovered(isCovered: Boolean) {
            coverChanges.add(isCovered)
        }

        override fun updateParams(params: Map<String, String>, dynamicParams: Map<String, JsonElement>?, onResult: (DataPushOutcome) -> Unit) {
            paramUpdates.add(params)
            isDataPushAbandoned = false
            hasRenderedLastData = false
            pushResult = onResult
        }

        var crashesOnSessionRefresh = false

        override fun refreshForSession(
            params: Map<String, String>,
            sessionEpoch: SessionEpoch,
            selectionTime: Milliseconds,
            dynamicParams: Map<String, JsonElement>?,
            onResult: (DataPushOutcome) -> Unit,
        ) {
            sessionRefreshes.add(sessionEpoch)
            sessionRefreshSelectionTimes.add(selectionTime)
            sessionRefreshParams.add(params)
            check(!crashesOnSessionRefresh) { "the page crashed on the session refresh" }
            isDataPushAbandoned = false
            hasRenderedLastData = false
            pushResult = onResult
        }

        fun renderWhilePaused() {
            hasRenderedLastData = true
        }

        override fun scheduleSessionRefresh(sessionEpoch: SessionEpoch, selectionTime: Milliseconds) {
            scheduledSessionRefreshes.add(sessionEpoch to selectionTime)
        }

        override fun confirmForSession(sessionEpoch: SessionEpoch) {
            confirmedSessions.add(sessionEpoch)
        }

        override fun timeToDisplaySoFar(sessionEpoch: SessionEpoch): Milliseconds? = timeToDisplayBySession[sessionEpoch]

        override fun withholdShow(isWithheld: Boolean) {
            withheldShows.add(isWithheld)
        }

        fun render() {
            hasRenderedLastData = true
            onStateChange?.invoke(EmbeddedBlockState.Ready)
        }
    }

    private fun sessionAwareController(
        providers: MutableList<SessionAwareProvider>,
        rendersOnStart: Boolean = true,
        monotonicNow: () -> Milliseconds = { Milliseconds(SystemClock.elapsedRealtime()) },
        selectionTimes: MutableList<Milliseconds> = mutableListOf(),
        hostActivity: () -> Activity? = { null },
        readyTimeout: Milliseconds = Milliseconds(7_000L),
        tracker: InAppFailureTracker? = null,
        hasConfig: () -> Boolean = { false },
    ) = EmbeddedBlockContentController(
        placeSystemName = "main-screen-top",
        configTimeout = Milliseconds(30_000L),
        readyTimeout = readyTimeout,
        providerFactory = { _, selectionTime ->
            selectionTimes.add(selectionTime)
            SessionAwareProvider(rendersOnStart).also { providers.add(it) }
        },
        blocksRegistry = { blocksRegistry },
        monotonicNow = monotonicNow,
        failureTracker = { tracker },
        hasConfig = hasConfig,
        isAppInForeground = { isAppInForeground },
        hostActivity = hostActivity,
    ).apply { onStateChange = { state -> states.add(state) } }

    @Test
    fun `start registers and pulls content for the place`() {
        val controller = controller()

        controller.start()

        assertEquals(listOf("main-screen-top"), blocksRegistry.appearedPlaces)
        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Loading), states)
    }

    @Test
    fun `no config within timeout fails with a network error`() {
        val controller = controller(configTimeout = Milliseconds(30_000L))
        controller.start()

        idleFor(Duration.ofMillis(30_001L))

        assertEquals(networkError, states.last())
    }

    @Test
    fun `pending winner disarms the waiting budget and keeps the skeleton`() {
        val controller = controller(configTimeout = Milliseconds(30_000L))
        controller.start()

        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        idleFor(Duration.ofMillis(30_001L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
    }

    @Test
    fun `a block back on screen before the campaign's delay ends builds its page with the selection time`() {
        var clock = Milliseconds(0L)
        val selectionTimes = mutableListOf<Milliseconds>()
        val controller = controller(
            monotonicNow = { clock },
            providerFactory = { _, selectionTime ->
                selectionTimes.add(selectionTime)
                FakeProvider()
            },
        )
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(null)
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        controller.pause()
        clock = Milliseconds(45_000L)
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content, selectionTime = Milliseconds(40L))

        assertEquals(listOf(Milliseconds(40L)), selectionTimes)
    }

    @Test
    fun `a page built for a collapsed block carries the selection time of the answer that revived it`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val controller = controller(
            providerFactory = { _, selectionTime ->
                selectionTimes.add(selectionTime)
                FakeProvider()
            },
        )
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(null)
        assertEquals(EmbeddedBlockState.Empty, states.last())

        blocksRegistry.pushContent("main-screen-top", content, selectionTime = Milliseconds(40L))

        assertEquals(listOf(Milliseconds(40L)), selectionTimes)
    }

    @Test
    fun `content deferred while the block is away is built with the selection time it came with`() {
        var clock = Milliseconds(0L)
        val selectionTimes = mutableListOf<Milliseconds>()
        val controller = controller(
            monotonicNow = { clock },
            providerFactory = { _, selectionTime ->
                selectionTimes.add(selectionTime)
                FakeProvider()
            },
        )
        controller.start()
        controller.pause()

        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        clock = Milliseconds(20_000L)
        blocksRegistry.pushContent("main-screen-top", content, selectionTime = Milliseconds(250L))
        clock = Milliseconds(45_000L)
        controller.start()

        assertEquals(listOf(Milliseconds(250L)), selectionTimes)
    }

    @Test
    fun `a padded mixed-case place name is normalized for the registry and the failure report`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = EmbeddedBlockContentController(
            placeSystemName = "  Main-Screen-Top  ",
            configTimeout = Milliseconds(50L),
            providerFactory = { _, _ -> FakeProvider() },
            blocksRegistry = { blocksRegistry },
            failureTracker = { tracker },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()

        idleFor(Duration.ofMillis(51L))

        assertEquals(listOf("main-screen-top"), blocksRegistry.appearedPlaces)
        verify(exactly = 1) {
            tracker.sendPlaceWaitBudgetExceeded(
                PlaceKey.of("main-screen-top"),
                Milliseconds(50L),
                cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.WaitBudgetPhase.CONFIG_MISSING,
            )
        }
    }

    @Test
    fun `config timeout ships a ShowFailure with no in-app to name`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(50L),
            providerFactory = { _, _ -> FakeProvider() },
            blocksRegistry = { blocksRegistry },
            failureTracker = { tracker },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()

        idleFor(Duration.ofMillis(51L))

        verify(exactly = 1) {
            tracker.sendPlaceWaitBudgetExceeded(
                PlaceKey.of("main-screen-top"),
                Milliseconds(50L),
                cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.WaitBudgetPhase.CONFIG_MISSING,
            )
        }
        assertEquals(networkError, states.last())
    }

    @Test
    fun `a config present but a silent resolve ships the resolve_pending phase`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(50L),
            providerFactory = { _, _ -> FakeProvider() },
            blocksRegistry = { blocksRegistry },
            failureTracker = { tracker },
            hasConfig = { true },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()

        idleFor(Duration.ofMillis(51L))

        verify(exactly = 1) {
            tracker.sendPlaceWaitBudgetExceeded(
                PlaceKey.of("main-screen-top"),
                Milliseconds(50L),
                cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.WaitBudgetPhase.RESOLVE_PENDING,
            )
        }
    }

    @Test
    fun `a page silent past its budget ships presentation_failed with the snapshot tags`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val silentProvider = object : EmbeddedContentProvider {
            override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
            override val contentView: View? = View(RuntimeEnvironment.getApplication())

            override fun start() = Unit

            override fun pause() = Unit

            override fun release() = Unit
        }
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            readyTimeout = Milliseconds(100L),
            providerFactory = { _, _ -> silentProvider },
            blocksRegistry = { blocksRegistry },
            failureTracker = { tracker },
            isTagsFeatureEnabled = { true },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content.copy(tags = mapOf("a" to "b")))
        idleFor(Duration.ofMillis(101L))

        verify(exactly = 1) {
            tracker.sendBlockFailure(
                inAppId = "embedded-id",
                failureReason = cloud.mindbox.mobile_sdk.models.operation.request.FailureReason.PRESENTATION_FAILED,
                errorDetails = any(),
                tags = mapOf("a" to "b"),
            )
        }
        assertEquals(internalError, states.last())
    }

    @Test
    fun `an armed pending delivery keeps the budget quiet across leave and return`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(50L),
            providerFactory = { _, _ -> FakeProvider() },
            blocksRegistry = { blocksRegistry },
            failureTracker = { tracker },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))

        controller.pause()
        controller.start()
        idleFor(Duration.ofMillis(51L))

        verify(exactly = 0) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
        assertEquals(EmbeddedBlockState.Loading, states.last())
    }

    @Test
    fun `content arriving after the timeout is dropped and the block stays collapsed`() {
        val controller = controller(configTimeout = Milliseconds(30_000L))
        controller.start()
        idleFor(Duration.ofMillis(30_001L))
        assertEquals(networkError, states.last())

        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(networkError, states.last())
        assertTrue(createdProviders.isEmpty())
    }

    @Test
    fun `a block that gave up waiting is inactive for the registry until it comes back`() {
        val controller = controller(configTimeout = Milliseconds(30_000L))
        controller.start()
        assertEquals(true, blocksRegistry.lastHandle?.isActive)

        idleFor(Duration.ofMillis(30_001L))
        assertEquals(false, blocksRegistry.lastHandle?.isActive)

        controller.pause()
        controller.start()

        assertEquals(true, blocksRegistry.lastHandle?.isActive)
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `returning after the timeout asks afresh with the whole budget`() {
        val controller = controller(configTimeout = Milliseconds(50L))
        controller.start()
        idleFor(Duration.ofMillis(51L))
        assertEquals(networkError, states.last())
        controller.pause()

        controller.start()
        idleFor(Duration.ofMillis(40L))
        assertEquals(EmbeddedBlockState.Loading, states.last())

        blocksRegistry.pushContent("main-screen-top", content)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `a page silent past its budget gives the block up until it comes back`() {
        var builtPages = 0
        val silentProvider = object : EmbeddedContentProvider {
            override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
            override val contentView: View? = View(RuntimeEnvironment.getApplication())

            override fun start() = Unit

            override fun pause() = Unit

            override fun release() = Unit
        }
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            readyTimeout = Milliseconds(100L),
            providerFactory = { _, _ -> silentProvider.also { builtPages++ } },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        idleFor(Duration.ofMillis(101L))
        assertEquals(internalError, states.last())

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(1, builtPages)
        assertEquals(false, blocksRegistry.lastHandle?.isActive)
        assertEquals(internalError, states.last())
    }

    @Test
    fun `resolved content becomes Ready`() {
        val controller = controller()
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(1, createdProviders.size)
    }

    @Test
    fun `null content collapses to Empty`() {
        val controller = controller()
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(null)

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertTrue(createdProviders.isEmpty())
    }

    @Test
    fun `same winner with same params neither recreates nor releases the content`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val provider = createdProviders.single()

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(1, createdProviders.size)
        assertEquals(0, provider.releaseCount)
    }

    @Test
    fun `different winner replaces the content`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val first = createdProviders.single()

        blocksRegistry.pushContent("main-screen-top", content.copy(inAppId = "another-winner"))

        assertEquals(2, createdProviders.size)
        assertEquals(1, first.releaseCount)
    }

    @Test
    fun `content delivered while paused is applied on the next start, nothing is drawn in the background`() {
        val controller = controller()
        controller.start()
        controller.pause()

        blocksRegistry.lastHandle?.onContentResolved(content)
        assertTrue(createdProviders.isEmpty())

        controller.start()

        assertEquals(1, createdProviders.size)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `content parked while paused keeps the place's hold until the block applies it`() {
        val controller = controller()
        controller.start()
        val handle = blocksRegistry.lastHandle!!
        handle.onContentResolved(null)
        controller.pause()
        assertFalse(handle.isHoldingContent)

        handle.onContentResolved(content)

        assertTrue(handle.isHoldingContent)
        controller.start()
        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertTrue(handle.isHoldingContent)
    }

    @Test
    fun `failed state re-resolves on returning to the screen, the failed provider is dropped, not resumed`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val provider = createdProviders.single()
        provider.onStateChange?.invoke(networkError)
        controller.pause()

        controller.start()

        assertEquals(1, provider.releaseCount)
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a page silent past its budget is dropped rather than kept alive behind the collapsed block`() {
        var releases = 0
        val silentProvider = object : EmbeddedContentProvider {
            override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
            override val contentView: View? = View(RuntimeEnvironment.getApplication())

            override fun start() = Unit

            override fun pause() = Unit

            override fun release() {
                releases++
            }
        }
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            readyTimeout = Milliseconds(100L),
            providerFactory = { _, _ -> silentProvider },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        idleFor(Duration.ofMillis(101L))

        assertEquals(internalError, states.last())
        assertEquals(1, releases)
    }

    @Test
    fun `config clock counts only the time the block is on screen`() {
        val controller = controller(configTimeout = Milliseconds(30_000L))
        controller.start()
        idleFor(Duration.ofSeconds(20))
        controller.pause()
        idleFor(Duration.ofSeconds(20))
        controller.start()

        idleFor(Duration.ofSeconds(9))
        assertTrue(states.none { state -> state is EmbeddedBlockState.Empty })

        idleFor(Duration.ofSeconds(2))
        assertEquals(networkError, states.last())
    }

    @Test
    fun `page budget is not refilled by re-entering the screen`() {
        val silentProvider = object : EmbeddedContentProvider {
            override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
            override val contentView: View? = View(RuntimeEnvironment.getApplication())

            override fun start() = Unit

            override fun pause() = Unit

            override fun release() = Unit
        }
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            readyTimeout = Milliseconds(7_000L),
            providerFactory = { _, _ -> silentProvider },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        idleFor(Duration.ofSeconds(5))
        controller.pause()
        controller.start()

        idleFor(Duration.ofSeconds(1))
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })

        idleFor(Duration.ofMillis(1_100L))
        assertEquals(internalError, states.last())
    }

    @Test
    fun `non-positive config timeout falls back to the default`() {
        val controller = controller(configTimeout = Milliseconds(0L))
        controller.start()

        idleFor(Duration.ofMillis(29_999L))
        assertTrue(states.none { state -> state is EmbeddedBlockState.Empty })

        idleFor(Duration.ofMillis(2L))
        assertEquals(networkError, states.last())
    }

    @Test
    fun `each page is built with the selection time of its own answer`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val controller = controller(
            providerFactory = { _, selectionTime ->
                selectionTimes.add(selectionTime)
                FakeProvider()
            },
        )
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content, selectionTime = Milliseconds(2_000L))
        controller.pause()
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content.copy(inAppId = "another-winner"), selectionTime = Milliseconds(1_000L))

        assertEquals(listOf(Milliseconds(2_000L), Milliseconds(1_000L)), selectionTimes)
    }

    @Test
    fun `another page arriving while the first one still loads is built with its own selection time`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val controller = controller(
            providerFactory = { _, selectionTime ->
                selectionTimes.add(selectionTime)
                FakeProvider(onStart = {})
            },
        )
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content, selectionTime = Milliseconds(50L))
        assertEquals(EmbeddedBlockState.Loading, states.last())

        val movedLayer = (content.layers.single() as Layer.WebViewLayer)
            .copy(contentUrl = "https://static.example/another-page.html")
        blocksRegistry.pushContent("main-screen-top", content.copy(layers = listOf(movedLayer)), selectionTime = Milliseconds(30L))

        assertEquals(listOf(Milliseconds(50L), Milliseconds(30L)), selectionTimes)
    }

    @Test
    fun `release closes the registration`() {
        val controller = controller()
        controller.start()

        controller.release()

        assertEquals(null, blocksRegistry.lastHandle)
    }

    @Test
    fun `a re-resolve that changes only frequency or tags refreshes the snapshot without a rebuild`() {
        var snapshotFrequency: cloud.mindbox.mobile_sdk.inapp.domain.models.Frequency? = null
        var snapshotTags: Map<String, String>? = null
        var builtPages = 0
        val updatableProvider = object : ReadyUpdatableProvider() {
            override fun refreshMetricsSnapshot(content: InAppType.Embedded) {
                snapshotFrequency = content.frequency
                snapshotTags = content.tags
            }
        }
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            providerFactory = { _, _ -> updatableProvider.also { builtPages++ } },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        val changed = content.copy(
            frequency = cloud.mindbox.mobile_sdk.inapp.domain.models.Frequency(
                cloud.mindbox.mobile_sdk.inapp.domain.models.Frequency.Delay.OneTimePerSession
            ),
            tags = mapOf("a" to "b"),
        )
        blocksRegistry.pushContent("main-screen-top", changed)

        assertEquals(1, builtPages)
        assertEquals(changed.frequency, snapshotFrequency)
        assertEquals(mapOf("a" to "b"), snapshotTags)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `the same data loaded again with other warnings refreshes them on the page before the new session's data`() {
        val calls = mutableListOf<Any>()
        val updatableProvider = object : ReadyUpdatableProvider() {
            override fun refreshMetricsSnapshot(content: InAppType.Embedded) {
                calls.add(content.showWarnings())
            }

            override fun refreshForSession(
                params: Map<String, String>,
                sessionEpoch: SessionEpoch,
                selectionTime: Milliseconds,
                dynamicParams: Map<String, JsonElement>?,
                onResult: (DataPushOutcome) -> Unit,
            ) {
                calls.add(sessionEpoch)
                onResult(DataPushOutcome.CONFIRMED)
            }
        }
        val timeout = listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_TIMEOUT))
        val layer = content.layers.single() as Layer.WebViewLayer
        val contentWithWarnings = content.copy(layers = listOf(layer.copy(showWarnings = timeout)))
        val controller = controller(providerFactory = { _, _ -> updatableProvider })
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(contentWithWarnings, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.lastHandle?.onContentResolved(contentWithWarnings, placeAnswer(sessionEpoch = SessionEpoch(2L)))

        assertEquals(
            listOf(emptyList<InAppShowWarning>(), SessionEpoch(1L), timeout, SessionEpoch(2L)),
            calls,
        )
    }

    @Test
    fun `warnings of the ended session leave the page even when an earlier data push was confirmed after them`() {
        val snapshots = mutableListOf<List<InAppShowWarning>>()
        val refreshedSessions = mutableListOf<SessionEpoch>()
        var confirmPush: ((DataPushOutcome) -> Unit)? = null
        val updatableProvider = object : ReadyUpdatableProvider() {
            override fun refreshMetricsSnapshot(content: InAppType.Embedded) {
                snapshots.add(content.showWarnings())
            }

            override fun updateParams(params: Map<String, String>, dynamicParams: Map<String, JsonElement>?, onResult: (DataPushOutcome) -> Unit) {
                confirmPush = onResult
            }

            override fun refreshForSession(
                params: Map<String, String>,
                sessionEpoch: SessionEpoch,
                selectionTime: Milliseconds,
                dynamicParams: Map<String, JsonElement>?,
                onResult: (DataPushOutcome) -> Unit,
            ) {
                refreshedSessions.add(sessionEpoch)
            }
        }
        val failed = listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_FAILED))
        val updatedLayer = (content.layers.single() as Layer.WebViewLayer).copy(params = mapOf("items" to "[]"))
        val updated = content.copy(layers = listOf(updatedLayer))
        val updatedWithWarnings = content.copy(layers = listOf(updatedLayer.copy(showWarnings = failed)))
        val controller = controller(providerFactory = { _, _ -> updatableProvider })
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(updated, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(updatedWithWarnings, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        assertEquals(failed, snapshots.last())
        confirmPush?.invoke(DataPushOutcome.CONFIRMED)
        idleFor(Duration.ZERO)
        blocksRegistry.lastHandle?.onContentResolved(updated, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(SessionEpoch(1L)), refreshedSessions)
        assertEquals(emptyList<InAppShowWarning>(), snapshots.last())
    }

    @Test
    fun `same winner with new params updates the content in place`() {
        var updatedParams: Map<String, String>? = null
        val updatableProvider = object : ReadyUpdatableProvider() {
            override fun updateParams(params: Map<String, String>, dynamicParams: Map<String, JsonElement>?, onResult: (DataPushOutcome) -> Unit) {
                updatedParams = params
                onResult(DataPushOutcome.CONFIRMED)
            }
        }
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            providerFactory = { _, _ -> updatableProvider },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        val refreshedLayer = (content.layers.single() as Layer.WebViewLayer)
            .copy(params = mapOf("items" to "[]"))
        blocksRegistry.pushContent("main-screen-top", content.copy(layers = listOf(refreshedLayer)))

        assertEquals(mapOf("items" to "[]"), updatedParams)
    }

    @Test
    fun `same winner at another page address rebuilds the content instead of deduplicating it`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val first = createdProviders.single()

        val movedLayer = (content.layers.single() as Layer.WebViewLayer)
            .copy(contentUrl = "https://static.example/another-page.html")
        blocksRegistry.pushContent("main-screen-top", content.copy(layers = listOf(movedLayer)))

        assertEquals(2, createdProviders.size)
        assertEquals(1, first.releaseCount)
    }

    @Test
    fun `new params with a new page address rebuild instead of updating in place`() {
        class RecordingUpdatableProvider : ReadyUpdatableProvider() {
            var updatedParams: Map<String, String>? = null

            override fun updateParams(params: Map<String, String>, dynamicParams: Map<String, JsonElement>?, onResult: (DataPushOutcome) -> Unit) {
                updatedParams = params
                onResult(DataPushOutcome.CONFIRMED)
            }
        }

        val updatables = mutableListOf<RecordingUpdatableProvider>()
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            providerFactory = { _, _ -> RecordingUpdatableProvider().also { updatables.add(it) } },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        val movedLayer = (content.layers.single() as Layer.WebViewLayer)
            .copy(contentUrl = "https://static.example/another-page.html", params = mapOf("items" to "[]"))
        blocksRegistry.pushContent("main-screen-top", content.copy(layers = listOf(movedLayer)))

        assertEquals(2, updatables.size)
        assertEquals(null, updatables.first().updatedParams)
    }

    @Test
    fun `nameless block collapses to empty`() {
        val controller = EmbeddedBlockContentController(
            placeSystemName = null,
            configTimeout = Milliseconds(30_000L),
            providerFactory = { _, _ -> FakeProvider() },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }

        controller.start()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertTrue(blocksRegistry.appearedPlaces.isEmpty())
    }

    @Test
    fun `delivery of the same winner after a failure rebuilds the content`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val failed = createdProviders.single()
        failed.onStateChange?.invoke(networkError)
        assertEquals(networkError, states.last())

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(2, createdProviders.size)
        assertEquals(1, failed.releaseCount)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `a block whose page rendered zero elements asks for its content again on return, as on iOS`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val drewNothing = createdProviders.single()
        drewNothing.onStateChange?.invoke(EmbeddedBlockState.Empty)
        controller.pause()

        controller.start()

        assertEquals(1, drewNothing.releaseCount)
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `delivery of the same winner to a collapsed block rebuilds the content`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val drewNothing = createdProviders.single()
        drewNothing.onStateChange?.invoke(EmbeddedBlockState.Empty)
        assertEquals(EmbeddedBlockState.Empty, states.last())

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(2, createdProviders.size)
        assertEquals(1, drewNothing.releaseCount)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `provider factory crash degrades to failed instead of crashing the host`() {
        val controller = EmbeddedBlockContentController(
            placeSystemName = "main-screen-top",
            configTimeout = Milliseconds(30_000L),
            providerFactory = { _, _ -> error("factory boom") },
            blocksRegistry = { blocksRegistry },
        ).apply { onStateChange = { state -> states.add(state) } }
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(internalError, states.last())
    }

    @Test
    fun `crash in the host state listener stays contained`() {
        val controller = controller()
        controller.onStateChange = { error("host listener boom") }

        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(listOf("main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a block holds content from the delivery until it shows, and lets go on Failed or Empty`() {
        val controller = controller()
        controller.start()
        assertTrue(controller.isHoldingContent)

        blocksRegistry.pushContent("main-screen-top", content)
        assertTrue(controller.isHoldingContent)
        assertEquals(emptyList<String>(), blocksRegistry.droppedPlaces)

        createdProviders.last().onStateChange?.invoke(networkError)
        assertFalse(controller.isHoldingContent)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
    }

    @Test
    fun `nothing to show drops the content for the place, and so does releasing the block`() {
        val controller = controller()
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(null)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)

        controller.release()
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.droppedPlaces)
    }

    @Test
    fun `content arriving after the block gave up is dropped and the registry is told`() {
        val controller = controller(configTimeout = Milliseconds(30_000L))
        controller.start()
        idleFor(Duration.ofMillis(30_001L))
        val droppedByTimeout = blocksRegistry.droppedPlaces.size

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(droppedByTimeout + 1, blocksRegistry.droppedPlaces.size)
        assertFalse(controller.isHoldingContent)
        assertEquals(0, createdProviders.size)
    }

    @Test
    fun `the SDK having no config fails the block with a network error at once and ships the place-named failure`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker) { _, _ -> FakeProvider() }
        controller.start()
        idleFor(Duration.ofMillis(250L))

        blocksRegistry.lastHandle?.onConfigUnavailable()

        assertEquals(networkError, states.last())
        verify(exactly = 1) {
            tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), Milliseconds(250L), WaitBudgetPhase.CONFIG_MISSING)
        }
        assertTrue(blocksRegistry.droppedPlaces.contains("main-screen-top"))

        idleFor(Duration.ofMillis(30_001L))
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
    }

    @Test
    fun `a place where no candidate got its data fails the block with the reason of the failure and sends no wait failure`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker) { _, _ -> FakeProvider() }
        controller.start()

        blocksRegistry.lastHandle?.onDataUnavailable(placeAnswer(), MindboxEmbeddedBlockFailReason.NETWORK_ERROR)

        assertEquals(networkError, states.last())
        assertEquals(0, createdProviders.size)
        verify(exactly = 0) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }

        idleFor(Duration.ofMillis(30_001L))
        assertEquals(networkError, states.last())
        verify(exactly = 0) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
    }

    @Test
    fun `data that did not fit fails the block with an internal error`() {
        val controller = controller { _, _ -> FakeProvider() }
        controller.start()

        blocksRegistry.lastHandle?.onDataUnavailable(placeAnswer(), MindboxEmbeddedBlockFailReason.INTERNAL_ERROR)

        assertEquals(internalError, states.last())
    }

    @Test
    fun `a data failure that arrives while the block is paused is reported on its return`() {
        val controller = controller { _, _ -> FakeProvider() }
        controller.start()
        controller.pause()
        val reportedBeforeAnswer = states.size

        blocksRegistry.lastHandle?.onDataUnavailable(placeAnswer(), MindboxEmbeddedBlockFailReason.NETWORK_ERROR)
        assertEquals(reportedBeforeAnswer, states.size)

        controller.start()

        assertEquals(networkError, states.last())
    }

    @Test
    fun `a data failure keeps the content a block is showing until the block leaves the screen`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        assertEquals(EmbeddedBlockState.Ready, states.last())

        blocksRegistry.lastHandle?.onDataUnavailable(placeAnswer(), MindboxEmbeddedBlockFailReason.NETWORK_ERROR)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)

        controller.pause()

        assertEquals(networkError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `a data failure after an operation keeps the content a block is showing until the block leaves the screen`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        assertEquals(EmbeddedBlockState.Ready, states.last())

        blocksRegistry.lastHandle?.onDataUnavailable(placeAnswer(isByOperation = true), MindboxEmbeddedBlockFailReason.INTERNAL_ERROR)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)

        controller.pause()

        assertEquals(internalError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `an answer the SDK could not give keeps the content a block is showing until the block leaves the screen`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker)
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        assertEquals(EmbeddedBlockState.Ready, states.last())

        blocksRegistry.lastHandle?.onConfigUnavailable()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), WaitBudgetPhase.CONFIG_MISSING) }

        controller.pause()

        assertEquals(networkError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(null, controller.contentView)
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
    }

    @Test
    fun `an answer the SDK could not give to an operation drops the content a block was showing at once`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        blocksRegistry.lastHandle?.onConfigUnavailable(placeAnswer(isByOperation = true))

        assertEquals(networkError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(null, controller.contentView)
    }

    @Test
    fun `an answer the SDK could not give after the block gave up is dropped`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(configTimeout = Milliseconds(50L), tracker = tracker) { _, _ -> FakeProvider() }
        controller.start()
        idleFor(Duration.ofMillis(51L))
        assertEquals(networkError, states.last())
        val reportedSoFar = states.size

        blocksRegistry.lastHandle?.onConfigUnavailable()

        assertEquals(reportedSoFar, states.size)
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
    }

    @Test
    fun `a winner without a webview layer is an internal error with a report`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker) { _, _ -> FakeProvider() }
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content.copy(layers = emptyList(), tags = mapOf("a" to "b")))

        assertEquals(internalError, states.last())
        verify(exactly = 1) {
            tracker.sendBlockFailure(
                inAppId = "embedded-id",
                failureReason = FailureReason.UNKNOWN_ERROR,
                errorDetails = any(),
                tags = mapOf("a" to "b"),
            )
        }
    }

    @Test
    fun `content that cannot be built is an internal error with a report`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker) { _, _ -> null }
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(internalError, states.last())
        verify(exactly = 1) {
            tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any())
        }
    }

    @Test
    fun `a page whose start crashes is an internal error with a report`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val crashing = FakeProvider(contentView = null, onStart = { throw IllegalStateException("boom") })
        val controller = controller(tracker = tracker) { _, _ -> crashing }
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(internalError, states.last())
        assertEquals(1, crashing.releaseCount)
        verify(exactly = 1) {
            tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any())
        }
    }

    @Test
    fun `a page whose resume crashes is an internal error with a report`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val provider = FakeProvider(
            onStart = {
                if (startCount > 1) throw IllegalStateException("boom")
                onStateChange?.invoke(EmbeddedBlockState.Ready)
            },
        )
        val controller = controller(tracker = tracker) { _, _ -> provider }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        assertEquals(EmbeddedBlockState.Ready, states.last())

        controller.pause()
        controller.start()

        assertEquals(listOf(EmbeddedBlockState.Ready, internalError), states.takeLast(2))
        assertEquals(listOf("main-screen-top"), blocksRegistry.appearedPlaces)
        verify(exactly = 1) {
            tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any())
        }
    }

    @Test
    fun `ready content without a view is an internal error with a report`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val viewless = FakeProvider(contentView = null)
        val controller = controller(tracker = tracker) { _, _ -> viewless }
        controller.start()

        blocksRegistry.pushContent("main-screen-top", content)

        assertEquals(internalError, states.last())
        assertTrue(states.none { state -> state is EmbeddedBlockState.Ready })
        assertEquals(1, viewless.releaseCount)
        assertEquals(null, controller.contentView)
        verify(exactly = 1) {
            tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any())
        }
    }

    @Test
    fun `the same failure reported twice is one state and a new reason is another`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        val provider = createdProviders.single()

        provider.onStateChange?.invoke(networkError)
        provider.onStateChange?.invoke(networkError)
        provider.onStateChange?.invoke(internalError)

        assertEquals(
            listOf(
                networkError,
                internalError,
            ),
            states.filterIsInstance<EmbeddedBlockState.Failed>(),
        )
    }

    @Test
    fun `an answer the SDK could not give to a paused block waits for its return, then fails it and asks afresh`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()

        blocksRegistry.lastHandle?.onConfigUnavailable()
        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf(networkError), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `nothing to show for a block showing content keeps it until the block leaves the screen`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        assertTrue(controller.contentView != null)

        controller.pause()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
    }

    @Test
    fun `an operation that leaves the place empty collapses a shown block at once`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(isByOperation = true))

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `nothing to show for a block that has not shown content yet collapses it at once`() {
        val controller = controller { _, _ -> FakeProvider(onStart = {}).also { createdProviders.add(it) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        assertEquals(EmbeddedBlockState.Loading, states.last())

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `nothing to show parked while the block was away collapses it at once on return`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Empty), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(null, controller.contentView)
    }

    @Test
    fun `a block that left with nothing on it and is refused again while away stays collapsed on its return and asks its place again`() {
        val controller = controller()
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(emptyList<EmbeddedBlockState>(), states.drop(reportedBeforeReturn))
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    private fun collapsedBlockAway(
        tracker: InAppFailureTracker,
        collapse: EmbeddedBlockHandle.() -> Unit,
    ): EmbeddedBlockContentController {
        val controller = controller(configTimeout = Milliseconds(50L), tracker = tracker)
        controller.start()
        blocksRegistry.lastHandle?.collapse()
        controller.pause()
        return controller
    }

    @Test
    fun `a block that left with nothing on it and is refused again while away starts no wait for its place on its return`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = collapsedBlockAway(tracker) { onContentResolved(null) }
        blocksRegistry.lastHandle?.onContentResolved(null)

        controller.start()
        idleFor(Duration.ofMillis(51L))

        assertEquals(EmbeddedBlockState.Empty, states.last())
        verify(exactly = 0) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
    }

    @Test
    fun `a block that left with nothing on it fails for the host on its return when the SDK could not answer while it was away, and starts no wait for its place`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = collapsedBlockAway(tracker) { onContentResolved(null) }
        blocksRegistry.lastHandle?.onConfigUnavailable()
        val reportedBeforeReturn = states.size

        controller.start()
        idleFor(Duration.ofMillis(51L))

        assertEquals(listOf(networkError), states.drop(reportedBeforeReturn))
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a block that left failed is collapsed for the host on its return when its place had nothing to show while it was away, and starts no wait for its place`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = collapsedBlockAway(tracker) { onConfigUnavailable() }
        blocksRegistry.lastHandle?.onContentResolved(null)
        val reportedBeforeReturn = states.size

        controller.start()
        idleFor(Duration.ofMillis(51L))

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Empty), states.drop(reportedBeforeReturn))
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a block that left failed and could not be answered again while away stays failed on its return and starts no wait for its place`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = collapsedBlockAway(tracker) { onConfigUnavailable() }
        blocksRegistry.lastHandle?.onConfigUnavailable()
        val reportedBeforeReturn = states.size

        controller.start()
        idleFor(Duration.ofMillis(51L))

        assertEquals(emptyList<EmbeddedBlockState>(), states.drop(reportedBeforeReturn))
        verify(exactly = 2) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a block that left with nothing on it waits for its place within its wait budget on its return when the answer parked for it is of an ended session`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = collapsedBlockAway(tracker) { onContentResolved(null) }
        blocksRegistry.lastHandle?.onContentResolved(null)
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        val reportedBeforeReturn = states.size

        controller.start()
        idleFor(Duration.ofMillis(51L))

        assertEquals(listOf(EmbeddedBlockState.Loading, networkError), states.drop(reportedBeforeReturn))
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), Milliseconds(50L), any()) }
    }

    @Test
    fun `a block that left with nothing on it waits for its place within its wait budget on its return when the show of the winner parked for it can no longer be reserved in its session`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = collapsedBlockAway(tracker) { onContentResolved(null) }
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer().copy(isShowReserved = false))
        blocksRegistry.reservation = PlaceShowReservation.STALE
        val reportedBeforeReturn = states.size

        controller.start()
        idleFor(Duration.ofMillis(51L))

        assertEquals(listOf(EmbeddedBlockState.Loading, networkError), states.drop(reportedBeforeReturn))
        assertTrue(createdProviders.isEmpty())
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), Milliseconds(50L), any()) }
    }

    private fun EmbeddedBlockContentController.comeBackBeforeTheReturnCheckThatEndsTheParkedContentsSession() {
        isAppInForeground = false
        pause()
        blocksRegistry.lastHandle?.onContentResolved(content)
        isAppInForeground = true
        blocksRegistry.isReturnCheckPending = true
        start()
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        blocksRegistry.isReturnCheckPending = false
        onReturnChecked()
        idleFor(Duration.ofMillis(51L))
    }

    @Test
    fun `a block that left with nothing on it and is back before the session check of the app's return waits for its place within its wait budget when the check ends the session of the content parked for it`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(configTimeout = Milliseconds(50L), tracker = tracker)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(null)
        val reportedBeforeLeaving = states.size

        controller.comeBackBeforeTheReturnCheckThatEndsTheParkedContentsSession()

        assertEquals(listOf(EmbeddedBlockState.Loading, networkError), states.drop(reportedBeforeLeaving))
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), Milliseconds(50L), any()) }
    }

    @Test
    fun `a block that left waiting for its first answer and is back before the session check of the app's return waits for its place within its wait budget when the check ends the session of the content parked for it`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(configTimeout = Milliseconds(50L), tracker = tracker)
        controller.start()

        controller.comeBackBeforeTheReturnCheckThatEndsTheParkedContentsSession()

        assertEquals(listOf(EmbeddedBlockState.Loading, networkError), states)
        verify(exactly = 1) { tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), Milliseconds(50L), any()) }
    }

    @Test
    fun `a block holding a collapse is not kept for its screen`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        assertTrue(controller.isRetainable)

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        assertFalse(controller.isRetainable)
    }

    @Test
    fun `content arriving while a collapse is held cancels the collapse`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        controller.pause()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        assertTrue(controller.isRetainable)
    }

    @Test
    fun `a data push that fails after the place became empty does not rebuild the content`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        val refreshedLayer = (content.layers.single() as Layer.WebViewLayer).copy(params = mapOf("items" to "[]"))
        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = listOf(refreshedLayer)), placeAnswer())
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        providers.single().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, providers.size)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `content is confirmed for the session whose answer built it`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))

        assertEquals(listOf(SessionEpoch(2L)), providers.single().confirmedSessions)
    }

    @Test
    fun `a new session's same content refreshes the page in place once, with the same params, under the placeholder until it renders`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(1, providers.size)
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        assertEquals(listOf((content.layers.single() as Layer.WebViewLayer).params), providers.single().sessionRefreshParams)
        assertTrue(providers.single().paramUpdates.isEmpty())
        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a page taking a new session's data in place stays with its block, covered until it renders again`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)

        idleFor(Duration.ofMillis(6_999L))
        assertEquals(EmbeddedBlockState.Loading, states.last())
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
        assertEquals(1, providers.size)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a page that never renders the new session's data it took fails its block within the ready budget`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)

        idleFor(Duration.ofMillis(7_001L))

        assertEquals(internalError, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a page covered for a new session waits for that session's answer for the wait budget, then fails with a network error`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L), tracker = tracker, hasConfig = { true })
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.onSessionRenewed()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
        assertTrue(controller.isPageCovered)
        assertEquals(0, providers.single().releaseCount)
        verify(exactly = 0) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }

        idleFor(Duration.ofMillis(2L))

        assertEquals(networkError, states.last())
        assertFalse(controller.isPageCovered)
        assertEquals(1, providers.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
        verify(exactly = 1) {
            tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), Milliseconds(30_000L), WaitBudgetPhase.RESOLVE_PENDING)
        }
    }

    @Test
    fun `a page covered again after taking a new session's data waits the whole budget for the next session's answer`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        providers.single().render()
        idleFor(Duration.ofMillis(30_001L))
        assertEquals(EmbeddedBlockState.Ready, states.last())
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))

        controller.onSessionRenewed()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a covered page back from background during the new session's delay keeps waiting beyond the wait budget`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        isAppInForeground = false
        controller.pause()
        isAppInForeground = true

        controller.start()
        idleFor(Duration.ofMillis(60_000L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
    }

    @Test
    fun `the wait budget of a covered page does not tick while the app is in background`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()
        idleFor(Duration.ofMillis(20_000L))
        isAppInForeground = false
        controller.pause()
        idleFor(Duration.ofMillis(60_000L))
        isAppInForeground = true

        controller.start()
        idleFor(Duration.ofMillis(9_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })

        idleFor(Duration.ofMillis(2L))

        assertEquals(networkError, states.last())
    }

    @Test
    fun `a page refusing a refresh past the end of its session waits for the next session's answer within the wait budget`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithRefreshOutlivingItsSession(providers)
        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        idleFor(Duration.ofMillis(2L))

        assertEquals(networkError, states.last())
        assertEquals(1, providers.single().releaseCount)
    }

    @Test
    fun `the page is told when it is covered and when the cover comes off`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.onSessionRenewed()

        assertEquals(listOf(true), providers.single().coverChanges)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(listOf(true, false), providers.single().coverChanges)
    }

    @Test
    fun `a new session begun while the page is on screen covers it with the placeholder, keeping the page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.onSessionRenewed()

        assertEquals(listOf(EmbeddedBlockState.Loading, EmbeddedBlockState.Ready, EmbeddedBlockState.Loading), states)
        assertTrue(controller.isPageCovered)
        assertEquals(0, providers.single().releaseCount)
        assertTrue(controller.contentView != null)
        assertTrue(controller.isRetainable)
    }

    @Test
    fun `a covered page that reports itself shown again before taking the new session's data stays covered`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()
        isAppInForeground = false
        controller.pause()
        isAppInForeground = true

        controller.start()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
    }

    @Test
    fun `a covered page that rendered the new session's data while its block was paused is shown again on the block's return`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        isAppInForeground = false
        controller.pause()
        providers.single().renderWhilePaused()
        isAppInForeground = true

        controller.start()
        idleFor(Duration.ofMillis(60_000L))

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a page of an ended session that renders after the session changed is covered instead of shown`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        providers.single().render()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Loading, EmbeddedBlockState.Loading), states)
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a page of an ended session that renders during the new session's delay is covered without the wait budget`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false, tracker = tracker, hasConfig = { true })
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))

        providers.single().render()
        idleFor(Duration.ofMillis(60_000L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
        assertEquals(0, providers.single().releaseCount)
        verify(exactly = 0) { tracker.sendPlaceWaitBudgetExceeded(any(), any(), any()) }
    }

    @Test
    fun `a delay announced in the ended session does not stand the covered page's wait for the new session down`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.onSessionRenewed()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        idleFor(Duration.ofMillis(2L))

        assertEquals(networkError, states.last())
    }

    @Test
    fun `a delay the new session announced before its signal reached the block keeps standing the wait down through that signal`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(1L))

        controller.onSessionRenewed()
        idleFor(Duration.ofMillis(60_000L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a delay announced in the ended session while the block was on another screen does not stand its wait down on the block's return`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        controller.pause()
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        controller.start()
        idleFor(Duration.ofMillis(29_999L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        idleFor(Duration.ofMillis(2L))

        assertEquals(networkError, states.last())
    }

    @Test
    fun `a page owed a new session's data that renders after the session changed takes the data under the placeholder`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        providers.single().render()

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)

        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a new session's nothing to show collapses the page it covers at once`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertTrue(providers.single().withheldShows.isEmpty())
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `an answer the SDK could not give in a new session collapses the page it covers at once`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        blocksRegistry.lastHandle?.onConfigUnavailable(placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(networkError, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertTrue(providers.single().withheldShows.isEmpty())
    }

    @Test
    fun `a data failure in a new session collapses the page it covers at once`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        blocksRegistry.lastHandle?.onDataUnavailable(
            placeAnswer(sessionEpoch = SessionEpoch(1L), isByOperation = true),
            MindboxEmbeddedBlockFailReason.NETWORK_ERROR,
        )

        assertEquals(networkError, states.last())
        assertEquals(1, providers.single().releaseCount)
    }

    @Test
    fun `a new session's refusal parked while the block was in background collapses it on its return before its first frame`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        isAppInForeground = true
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Empty), states.drop(reportedBeforeReturn))
        assertEquals(1, providers.single().releaseCount)
        assertTrue(providers.single().withheldShows.isEmpty())
    }

    @Test
    fun `a new session's other winner replaces the covered page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "other-winner"), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(2, providers.size)
        assertEquals(1, providers.first().releaseCount)
        assertEquals(listOf(SessionEpoch(1L)), providers.last().confirmedSessions)
        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a new session's delayed winner keeps the page covered through the delay`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()

        blocksRegistry.lastHandle?.onContentPending(SessionEpoch(0L))
        idleFor(Duration.ofMillis(60_000L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a covered page is kept for its screen like a shown one, and release lets it go`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onSessionRenewed()
        assertTrue(controller.isRetainable)

        controller.release()

        assertEquals(1, providers.single().releaseCount)
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a page covered again by a later session before it draws the previous session's data stays covered until the later session's data draws`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))
        controller.onSessionRenewed()

        providers.single().render()
        idleFor(Duration.ofMillis(7_001L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(listOf(SessionEpoch(1L), SessionEpoch(2L)), providers.single().sessionRefreshes)
        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a page that drew the previous session's data while its block was paused stays covered on the block's return in a later session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        isAppInForeground = false
        controller.pause()
        providers.single().renderWhilePaused()
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))
        isAppInForeground = true

        controller.start()
        idleFor(Duration.ofMillis(7_001L))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertTrue(states.none { state -> state is EmbeddedBlockState.Failed })
    }

    @Test
    fun `params of the new session whose push to the covered page was abandoned lift the cover once sent again and rendered`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        val refreshed = contentWithParams(mapOf("items" to "[]"))
        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.ABANDONED)
        shadowOf(Looper.getMainLooper()).idle()

        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(mapOf("items" to "[]"), mapOf("items" to "[]")), providers.single().paramUpdates)
        assertTrue(controller.isPageCovered)

        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a covered page that renders nothing for the data of an ended session stays covered for the new session's answer`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))
        controller.onSessionRenewed()

        providers.single().rendersNothing = true

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertEquals(0, providers.single().releaseCount)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        shadowOf(Looper.getMainLooper()).idle()
        providers.single().rendersNothing = false
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a covered page that does not confirm the new session's data within the ready budget fails its block as presentation_failed`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        idleFor(Duration.ofMillis(6_999L))
        assertEquals(EmbeddedBlockState.Loading, states.last())
        idleFor(Duration.ofMillis(2L))

        assertEquals(internalError, states.last())
        assertEquals(1, providers.single().releaseCount)
    }

    @Test
    fun `a page on screen through the app's background and return within its session is not covered`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        isAppInForeground = false
        controller.pause()
        isAppInForeground = true

        controller.start()
        controller.onReturnChecked()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))

        assertEquals(listOf(EmbeddedBlockState.Loading, EmbeddedBlockState.Ready), states)
        assertFalse(controller.isPageCovered)
        assertTrue(providers.single().sessionRefreshes.isEmpty())
    }

    @Test
    fun `the same content again within its session does not refresh the page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        controller.pause()
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertTrue(providers.single().sessionRefreshes.isEmpty())
        assertTrue(providers.single().paramUpdates.isEmpty())
    }

    @Test
    fun `a new session's content with new params refreshes the page for the session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        val refreshedLayer = (content.layers.single() as Layer.WebViewLayer).copy(params = mapOf("items" to "[]"))

        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = listOf(refreshedLayer)), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        assertEquals(listOf(mapOf("items" to "[]")), providers.single().sessionRefreshParams)
        assertTrue(providers.single().paramUpdates.isEmpty())
    }

    private fun contentWithParams(params: Map<String, String>): InAppType.Embedded =
        content.copy(layers = listOf((content.layers.single() as Layer.WebViewLayer).copy(params = params)))

    @Test
    fun `a new session's content with new params answered twice before the page takes them is sent to the page once`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        val refreshed = contentWithParams(mapOf("items" to "[]"))

        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        assertTrue(providers.single().paramUpdates.isEmpty())
    }

    @Test
    fun `other params answered while a new session's params are on their way to the page replace them`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(contentWithParams(mapOf("items" to "[]")), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        blocksRegistry.lastHandle?.onContentResolved(contentWithParams(mapOf("items" to "[1]")), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(mapOf("items" to "[]")), providers.single().sessionRefreshParams)
        assertEquals(listOf(mapOf("items" to "[1]")), providers.single().paramUpdates)
    }

    @Test
    fun `the params a page shows answered while a new session's other params are on their way to it are sent to it again`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(contentWithParams(mapOf("items" to "[]")), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf((content.layers.single() as Layer.WebViewLayer).params), providers.single().paramUpdates)
    }

    @Test
    fun `a later session answering with the params on their way to the page refreshes the page for that session with those params`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        val refreshed = contentWithParams(mapOf("items" to "[]"))
        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(2L)))

        assertEquals(listOf(SessionEpoch(1L), SessionEpoch(2L)), providers.single().sessionRefreshes)
        assertEquals(listOf(mapOf("items" to "[]"), mapOf("items" to "[]")), providers.single().sessionRefreshParams)
        assertTrue(providers.single().paramUpdates.isEmpty())
    }

    @Test
    fun `a new session's content with new params covers the page until it renders them`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        val refreshed = contentWithParams(mapOf("items" to "[]"))

        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertEquals(listOf(mapOf("items" to "[]")), providers.single().sessionRefreshParams)

        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
        assertEquals(1, providers.size)
    }

    @Test
    fun `content whose params were on their way to a page that another winner replaced builds its page again`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        val refreshed = contentWithParams(mapOf("items" to "[]"))
        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        blocksRegistry.lastHandle?.onContentResolved(refreshed, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(3, providers.size)
        assertEquals(1, providers[1].releaseCount)
    }

    @Test
    fun `new params for a page still loading rebuild it instead of updating it in place`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        val refreshedLayer = (content.layers.single() as Layer.WebViewLayer).copy(params = mapOf("items" to "[]"))

        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = listOf(refreshedLayer)), placeAnswer(sessionEpoch = SessionEpoch(0L)))

        assertEquals(2, providers.size)
        assertEquals(1, providers.first().releaseCount)
        assertTrue(providers.first().paramUpdates.isEmpty())
    }

    @Test
    fun `a page still loading when a new session picks it again is refreshed once it renders`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        assertTrue(providers.single().sessionRefreshes.isEmpty())

        providers.single().render()

        assertEquals(1, providers.size)
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a page owed a new session's data that renders while its block is away gets the data once, after the block is back`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        isAppInForeground = false
        controller.pause()

        providers.single().render()

        assertTrue(providers.single().sessionRefreshes.isEmpty())

        isAppInForeground = true
        controller.start()
        providers.single().render()

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a page still loading when a new session picks it again is told at the answer to time that session's show from it`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))

        assertEquals(listOf(SessionEpoch(1L) to Milliseconds(300L)), providers.single().scheduledSessionRefreshes)
        assertTrue(providers.single().sessionRefreshes.isEmpty())
    }

    @Test
    fun `a new session's refresh due while the page loads waits for the session check of the app's return`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        isAppInForeground = false
        controller.pause()
        providers.single().render()
        isAppInForeground = true
        blocksRegistry.isReturnCheckPending = true

        controller.start()
        providers.single().render()

        assertTrue(providers.single().sessionRefreshes.isEmpty())

        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a new session's nothing to show arriving while its refresh is due collapses the page at once, and its content later rebuilds it`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.isReturnCheckPending = true
        providers.single().render()

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.first().releaseCount)
        assertTrue(providers.first().sessionRefreshes.isEmpty())
        assertFalse(providers.first().withheldShows.contains(true))

        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(2, providers.size)
        assertEquals(listOf(SessionEpoch(1L)), providers.last().confirmedSessions)
        assertTrue(providers.last().sessionRefreshes.isEmpty())
    }

    @Test
    fun `a new session's refresh due while the page loads is sent once when asking about the return check releases the checked blocks on the way`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.areChannelsDead = true

        providers.single().render()

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a new session's refresh due while the page loads is dropped when the session check of the app's return ends that session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        isAppInForeground = false
        controller.pause()
        providers.single().render()
        isAppInForeground = true
        blocksRegistry.isReturnCheckPending = true
        controller.start()
        providers.single().render()

        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))
        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertTrue(providers.single().sessionRefreshes.isEmpty())

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))

        assertEquals(listOf(SessionEpoch(2L)), providers.single().sessionRefreshes)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a new session's refresh due while the page loads is dropped when that session ended before the page rendered, the page staying covered for the next session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))

        providers.single().render()

        assertTrue(providers.single().sessionRefreshes.isEmpty())
        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(listOf(SessionEpoch(2L)), providers.single().sessionRefreshes)
        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a new session's refresh the page could not take fails its block as presentation_failed instead of rebuilding the page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(internalError, states.last())
        assertEquals(1, providers.size)
        assertEquals(1, providers.single().releaseCount)
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a new session's data push the SDK abandoned rebuilds nothing, keeps the page covered and is sent again by the session's next answer`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        providers.single().pushResult?.invoke(DataPushOutcome.ABANDONED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, providers.size)
        assertEquals(0, providers.single().releaseCount)
        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(SessionEpoch(1L), SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a new session's data push the SDK abandoned is sent again by the session's next answer arriving before the abandonment is reported`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        val abandonedPushResult = providers.single().pushResult
        providers.single().isDataPushAbandoned = true

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(SessionEpoch(1L), SessionEpoch(1L)), providers.single().sessionRefreshes)

        abandonedPushResult?.invoke(DataPushOutcome.ABANDONED)
        shadowOf(Looper.getMainLooper()).idle()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(1, providers.size)
        assertEquals(listOf(SessionEpoch(1L), SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    private fun controllerWithRefreshOutlivingItsSession(providers: MutableList<SessionAwareProvider>): EmbeddedBlockContentController {
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        isAppInForeground = false
        controller.pause()
        isAppInForeground = true
        controller.start()
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L), SessionEpoch(1L))
        return controller
    }

    @Test
    fun `a new session's refresh left unconfirmed past the end of that session keeps the page covered for the next session's answer`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithRefreshOutlivingItsSession(providers)

        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, providers.size)
        assertEquals(0, providers.single().releaseCount)
        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(2L)))

        assertEquals(listOf(SessionEpoch(1L), SessionEpoch(2L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a page rendering late the data of a refresh it refused past the end of that session stays covered`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithRefreshOutlivingItsSession(providers)
        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        providers.single().render()

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
    }

    @Test
    fun `the next session's refusal collapses the page whose refresh was left unconfirmed past the end of its session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        controllerWithRefreshOutlivingItsSession(providers)
        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(2L)))

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.first().releaseCount)
        assertFalse(providers.first().withheldShows.contains(true))
    }

    @Test
    fun `another winner of a new session is built as a page of that session and gets no data push`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))

        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(2, providers.size)
        assertEquals(listOf(SessionEpoch(1L)), providers.last().confirmedSessions)
        assertTrue(providers.last().sessionRefreshes.isEmpty())
        assertTrue(providers.last().scheduledSessionRefreshes.isEmpty())
        assertTrue(providers.last().paramUpdates.isEmpty())
    }

    @Test
    fun `a held collapse withholds the page's show and content that clears it lets the show go`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        assertEquals(true, providers.single().withheldShows.last())

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(false, providers.single().withheldShows.last())
        assertEquals(1, providers.size)
    }

    @Test
    fun `a different winner clearing a held collapse never lets the replaced page's show go`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(2, providers.size)
        assertEquals(listOf(true), providers.first().withheldShows)
        assertEquals(1, providers.first().releaseCount)
    }

    @Test
    fun `a winner without a webview layer keeps the content a block is showing until the block leaves the screen`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker)
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)

        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = emptyList()), placeAnswer())

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        verify(exactly = 1) { tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any()) }

        controller.pause()

        assertEquals(internalError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
        verify(exactly = 1) { tracker.sendBlockFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `nothing to show parked in a session that has ended keeps the content and lets the place answer again`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        assertTrue(blocksRegistry.droppedPlaces.isEmpty())
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `another winner parked in a session that has ended does not rebuild the page`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.start()

        assertEquals(1, createdProviders.size)
        assertEquals(0, createdProviders.single().releaseCount)
    }

    @Test
    fun `an operation's answer in a new session refreshes the page once like any other`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), isByOperation = true))
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `a new session's nothing to show arriving while the page takes that session's data collapses the block at once, and content again rebuilds the page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.first().releaseCount)
        assertFalse(providers.first().withheldShows.contains(true))

        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertEquals(2, providers.size)
        assertEquals(listOf(SessionEpoch(1L)), providers.first().sessionRefreshes)
        assertTrue(providers.last().sessionRefreshes.isEmpty())
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `a collapse held when the app goes to background survives it and the block returns still holding it`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        isAppInForeground = false
        controller.pause()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertEquals(listOf(true), providers.single().withheldShows)

        isAppInForeground = true
        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertEquals(listOf(true), providers.single().withheldShows)
        assertFalse(controller.isRetainable)
        assertTrue(blocksRegistry.droppedPlaces.isEmpty())
    }

    @Test
    fun `a collapse held through the background applies once the block leaves the screen inside the app`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        isAppInForeground = false
        controller.pause()
        isAppInForeground = true
        controller.start()

        controller.pause()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
    }

    @Test
    fun `nothing to show that reached a block away in background is held on its return`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        isAppInForeground = true

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        assertTrue(controller.contentView != null)

        controller.pause()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `an answer the SDK could not give that reached a block away in background is held on its return`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onConfigUnavailable()
        isAppInForeground = true

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)

        controller.pause()

        assertEquals(networkError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `a block away only because the app went to background tells the registry so until it returns`() {
        val controller = controller()
        controller.start()
        val handle = blocksRegistry.lastHandle!!
        assertFalse(handle.isPausedForBackground)

        isAppInForeground = false
        controller.pause()
        assertTrue(handle.isPausedForBackground)

        controller.start()
        assertFalse(handle.isPausedForBackground)

        isAppInForeground = true
        controller.pause()
        assertFalse(handle.isPausedForBackground)
    }

    @Test
    fun `a winner without a page that reaches a block away reports its failure at once and not again on its return`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker)
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()

        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = emptyList()), placeAnswer())

        verify(exactly = 1) { tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any()) }
        val reportedBeforeReturn = states.size

        controller.start()

        verify(exactly = 1) { tracker.sendBlockFailure(inAppId = "embedded-id", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any()) }
        assertEquals(listOf(internalError), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(1, createdProviders.single().startCount)
        assertEquals(null, controller.contentView)
    }

    @Test
    fun `a winner without a page that fails a block on its return and wins the place again sends one show failure`() {
        val time = mockk<TimeProvider> { every { currentTimeMillis() } returns 0L }
        val repository = mockk<InAppRepository>(relaxed = true)
        val toggles = mockk<FeatureToggleManager> { every { isEnabled(any()) } returns true }
        val controller = controller(tracker = InAppFailureTrackerImpl(time, repository, toggles, SessionStorageManager(time)))
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = emptyList()), placeAnswer())

        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = emptyList()), placeAnswer())

        assertEquals(internalError, states.last())
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
        verify(exactly = 1) { repository.sendInAppShowErrors(any()) }
    }

    @Test
    fun `an answer the SDK could not give to a paused block that has not shown content waits for its return, then fails it and asks afresh`() {
        val controller = controller { _, _ -> FakeProvider(onStart = {}).also { createdProviders.add(it) } }
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        controller.pause()

        blocksRegistry.lastHandle?.onConfigUnavailable()

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf(networkError), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a page rebuilt after its new session's refresh crashed carries the time the failed page counted for that session`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, selectionTimes = selectionTimes)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L), selectionTime = Milliseconds(100L)))
        providers.first().timeToDisplayBySession[SessionEpoch(1L)] = Milliseconds(450L)
        providers.first().crashesOnSessionRefresh = true

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(400L)))

        assertEquals(2, providers.size)
        assertEquals(listOf(Milliseconds(100L), Milliseconds(450L)), selectionTimes)
    }

    @Test
    fun `a page rebuilt after an update within its session failed carries only the selection time of the answer that asked for it`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, selectionTimes = selectionTimes)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L), selectionTime = Milliseconds(100L)))
        providers.first().timeToDisplayBySession[SessionEpoch(0L)] = Milliseconds(9_000L)
        val refreshedLayer = (content.layers.single() as Layer.WebViewLayer).copy(params = mapOf("items" to "[]"))
        blocksRegistry.lastHandle?.onContentResolved(
            content.copy(layers = listOf(refreshedLayer)),
            placeAnswer(sessionEpoch = SessionEpoch(0L), selectionTime = Milliseconds(50L)),
        )

        providers.first().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, providers.size)
        assertEquals(listOf(Milliseconds(100L), Milliseconds(50L)), selectionTimes)
    }

    private val blockScreen: Activity = Robolectric.buildActivity(Activity::class.java).get()
    private val otherScreen: Activity = Robolectric.buildActivity(Activity::class.java).get()

    private fun controllerHoldingThroughBackground(providers: MutableList<SessionAwareProvider>): EmbeddedBlockContentController {
        val controller = sessionAwareController(providers, hostActivity = { blockScreen })
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        isAppInForeground = false
        controller.pause()
        return controller
    }

    @Test
    fun `a collapse held through the background applies as soon as the app comes back on another screen, and the block returns collapsed`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerHoldingThroughBackground(providers)

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
        assertFalse(controller.isPausedForBackground)

        isAppInForeground = true
        val reportedBeforeReturn = states.size
        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Loading), states.drop(reportedBeforeReturn))
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a collapse held through the background survives the app coming back on the block's own screen`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerHoldingThroughBackground(providers)

        controller.onAppResumedOn(blockScreen)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertTrue(controller.isPausedForBackground)

        isAppInForeground = true
        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a block whose screen is unknown keeps its background pause when the app comes back`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())
        isAppInForeground = false
        controller.pause()

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertTrue(controller.isPausedForBackground)
    }

    @Test
    fun `nothing to show that reached a block away in background collapses it as soon as the app comes back on another screen, and the block returns collapsed`() {
        val controller = controller(hostActivity = { blockScreen })
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)

        isAppInForeground = true
        val reportedBeforeReturn = states.size
        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Loading), states.drop(reportedBeforeReturn))
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `an answer the SDK could not give that reached a block away in background fails it as soon as the app comes back on another screen, and the block returns asking afresh`() {
        val controller = controller(hostActivity = { blockScreen })
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onConfigUnavailable()

        controller.onAppResumedOn(otherScreen)

        assertEquals(networkError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)

        isAppInForeground = true
        val reportedBeforeReturn = states.size
        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Loading), states.drop(reportedBeforeReturn))
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `an answer the SDK could not give that reached a block holding a collapse through the background is the only outcome the app's return on another screen reports`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerHoldingThroughBackground(providers)
        blocksRegistry.lastHandle?.onConfigUnavailable()
        val reportedBeforeLeaving = states.size

        controller.onAppResumedOn(otherScreen)

        assertEquals(listOf<EmbeddedBlockState>(networkError), states.drop(reportedBeforeLeaving))
        assertEquals(1, providers.single().releaseCount)
    }

    @Test
    fun `content that reached a block away in background over a held collapse cancels it, so the app coming back on another screen keeps the block and its return keeps the page in place`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerHoldingThroughBackground(providers)
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertTrue(blocksRegistry.droppedPlaces.isEmpty())
        assertEquals(listOf(true), providers.single().withheldShows)

        isAppInForeground = true
        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(1, providers.size)
        assertEquals(0, providers.single().releaseCount)
        assertEquals(listOf(true, false), providers.single().withheldShows)
        assertEquals(listOf(content.inAppId to SessionEpoch(0L)), blocksRegistry.reservedShows)
    }

    @Test
    fun `a block whose page rendered nothing and that the app's return on another screen collapsed is not left behind for a new session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithEmptiedPageThroughBackground(providers)

        controller.onAppResumedOn(otherScreen)
        controller.onSessionRenewed()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertFalse(controller.isLeftBehind)
    }

    @Test
    fun `a block a new session left behind whose page renders nothing off screen is not left behind for the next new session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)
        controller.pause()
        controller.onSessionRenewed()
        assertTrue(controller.isLeftBehind)

        providers.single().rendersNothing = true
        controller.onSessionRenewed()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertFalse(controller.isLeftBehind)
    }

    @Test
    fun `a block the app's return left on another screen whose page renders nothing off screen is not left behind for a new session`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers, hostActivity = { blockScreen })
        isAppInForeground = false
        controller.pause()
        controller.onAppResumedOn(otherScreen)
        assertTrue(controller.isLeftBehind)

        providers.single().rendersNothing = true
        controller.onSessionRenewed()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertFalse(controller.isLeftBehind)
    }

    private class PageReportingOnScreen : EmbeddedContentProvider {
        override var onStateChange: ((EmbeddedBlockState) -> Unit)? = null
        override val contentView: View = View(RuntimeEnvironment.getApplication())
        private var isShown = false
        private var lastState: EmbeddedBlockState = EmbeddedBlockState.Loading

        override val isAttemptAlive: Boolean
            get() = lastState == EmbeddedBlockState.Loading || lastState == EmbeddedBlockState.Ready

        override fun start() {
            isShown = true
            report(lastState)
        }

        override fun pause() {
            isShown = false
        }

        override fun release() = Unit

        fun report(state: EmbeddedBlockState) {
            lastState = state
            if (isShown) onStateChange?.invoke(state)
        }
    }

    private fun controllerLoadingPage(pages: MutableList<PageReportingOnScreen>): EmbeddedBlockContentController {
        val controller = controller(
            hostActivity = { blockScreen },
            providerFactory = { _, _ -> PageReportingOnScreen().also { page -> pages.add(page) } },
        )
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        return controller
    }

    @Test
    fun `a block whose page rendered nothing off screen after it left while loading is not left behind by a new session, also once the page renders later`() {
        val pages = mutableListOf<PageReportingOnScreen>()
        val controller = controllerLoadingPage(pages)
        controller.pause()
        pages.single().report(EmbeddedBlockState.Empty)

        controller.onSessionRenewed()
        assertFalse(controller.isLeftBehind)

        pages.single().report(EmbeddedBlockState.Ready)
        assertFalse(controller.isLeftBehind)
    }

    @Test
    fun `a block whose page rendered nothing in background while loading is not left behind by the app's return on another screen, also once the page renders later`() {
        val pages = mutableListOf<PageReportingOnScreen>()
        val controller = controllerLoadingPage(pages)
        isAppInForeground = false
        controller.pause()
        pages.single().report(EmbeddedBlockState.Empty)

        controller.onAppResumedOn(otherScreen)
        assertFalse(controller.isLeftBehind)

        pages.single().report(EmbeddedBlockState.Ready)
        assertFalse(controller.isLeftBehind)
    }

    @Test
    fun `a block a new session left behind while its page loaded is not left behind any more once the page fails off screen`() {
        val pages = mutableListOf<PageReportingOnScreen>()
        val controller = controllerLoadingPage(pages)
        controller.pause()
        controller.onSessionRenewed()
        assertTrue(controller.isLeftBehind)

        pages.single().report(EmbeddedBlockState.Failed(FailureReason.WEBVIEW_LOAD_FAILED))

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertFalse(controller.isLeftBehind)
    }

    private fun controllerWithEmptiedPageThroughBackground(providers: MutableList<SessionAwareProvider>): EmbeddedBlockContentController {
        val controller = controllerShowingPage(providers, hostActivity = { blockScreen })
        isAppInForeground = false
        controller.pause()
        providers.single().rendersNothing = true
        return controller
    }

    @Test
    fun `a new session's content parked over a page that rendered nothing in background keeps the block when the app comes back on another screen, and its return refreshes the page in place under the placeholder`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithEmptiedPageThroughBackground(providers)
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertTrue(blocksRegistry.droppedPlaces.isEmpty())
        assertTrue(controller.isLeftBehind)
        assertEquals(listOf(true), providers.single().withheldShows)
        assertEquals(listOf("main-screen-top" to SessionEpoch(1L)), blocksRegistry.givenBackShows)

        isAppInForeground = true
        controller.start()

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertTrue(controller.isPageCovered)
        assertEquals(1, providers.size)
        assertEquals(0, providers.single().releaseCount)
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        assertEquals(listOf(true, false), providers.single().withheldShows)
        assertEquals(listOf(content.inAppId to SessionEpoch(1L)), blocksRegistry.reservedShows)

        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)
        providers.single().render()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `another in-app's content parked over a page that rendered nothing in background keeps the block when the app comes back on another screen, and its return builds the new page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithEmptiedPageThroughBackground(providers)
        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer())

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertTrue(blocksRegistry.droppedPlaces.isEmpty())
        assertEquals(listOf(true), providers.single().withheldShows)

        isAppInForeground = true
        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(2, providers.size)
        assertEquals(1, providers.first().releaseCount)
        assertEquals(listOf("another-winner" to SessionEpoch(0L)), blocksRegistry.reservedShows)
    }

    @Test
    fun `a page that renders nothing in background after content was parked for its block keeps the block when the app comes back on another screen and withholds its show`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers, hostActivity = { blockScreen })
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        providers.single().rendersNothing = true

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertEquals(listOf(true), providers.single().withheldShows)
    }

    private fun controllerShowingPage(
        providers: MutableList<SessionAwareProvider>,
        hostActivity: () -> Activity? = { null },
    ): EmbeddedBlockContentController {
        val controller = sessionAwareController(providers, hostActivity = hostActivity)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        return controller
    }

    @Test
    fun `a page that renders nothing while its block is shown keeps the block until it leaves the screen`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)

        providers.single().rendersNothing = true

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)

        controller.pause()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
    }

    @Test
    fun `a page that renders content again after rendering nothing keeps its block when the block leaves the screen`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)
        providers.single().rendersNothing = true

        providers.single().rendersNothing = false
        controller.pause()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertFalse(EmbeddedBlockState.Empty in states)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a shown page that renders nothing after an operation's new-session data collapses its block at once`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), isByOperation = true))
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        providers.single().pushResult?.invoke(DataPushOutcome.CONFIRMED)

        providers.single().rendersNothing = true

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertFalse(controller.isPageCovered)
    }

    @Test
    fun `a page that renders nothing and then fails reports only the failure when its block leaves the screen`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)
        providers.single().rendersNothing = true

        providers.single().onStateChange?.invoke(internalError)
        controller.pause()

        assertEquals(internalError, states.last())
        assertFalse(EmbeddedBlockState.Empty in states)
    }

    @Test
    fun `a block whose page renders nothing is not kept for its screen`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)
        assertTrue(controller.isRetainable)

        providers.single().rendersNothing = true

        assertFalse(controller.isRetainable)
    }

    @Test
    fun `a block whose page rendered nothing in background is kept for its screen once content is parked for it`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithEmptiedPageThroughBackground(providers)
        assertFalse(controller.isRetainable)

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        assertTrue(controller.isRetainable)
        assertEquals(null, controller.heldOutcome)
    }

    @Test
    fun `a page that renders nothing keeps its block through the background, and the block collapses as soon as the app comes back on another screen`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers, hostActivity = { blockScreen })
        providers.single().rendersNothing = true
        isAppInForeground = false
        controller.pause()

        assertEquals(EmbeddedBlockState.Ready, states.last())

        controller.onAppResumedOn(otherScreen)

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
    }

    @Test
    fun `a page that rendered nothing while the app was in background keeps its block on the return to its own screen until the block leaves it`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers, hostActivity = { blockScreen })
        isAppInForeground = false
        controller.pause()
        providers.single().rendersNothing = true
        controller.onAppResumedOn(blockScreen)
        isAppInForeground = true

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)

        controller.pause()

        assertEquals(EmbeddedBlockState.Empty, states.last())
    }

    @Test
    fun `a page that renders nothing after its block left the screen collapses the block at once and gives its place up`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)
        controller.pause()

        providers.single().rendersNothing = true

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertEquals(listOf("main-screen-top"), blocksRegistry.droppedPlaces)
    }

    @Test
    fun `a page that renders nothing after its block left the screen keeps the block while content is parked for it, and the block's return refreshes the page in place`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerShowingPage(providers)
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)))

        providers.single().rendersNothing = true

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertTrue(blocksRegistry.droppedPlaces.isEmpty())
        assertEquals(listOf(true), providers.single().withheldShows)

        controller.start()

        assertEquals(1, providers.size)
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
        assertEquals(listOf(true, false), providers.single().withheldShows)
    }

    @Test
    fun `a data push that fails while the page renders nothing does not rebuild the page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        controllerShowingPage(providers)
        providers.single().rendersNothing = true
        val refreshedLayer = (content.layers.single() as Layer.WebViewLayer).copy(params = mapOf("items" to "[]"))
        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = listOf(refreshedLayer)), placeAnswer())

        providers.single().pushResult?.invoke(DataPushOutcome.REFUSED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, providers.size)
        assertEquals(EmbeddedBlockState.Ready, states.last())
    }

    @Test
    fun `a block that left the screen when the app came back on another one tells the registry so until it starts, and not once it leaves again`() {
        val controller = controller(hostActivity = { blockScreen })
        controller.start()
        val handle = blocksRegistry.lastHandle!!
        isAppInForeground = false
        controller.pause()
        assertFalse(handle.isLeftBehind)

        controller.onAppResumedOn(otherScreen)

        assertTrue(handle.isLeftBehind)
        assertFalse(handle.isPausedForBackground)

        isAppInForeground = true
        controller.start()
        controller.pause()

        assertFalse(handle.isLeftBehind)
    }

    private fun controllerLeftOnAppReturn(
        providers: MutableList<SessionAwareProvider>,
        rendersOnStart: Boolean = true,
        selectionTimes: MutableList<Milliseconds> = mutableListOf(),
    ): EmbeddedBlockContentController {
        val controller = sessionAwareController(
            providers,
            rendersOnStart = rendersOnStart,
            selectionTimes = selectionTimes,
            hostActivity = { blockScreen },
        )
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        isAppInForeground = false
        controller.pause()
        controller.onAppResumedOn(otherScreen)
        isAppInForeground = true
        return controller
    }

    @Test
    fun `a block the app's return left on another screen gives back the show reserved for the answer parked for it and reserves it again once it is back`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, hostActivity = { blockScreen })
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(0L)))

        controller.onAppResumedOn(otherScreen)
        isAppInForeground = true

        assertEquals(listOf("main-screen-top" to SessionEpoch(0L)), blocksRegistry.givenBackShows)
        assertTrue(blocksRegistry.reservedShows.isEmpty())

        controller.start()

        assertEquals(listOf("another-winner" to SessionEpoch(0L)), blocksRegistry.reservedShows)
    }

    @Test
    fun `a block back on its screen after the app came back on another one in the same session keeps its page`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerLeftOnAppReturn(providers)

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a block back on its screen after the app came back on another one drops an answer parked in the ended session and collapses on the new session's refusal`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, hostActivity = { blockScreen })
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        controller.onAppResumedOn(otherScreen)
        blocksRegistry.isReturnCheckPending = true
        isAppInForeground = true

        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer(sessionEpoch = SessionEpoch(1L)))
        controller.onReturnChecked()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, providers.single().releaseCount)
        assertTrue(providers.single().withheldShows.isEmpty())
    }

    @Test
    fun `a page still loading when the app came back on another screen is kept and takes the new session's data and selection time once it renders`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerLeftOnAppReturn(providers, rendersOnStart = false)
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))

        assertTrue(providers.single().sessionRefreshes.isEmpty())

        providers.single().render()

        assertEquals(listOf(Milliseconds(300L)), providers.single().sessionRefreshSelectionTimes)
        assertEquals(0, providers.single().releaseCount)
    }

    @Test
    fun `a feed back on its screen before the new session answers gives way to the new session's other page built with its selection time`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerLeftOnAppReturn(providers, selectionTimes = selectionTimes)
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))

        assertEquals(listOf(Milliseconds(0L), Milliseconds(300L)), selectionTimes)
        assertEquals(1, providers.first().releaseCount)
    }

    @Test
    fun `a page still loading when the app came back on another screen gives way to the new session's other page parked for it, built with the selection time it came with`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerLeftOnAppReturn(providers, rendersOnStart = false, selectionTimes = selectionTimes)
        blocksRegistry.lastHandle?.onContentResolved(
            content.copy(inAppId = "another-winner"),
            placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)).copy(isShowReserved = false),
        )
        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))

        controller.start()

        assertEquals(listOf(Milliseconds(0L), Milliseconds(300L)), selectionTimes)
    }

    @Test
    fun `a page still loading when the app came back on another screen has only the rest of its page budget on the block's return`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false, hostActivity = { blockScreen }, readyTimeout = Milliseconds(7_000L))
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        idleFor(Duration.ofMillis(6_500L))
        isAppInForeground = false
        controller.pause()
        controller.onAppResumedOn(otherScreen)
        isAppInForeground = true
        assertTrue(controller.isLeftBehind)

        controller.start()
        idleFor(Duration.ofMillis(400L))

        assertEquals(EmbeddedBlockState.Loading, states.last())

        idleFor(Duration.ofMillis(200L))

        assertTrue(states.last() is EmbeddedBlockState.Failed)
    }

    @Test
    fun `a new session's answer parked while the block was away refreshes the page with the selection time it came with`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))

        controller.start()

        assertEquals(listOf(Milliseconds(300L)), providers.single().sessionRefreshSelectionTimes)
    }

    @Test
    fun `a new session's answers parked one after another while the block is away keep the selection time of the first`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))
        blocksRegistry.lastHandle?.onConfigUnavailable(placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(20L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(5L)))

        controller.start()

        assertEquals(listOf(Milliseconds(300L)), providers.single().sessionRefreshSelectionTimes)
    }

    @Test
    fun `a new session's answer for another in-app parked after the first while the block is away builds its page with its own selection time`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, selectionTimes = selectionTimes)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))
        blocksRegistry.lastHandle?.onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(5L)))

        controller.start()

        assertEquals(listOf(Milliseconds(0L), Milliseconds(5L)), selectionTimes)
    }

    private fun controllerWithUnreservedContentParked(providers: MutableList<SessionAwareProvider>): EmbeddedBlockContentController {
        val controller = sessionAwareController(providers)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L)).copy(isShowReserved = false))
        return controller
    }

    @Test
    fun `content that reached a block away from the screen without a show reservation reserves it when the block returns`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithUnreservedContentParked(providers)
        assertTrue(blocksRegistry.reservedShows.isEmpty())

        controller.start()

        assertEquals(listOf(content.inAppId to SessionEpoch(1L)), blocksRegistry.reservedShows)
        assertEquals(listOf(SessionEpoch(1L)), providers.single().sessionRefreshes)
    }

    @Test
    fun `content that reached a block away from the screen without a show reservation collapses it before it shows when the show budgets are spent`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithUnreservedContentParked(providers)
        blocksRegistry.reservation = PlaceShowReservation.REFUSED
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Empty), states.drop(reportedBeforeReturn))
        assertEquals(1, providers.single().releaseCount)
        assertTrue(providers.single().sessionRefreshes.isEmpty())
    }

    @Test
    fun `content that reached a block away from the screen without a show reservation is dropped when its session ends before the reservation`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = controllerWithUnreservedContentParked(providers)
        blocksRegistry.reservation = PlaceShowReservation.STALE

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, providers.single().releaseCount)
        assertTrue(providers.single().sessionRefreshes.isEmpty())
    }

    @Test
    fun `a block paused while another screen of the app stays started has left the screen`() {
        val lifecycle = LifecycleManager(currentActivityName = null, currentIntent = null, isAppInBackground = false)
        lifecycle.onActivityStarted(blockScreen)
        lifecycle.onActivityResumed(blockScreen)
        lifecycle.onActivityStarted(otherScreen)
        LifecycleManager.instance = lifecycle
        try {
            val controller = EmbeddedBlockContentController(
                placeSystemName = "main-screen-top",
                providerFactory = { _, _ -> FakeProvider().also { createdProviders.add(it) } },
                blocksRegistry = { blocksRegistry },
                hostActivity = { blockScreen },
            ).apply { onStateChange = { state -> states.add(state) } }
            controller.start()
            blocksRegistry.pushContent("main-screen-top", content)
            blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

            lifecycle.onActivityPaused(blockScreen)
            controller.pause()

            assertEquals(EmbeddedBlockState.Empty, states.last())
            assertEquals(1, createdProviders.single().releaseCount)
        } finally {
            LifecycleManager.instance = null
        }
    }

    @Test
    fun `a winner without a page that reached a block away in background is held on its return`() {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        isAppInForeground = false
        controller.pause()
        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = emptyList()), placeAnswer())
        isAppInForeground = true

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)

        controller.pause()

        assertEquals(internalError, states.last())
        assertEquals(1, createdProviders.single().releaseCount)
    }

    private fun controllerAwayWithAnswerParked(
        isInBackground: Boolean = false,
        parkAnswer: EmbeddedBlockHandle.() -> Unit,
    ): EmbeddedBlockContentController {
        val controller = controller()
        controller.start()
        blocksRegistry.pushContent("main-screen-top", content)
        isAppInForeground = !isInBackground
        controller.pause()
        blocksRegistry.lastHandle?.parkAnswer()
        isAppInForeground = true
        blocksRegistry.isReturnCheckPending = true
        return controller
    }

    @Test
    fun `nothing to show parked while the block was away collapses it at once on a return before the session check of the app's return`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(null, placeAnswer()) }
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf<EmbeddedBlockState>(EmbeddedBlockState.Empty), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `an answer the SDK could not give parked while the block was away fails it at once on a return before the session check of the app's return`() {
        val controller = controllerAwayWithAnswerParked { onConfigUnavailable() }
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf(networkError), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `a winner without a page parked while the block was away fails it at once on a return before the session check of the app's return`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(layers = emptyList()), placeAnswer()) }
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf(internalError), states.drop(reportedBeforeReturn))
        assertEquals(1, createdProviders.single().releaseCount)
    }

    @Test
    fun `nothing to show parked through the background is held at once on a return before the session check of the app's return`() {
        val controller = controllerAwayWithAnswerParked(isInBackground = true) { onContentResolved(null, placeAnswer()) }

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(EmbeddedBlockState.Empty, controller.heldOutcome)
        assertEquals(0, createdProviders.single().releaseCount)
    }

    @Test
    fun `a block back before the session check of the app's return keeps the content parked for it until the check has run`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer()) }

        controller.start()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(1, createdProviders.size)

        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(2, createdProviders.size)
        assertEquals(1, createdProviders.first().releaseCount)
    }

    @Test
    fun `content that reaches a block waiting for the session check of the return takes the place of the content parked for it`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer()) }
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer())
        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
        assertEquals(1, createdProviders.size)
    }

    @Test
    fun `nothing to show that reaches a block waiting for the session check of the return is held at once and drops the content parked for it`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer()) }
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(null, placeAnswer())

        assertEquals(EmbeddedBlockState.Empty, controller.heldOutcome)

        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(1, createdProviders.size)

        controller.pause()

        assertEquals(EmbeddedBlockState.Empty, states.last())
        assertEquals(1, createdProviders.single().releaseCount)

        controller.start()

        assertEquals(EmbeddedBlockState.Loading, states.last())
        assertEquals(1, createdProviders.size)
    }

    @Test
    fun `an answer the SDK could not give that reaches a block waiting for the session check of the return is held at once and drops the content parked for it`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer()) }
        controller.start()

        blocksRegistry.lastHandle?.onConfigUnavailable()

        assertEquals(networkError, controller.heldOutcome)

        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(1, createdProviders.size)
    }

    @Test
    fun `a winner without a page that reaches a block waiting for the session check of the return is held at once and drops the content parked for it`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer()) }
        controller.start()

        blocksRegistry.lastHandle?.onContentResolved(content.copy(layers = emptyList()), placeAnswer())

        assertEquals(internalError, controller.heldOutcome)

        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(1, createdProviders.size)
    }

    @Test
    fun `content kept for the session check of the return is dropped when the check ends its session`() {
        val controller = controllerAwayWithAnswerParked { onContentResolved(content.copy(inAppId = "another-winner"), placeAnswer(sessionEpoch = SessionEpoch(0L))) }
        controller.start()

        blocksRegistry.endedSessions = setOf(SessionEpoch(0L))
        blocksRegistry.isReturnCheckPending = false
        controller.onReturnChecked()

        assertEquals(EmbeddedBlockState.Ready, states.last())
        assertEquals(0, createdProviders.single().releaseCount)
    }

    @Test
    fun `a new session's refresh due while the page loads keeps the selection time of the session's first answer`() {
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, rendersOnStart = false)
        controller.start()
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(0L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)))
        blocksRegistry.lastHandle?.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(20L)))

        providers.single().render()

        assertEquals(listOf(Milliseconds(300L)), providers.single().sessionRefreshSelectionTimes)
    }

    @Test
    fun `an answer the SDK could not give to a block paused before any answer fails it on its return and asks afresh`() {
        val tracker = mockk<InAppFailureTracker>(relaxed = true)
        val controller = controller(tracker = tracker)
        controller.start()
        controller.pause()

        blocksRegistry.lastHandle?.onConfigUnavailable()

        assertEquals(EmbeddedBlockState.Loading, states.last())
        verify(exactly = 1) {
            tracker.sendPlaceWaitBudgetExceeded(PlaceKey.of("main-screen-top"), any(), WaitBudgetPhase.CONFIG_MISSING)
        }
        val reportedBeforeReturn = states.size

        controller.start()

        assertEquals(listOf(networkError), states.drop(reportedBeforeReturn))
        assertEquals(listOf("main-screen-top", "main-screen-top"), blocksRegistry.appearedPlaces)
    }

    @Test
    fun `a new session leaves behind a block that left its screen with its page until the block comes back`() {
        val controller = controller()
        controller.start()
        controller.onContentResolved(content, placeAnswer())
        controller.pause()

        controller.onSessionRenewed()

        assertTrue(controller.isLeftBehind)
        assertFalse(controller.isPausedForBackground)

        controller.start()
        controller.pause()

        assertFalse(controller.isLeftBehind)
    }

    @Test
    fun `a new session leaves behind a block that left its screen while waiting for its first answer`() {
        val controller = controller()
        controller.start()
        controller.pause()

        controller.onSessionRenewed()

        assertTrue(controller.isLeftBehind)
    }

    @Test
    fun `a new session leaves behind no block on screen, away in background or collapsed`() {
        val onScreen = controller()
        onScreen.start()
        onScreen.onContentResolved(content, placeAnswer())
        val inBackground = controller()
        inBackground.start()
        inBackground.onContentResolved(content, placeAnswer())
        isAppInForeground = false
        inBackground.pause()
        isAppInForeground = true
        val collapsed = controller()
        collapsed.start()
        collapsed.onContentResolved(null, placeAnswer())
        collapsed.pause()

        listOf(onScreen, inBackground, collapsed).forEach { block -> block.onSessionRenewed() }
        onScreen.pause()

        assertFalse(onScreen.isLeftBehind)
        assertFalse(inBackground.isLeftBehind)
        assertFalse(collapsed.isLeftBehind)
    }

    @Test
    fun `a new session leaves behind no collapsed block whose only parked answer is nothing to show`() {
        val controller = controller()
        controller.start()
        controller.onContentResolved(null, placeAnswer())
        controller.pause()
        controller.onContentResolved(null, placeAnswer())

        controller.onSessionRenewed()

        assertFalse(controller.isHoldingContent)
        assertFalse(controller.isLeftBehind)
    }

    @Test
    fun `a block that left its screen waiting for its first answer builds the page a new session parked for it with the selection time it came with and reserves its show on its return`() {
        val selectionTimes = mutableListOf<Milliseconds>()
        val providers = mutableListOf<SessionAwareProvider>()
        val controller = sessionAwareController(providers, selectionTimes = selectionTimes)
        controller.start()
        controller.pause()
        controller.onSessionRenewed()
        controller.onContentResolved(content, placeAnswer(sessionEpoch = SessionEpoch(1L), selectionTime = Milliseconds(300L)).copy(isShowReserved = false))
        assertTrue(blocksRegistry.reservedShows.isEmpty())

        controller.start()

        assertEquals(listOf(Milliseconds(300L)), selectionTimes)
        assertEquals(listOf(content.inAppId to SessionEpoch(1L)), blocksRegistry.reservedShows)
    }
}
