package cloud.mindbox.mobile_sdk

import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.di.modules.AppModule
import cloud.mindbox.mobile_sdk.di.resetMindboxDI
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppCallback
import cloud.mindbox.mobile_sdk.inapp.presentation.InAppMessageManager
import cloud.mindbox.mobile_sdk.utils.setMindboxScope
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Test

class MindboxInAppCallbackTest {

    private val inAppMessageManager = mockk<InAppMessageManager>(relaxed = true)
    private val appModule = mockk<AppModule>(relaxed = true) {
        every { inAppMessageManager } returns this@MindboxInAppCallbackTest.inAppMessageManager
    }
    private val callback = mockk<InAppCallback>(relaxed = true)
    private val originalScope = Mindbox.mindboxScope
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun setUp() {
        resetMindboxDI()
        setMindboxScope(testScope)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        setMindboxScope(originalScope)
        resetMindboxDI()
    }

    @Test
    fun `registerInAppCallback does not throw when SDK is never initialized`() {
        Mindbox.registerInAppCallback(callback)

        verify(exactly = 0) { inAppMessageManager.registerInAppCallback(any()) }
    }

    @Test
    fun `unregisterInAppCallback does not throw when SDK is never initialized`() {
        Mindbox.unregisterInAppCallback()

        verify(exactly = 0) { inAppMessageManager.unregisterInAppCallback() }
    }

    @Test
    fun `callback registered after SDK initialization is passed to in-app manager`() {
        MindboxDI.install(appModule)

        Mindbox.registerInAppCallback(callback)

        verify(exactly = 1) { inAppMessageManager.registerInAppCallback(callback) }
    }

    @Test
    fun `callback unregistered after SDK initialization is removed from in-app manager`() {
        MindboxDI.install(appModule)

        Mindbox.unregisterInAppCallback()

        verify(exactly = 1) { inAppMessageManager.unregisterInAppCallback() }
    }

    @Test
    fun `callback registered before SDK initialization is applied once SDK is initialized`() {
        Mindbox.registerInAppCallback(callback)
        verify(exactly = 0) { inAppMessageManager.registerInAppCallback(any()) }

        MindboxDI.install(appModule)

        verify { inAppMessageManager.registerInAppCallback(callback) }
        verify(exactly = 0) { inAppMessageManager.unregisterInAppCallback() }
    }

    @Test
    fun `only the last callback registered before SDK initialization is applied`() {
        val replaced = mockk<InAppCallback>(relaxed = true)
        Mindbox.registerInAppCallback(replaced)
        Mindbox.registerInAppCallback(callback)

        MindboxDI.install(appModule)

        verify(exactly = 0) { inAppMessageManager.registerInAppCallback(replaced) }
        verify { inAppMessageManager.registerInAppCallback(callback) }
    }

    @Test
    fun `callback unregistered before SDK initialization is not applied`() {
        Mindbox.registerInAppCallback(callback)
        Mindbox.unregisterInAppCallback()

        MindboxDI.install(appModule)

        verify(exactly = 0) { inAppMessageManager.registerInAppCallback(any()) }
    }

    @Test
    fun `register then unregister after SDK initialization ends with default behavior`() {
        MindboxDI.install(appModule)

        Mindbox.registerInAppCallback(callback)
        Mindbox.unregisterInAppCallback()

        verifyOrder {
            inAppMessageManager.registerInAppCallback(callback)
            inAppMessageManager.unregisterInAppCallback()
        }
    }
}
