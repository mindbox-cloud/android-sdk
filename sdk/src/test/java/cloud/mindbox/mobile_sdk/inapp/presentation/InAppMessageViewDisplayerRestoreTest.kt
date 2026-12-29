package cloud.mindbox.mobile_sdk.inapp.presentation

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.R
import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.InAppActionCallbacks
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.InAppFailureTracker
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppType
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppTypeWrapper
import cloud.mindbox.mobile_sdk.inapp.domain.models.OnInAppClick
import cloud.mindbox.mobile_sdk.inapp.domain.models.OnInAppDismiss
import cloud.mindbox.mobile_sdk.inapp.domain.models.OnInAppNotShown
import cloud.mindbox.mobile_sdk.inapp.domain.models.OnInAppShown
import cloud.mindbox.mobile_sdk.inapp.presentation.view.InAppViewHolder
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.utils.PausableStopwatch
import com.google.gson.Gson
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
internal class InAppMessageViewDisplayerRestoreTest {

    private lateinit var displayer: InAppMessageViewDisplayerImpl
    private lateinit var failureTracker: InAppFailureTracker

    private class CountingCallbacks : InAppActionCallbacks {
        var shown = 0
        var notShown = 0
        override val onInAppClick = OnInAppClick {}
        override val onInAppShown = OnInAppShown { shown++ }
        override val onInAppDismiss = OnInAppDismiss {}
        override val onInAppNotShown = OnInAppNotShown { notShown++ }
    }

    @Before
    fun setUp() {
        mockkObject(MindboxDI)
        failureTracker = mockk(relaxed = true)
        every { MindboxDI.appModule } returns mockk(relaxed = true) {
            every { gson } returns Gson()
            every { inAppFailureTracker } returns failureTracker
        }
        displayer = InAppMessageViewDisplayerImpl(mockk())
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun field(name: String): Any? =
        InAppMessageViewDisplayerImpl::class.java.getDeclaredField(name)
            .apply { isAccessible = true }
            .get(displayer)

    private fun setField(name: String, value: Any?) {
        InAppMessageViewDisplayerImpl::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(displayer, value)
        }
    }

    private fun currentHolder(): InAppViewHolder<*>? = field("currentHolder") as InAppViewHolder<*>?

    @Suppress("UNCHECKED_CAST")
    private fun queue(): List<InAppTypeWrapper<*>> = field("inAppQueue") as List<InAppTypeWrapper<*>>

    private fun activityWithRoot(
        root: FrameLayout = FrameLayout(ApplicationProvider.getApplicationContext<Application>()),
    ): Activity {
        return mockk(relaxed = true) {
            every { isFinishing } returns false
            every { window } returns mockk { every { decorView } returns root }
        }
    }

    private fun activityWithoutWindow(): Activity = mockk(relaxed = true) {
        every { isFinishing } returns false
        every { window } returns null
    }

    private fun pausedModal(callbacks: InAppActionCallbacks, inAppId: String = "paused-id"): InAppViewHolder<*> =
        mockk(relaxed = true) {
            every { canReuseOnRestore(any()) } returns false
            every { wrapper } returns InAppTypeWrapper(
                inAppType = InAppStub.getModalWindow().copy(inAppId = inAppId),
                inAppActionCallbacks = callbacks,
                renderTime = stubRenderTime(),
            )
        }

    @Test
    fun `the restored holder is built from the original wrapper and keeps its callbacks for a show the original never fired`() {
        val callbacks = CountingCallbacks()
        setField("pausedHolder", pausedModal(callbacks))

        displayer.onResumeCurrentActivity(activityWithRoot(), { true }) {}

        val restored = currentHolder()
        assertNotNull(restored)
        assertSame(callbacks, restored!!.wrapper.inAppActionCallbacks)
        assertNull(field("pausedHolder"))
    }

    @Test
    fun `a paused overlay keeps the screen taken`() {
        assertFalse(displayer.isInAppActive())

        setField("pausedHolder", pausedModal(CountingCallbacks()))

        assertTrue(displayer.isInAppActive())
    }

    @Test
    fun `restoring the paused overlay tells every queued candidate it will not be shown`() {
        val queued = CountingCallbacks()
        displayer.tryShowInAppMessage(InAppStub.getModalWindow().copy(inAppId = "queued-id"), queued, stubRenderTime(), null)
        assertEquals(1, queue().size)
        setField("pausedHolder", pausedModal(CountingCallbacks()))

        displayer.onResumeCurrentActivity(activityWithRoot(), { true }) {}

        assertEquals(1, queued.notShown)
        assertTrue(queue().isEmpty())
        assertNotNull(currentHolder())
    }

