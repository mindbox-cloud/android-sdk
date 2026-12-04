package cloud.mindbox.mobile_sdk.di

import cloud.mindbox.mobile_sdk.InitializeLock
import cloud.mindbox.mobile_sdk.di.modules.AppModule
import io.mockk.mockk
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal fun resetMindboxDI() {
    InitializeLock.reset(InitializeLock.State.DI)
    MindboxDI::class.java.getDeclaredField("appModule").apply {
        isAccessible = true
        set(MindboxDI, null)
    }
}

class MindboxDITest {

    private val appModule = mockk<AppModule>(relaxed = true)

    @Before
    fun setUp() = resetMindboxDI()

    @After
    fun tearDown() = resetMindboxDI()

    @Test
    fun `install completes DI state`() = runTest {
        val job = launch { InitializeLock.await(InitializeLock.State.DI) }
        testScheduler.advanceUntilIdle()
        assertTrue(job.isActive)

        MindboxDI.install(appModule)
        testScheduler.advanceUntilIdle()

        assertTrue(job.isCompleted)
    }

    @Test
    fun `second install keeps the first module`() {
        MindboxDI.install(appModule)

        MindboxDI.install(mockk(relaxed = true))

        assertSame(appModule, MindboxDI.appModule)
    }
}
