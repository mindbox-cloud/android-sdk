package cloud.mindbox.mobile_sdk.di

import android.app.Application
import cloud.mindbox.mobile_sdk.di.modules.AppModule
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private fun deferredActions(): MutableMap<*, *> =
    MindboxDI::class.java.getDeclaredField("deferredActions").run {
        isAccessible = true
        get(MindboxDI) as MutableMap<*, *>
    }

internal fun resetMindboxDI() {
    deferredActions().clear()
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
    fun `deferred action runs once DI is initialized by init`() {
        val application = mockk<Application>(relaxed = true) {
            every { applicationContext } returns this
        }
        var receiver: AppModule? = null
        MindboxDI.runWhenInitialized("first") { receiver = this }

        MindboxDI.init(application)

        assertTrue(MindboxDI.isInitialized())
        assertSame(MindboxDI.appModule, receiver)
    }

    @Test
    fun `deferred action runs when DI is already initialized`() {
        var isInitializedInsideAction = false
        MindboxDI.runWhenInitialized("first") { isInitializedInsideAction = MindboxDI.isInitialized() }

        MindboxDI.install(appModule)

        assertTrue(isInitializedInsideAction)
    }

    @Test
    fun `deferred actions are released once DI is initialized`() {
        MindboxDI.runWhenInitialized("first") { executed += "first" }
        MindboxDI.runWhenInitialized("second") { executed += "second" }

        MindboxDI.install(appModule)

        assertTrue(deferredActions().isEmpty())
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