    private fun swipeAway(root: FrameLayout) {
        val layout = root.findViewById<View>(R.id.inapp_layout)
        listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to 500f, MotionEvent.ACTION_UP to 500f)
            .forEach { (action, y) ->
                val event = MotionEvent.obtain(0L, 0L, action, 0f, y, 0)
                layout.dispatchTouchEvent(event)
                event.recycle()
            }
    }

    @Test
    fun `a snackbar swiped away right before a pause is gone once its slide-out ends after the resume`() {
        val root = FrameLayout(ApplicationProvider.getApplicationContext<Application>())
        val activity = activityWithRoot(root)
        setField("currentActivity", activity)
        displayer.tryShowInAppMessage(InAppStub.getSnackbar().copy(inAppId = "snackbar-id"), CountingCallbacks(), stubRenderTime(), null)

        swipeAway(root)
        displayer.onPauseCurrentActivity(activity)
        displayer.onResumeCurrentActivity(activityWithRoot(), { true }) {}
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertNull(currentHolder())
        assertFalse(displayer.isInAppActive())
    }

    @Test
    fun `a candidate with no root to draw into is closed and does not block the next one`() {
        val first = CountingCallbacks()
        setField("currentActivity", activityWithoutWindow())

        displayer.tryShowInAppMessage(InAppStub.getModalWindow().copy(inAppId = "first-id"), first, stubRenderTime(), null)

        assertEquals(1, first.notShown)
        assertNull(currentHolder())
        assertFalse(displayer.isInAppActive())

        setField("currentActivity", activityWithRoot())
        displayer.tryShowInAppMessage(InAppStub.getModalWindow().copy(inAppId = "second-id"), CountingCallbacks(), stubRenderTime(), null)

        assertEquals("second-id", currentHolder()?.wrapper?.inAppType?.inAppId)
    }

    private var clock = 0L

    private fun showOn(activity: Activity, inAppType: InAppType = InAppStub.getModalWindow()): PausableStopwatch {
        val renderTime = stubRenderTime { clock }
        displayer.onResumeCurrentActivity(activity, { true }) {}
        displayer.tryShowInAppMessage(inAppType, CountingCallbacks(), renderTime, null)
        clock += 1_000L
        return renderTime
    }

    @Test
    fun `the render time stands still while the app is in the background`() {
        val activity = activityWithRoot()
        val renderTime = showOn(activity)

        displayer.onPauseCurrentActivity(activity)
        displayer.onStopCurrentActivity(activity)
        clock += 15_000L
        displayer.onResumeCurrentActivity(activity, { true }) {}
        clock += 500L

        assertEquals(1_500L, renderTime.elapsed.interval)
    }

    @Test
    fun `the render time keeps running under a dialog that only pauses the screen`() {
        val activity = activityWithRoot()
        val renderTime = showOn(activity)

        displayer.onPauseCurrentActivity(activity)
        clock += 3_000L
        displayer.onResumeCurrentActivity(activity, { true }) {}
        clock += 500L

        assertEquals(4_500L, renderTime.elapsed.interval)
    }

    @Test
    fun `the render time keeps running when the in-app moves to the next screen`() {
        val first = activityWithRoot()
        val renderTime = showOn(first)

        displayer.onPauseCurrentActivity(first)
        displayer.onResumeCurrentActivity(activityWithRoot(), { true }) {}
        displayer.onStopCurrentActivity(first)
        clock += 500L

        assertEquals(1_500L, renderTime.elapsed.interval)
    }

    @Test
    fun `a late stop of the previous screen does not stop the render time under a dialog on the next one`() {
        val first = activityWithRoot()
        val second = activityWithRoot()
        val renderTime = showOn(first)

        displayer.onPauseCurrentActivity(first)
        displayer.onResumeCurrentActivity(second, { true }) {}
        displayer.onPauseCurrentActivity(second)
        displayer.onStopCurrentActivity(first)
        clock += 3_000L
        displayer.onResumeCurrentActivity(second, { true }) {}
        clock += 500L

        assertEquals(4_500L, renderTime.elapsed.interval)
    }

    @Test
    fun `the render time stands still when the app leaves from the screen the in-app has moved to`() {
        val first = activityWithRoot()
        val second = activityWithRoot()
        val renderTime = showOn(first)

        displayer.onPauseCurrentActivity(first)
        displayer.onResumeCurrentActivity(second, { true }) {}
        displayer.onPauseCurrentActivity(second)
        displayer.onStopCurrentActivity(first)
        displayer.onStopCurrentActivity(second)
        clock += 15_000L
        displayer.onResumeCurrentActivity(second, { true }) {}
        clock += 500L

        assertEquals(1_500L, renderTime.elapsed.interval)
    }
}
