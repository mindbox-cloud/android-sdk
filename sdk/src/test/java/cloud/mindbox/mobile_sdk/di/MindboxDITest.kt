package cloud.mindbox.mobile_sdk.di

import cloud.mindbox.mobile_sdk.di.modules.AppModule
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal fun resetMindboxDI() {
    MindboxDI::class.java.getDeclaredField("deferredActions").apply {
        isAccessible = true
        (get(MindboxDI) as MutableMap<*, *>).clear()
    }
    MindboxDI::class.java.getDeclaredField("appModule").apply {
        isAccessible = true
        set(MindboxDI, null)
    }
}

class MindboxDITest {

    private val appModule = mockk<AppModule>(relaxed = true)
    private val executed = mutableListOf<String>()

    @Before
    fun setUp() = resetMindboxDI()

    @After
    fun tearDown() = resetMindboxDI()

    @Test
    fun `action runs immediately when DI is initialized`() {
        MindboxDI.install(appModule)
        var receiver: AppModule? = null

        MindboxDI.runWhenInitialized("first") { receiver = this }

        assertSame(appModule, receiver)
    }

    @Test
    fun `action is not run while DI is not initialized`() {
        MindboxDI.runWhenInitialized("first") { executed += "first" }

        assertTrue(executed.isEmpty())
    }

    @Test
    fun `deferred action runs once DI is initialized`() {
        var receiver: AppModule? = null
        MindboxDI.runWhenInitialized("first") { receiver = this }

        MindboxDI.install(appModule)

        assertSame(appModule, receiver)
    }

    @Test
    fun `deferred action runs only once`() {
        MindboxDI.runWhenInitialized("first") { executed += "first" }

        MindboxDI.install(appModule)
        MindboxDI.install(appModule)

        assertEquals(listOf("first"), executed)
    }

    @Test
    fun `second install keeps the first module`() {
        MindboxDI.install(appModule)

        MindboxDI.install(mockk(relaxed = true))

        assertSame(appModule, MindboxDI.appModule)
    }

    @Test
    fun `later action with the same key replaces the deferred one`() {
        MindboxDI.runWhenInitialized("first") { executed += "old" }
        MindboxDI.runWhenInitialized("first") { executed += "new" }

        MindboxDI.install(appModule)

        assertEquals(listOf("new"), executed)
    }

    @Test
    fun `deferred actions with different keys run in the order of the latest calls`() {
        MindboxDI.runWhenInitialized("first") { executed += "first old" }
        MindboxDI.runWhenInitialized("second") { executed += "second" }
        MindboxDI.runWhenInitialized("first") { executed += "first new" }

        MindboxDI.install(appModule)

        assertEquals(listOf("second", "first new"), executed)
    }

    @Test
    fun `failed deferred action does not break initialization and other actions`() {
        MindboxDI.runWhenInitialized("first") { error("boom") }
        MindboxDI.runWhenInitialized("second") { executed += "second" }

        MindboxDI.install(appModule)

        assertTrue(MindboxDI.isInitialized())
        assertEquals(listOf("second"), executed)
    }
}
