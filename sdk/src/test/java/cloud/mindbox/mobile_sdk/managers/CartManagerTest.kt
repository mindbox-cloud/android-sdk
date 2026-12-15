package cloud.mindbox.mobile_sdk.managers

import android.util.Log
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.MobileConfigRepository
import cloud.mindbox.mobile_sdk.inapp.domain.models.OperationName
import cloud.mindbox.mobile_sdk.inapp.domain.models.OperationSystemName
import cloud.mindbox.mobile_sdk.inapp.presentation.view.MindboxWebPage
import cloud.mindbox.mobile_sdk.inapp.presentation.view.MindboxWebPageRegistry
import cloud.mindbox.mobile_sdk.inapp.presentation.view.WebViewAction
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.repository.MindboxPreferences
import cloud.mindbox.mobile_sdk.utils.mockLogger
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

internal class CartManagerTest {

    private companion object {
        const val CART_OPERATION = "MobileApp.SetCart"
        const val TWO_LINES = """[{"product":{"ids":{"website":"SKU-1"}},"count":2,"pricePerItem":1500},""" +
            """{"product":{"ids":{"website":"SKU-2"}},"count":1,"priceOfLine":990}]"""
        const val ONE_LINE = """[{"product":{"ids":{"website":"SKU-3"}},"count":1,"priceOfLine":12990}]"""
    }

    private class RecordingPage : MindboxWebPage {
        val received = mutableListOf<Pair<WebViewAction, String>>()

        override fun push(action: WebViewAction, payload: String) {
            received.add(action to payload)
        }
    }

    private class HeldDispatcher : CoroutineDispatcher() {
        val tasks = mutableListOf<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.add(block)
        }
    }

    private val configRepository: MobileConfigRepository = mockk()
    private val registry = MindboxWebPageRegistry()
    private val page = RecordingPage()
    private var storedCart: String? = null

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.isLoggable(any(), any()) } returns true
        mockLogger()
        mockkObject(MindboxPreferences)
        every { MindboxPreferences.cart = any() } answers { storedCart = firstArg() }
        every { configRepository.hasConfig() } returns true
        coEvery { configRepository.getOperations() } returns cartOperation(CART_OPERATION)
        registry.register(page)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `stores productList and sends it to open pages when the name matches ignoring case`() = runTest {
        val manager = createManager()

        manager.onOperation("mobileapp.SETCART") { """{"productList":$TWO_LINES,"customer":{"ids":{"id":"1"}}}""" }
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":$TWO_LINES}"""), page.received)
    }

    @Test
    fun `the same productList sent again is sent to pages again`() = runTest {
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()

        assertEquals(ONE_LINE, storedCart)
        assertEquals(2, page.received.size)
    }

    @Test
    fun `null fields are dropped the same way in the stored cart and in the message`() = runTest {
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":[{"count":1,"pricePerItem":null,"priceOfLine":990}]}""" }
        advanceUntilIdle()

        assertEquals("""[{"count":1,"priceOfLine":990}]""", storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":[{"count":1,"priceOfLine":990}]}"""), page.received)
    }

    @Test
    fun `cart returns the stored array and an empty one when nothing valid is stored`() {
        val manager = CartManager(configRepository, registry, Gson()) { error("not used") }
        every { MindboxPreferences.cart } returns TWO_LINES
        assertEquals(JsonParser.parseString(TWO_LINES), manager.cart())

        listOf("", "{}", "not json").forEach { stored ->
            every { MindboxPreferences.cart } returns stored
            assertEquals("stored '$stored'", JsonArray(), manager.cart())
        }
    }

    @Test
    fun `empty productList clears the cart`() = runTest {
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":[]}""" }
        advanceUntilIdle()

        assertEquals("[]", storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":[]}"""), page.received)
    }

    @Test
    fun `other operations do not change the cart even with productList`() = runTest {
        val manager = createManager()

        manager.onOperation("MobileApp.ViewProduct") { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        assertNull(storedCart)
        assertEquals(emptyList<Pair<WebViewAction, String>>(), page.received)
    }

    @Test
    fun `set cart bodies without an array productList do not change the cart and each logs a warning`() = runTest {
        val manager = createManager()
        val bodies = listOf(
            "",
            "{}",
            """{"products":[]}""",
            """{"productList":null}""",
            """{"productList":{"product":{}}}""",
            """{"productList":"[]"}""",
            """["productList"]""",
            """{"productList":[""",
        )

        bodies.forEach { body -> manager.onOperation(CART_OPERATION) { body } }
        advanceUntilIdle()

        assertNull(storedCart)
        assertEquals(emptyList<Pair<WebViewAction, String>>(), page.received)
        verify(exactly = bodies.size) { MindboxLoggerImpl.w(any(), match { it.contains("no productList array") }) }
    }

    @Test
    fun `other operations without productList log no warning`() = runTest {
        val manager = createManager()

        manager.onOperation("MobileApp.ViewProduct") { """{"viewProduct":{}}""" }
        advanceUntilIdle()

        verify(exactly = 0) { MindboxLoggerImpl.w(any(), any()) }
    }

    @Test
    fun `clear empties the stored cart`() = runTest {
        val manager = createManager()
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        manager.clear()

        assertEquals("", storedCart)
    }

    @Test
    fun `a call that had not run yet when the cart was cleared is not stored`() {
        val held = HeldDispatcher()
        val manager = CartManager(configRepository, registry, Gson()) { CoroutineScope(held) }
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }

        manager.clear()
        held.tasks.single().run()

        assertEquals("", storedCart)
        assertEquals(emptyList<Pair<WebViewAction, String>>(), page.received)
    }

    @Test
    fun `a call made after the cart was cleared is stored`() = runTest {
        val manager = createManager()
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()
        manager.clear()

        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()

        assertEquals(ONE_LINE, storedCart)
    }

    @Test
    fun `a call kept before the config is not stored after the cart was cleared`() = runTest {
        val config = noConfigYet()
        val manager = createManager()
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        manager.clear()
        config.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertEquals("", storedCart)
        assertEquals(emptyList<Pair<WebViewAction, String>>(), page.received)
    }

    @Test
    fun `nothing is stored when the config names no set cart operation`() = runTest {
        coEvery { configRepository.getOperations() } returns emptyMap()
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        assertNull(storedCart)
        assertEquals(emptyList<Pair<WebViewAction, String>>(), page.received)
    }

    @Test
    fun `the later call wins when the earlier one runs last`() {
        val held = HeldDispatcher()
        val manager = CartManager(configRepository, registry, Gson()) { CoroutineScope(held) }

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        held.tasks[1].run()
        held.tasks[0].run()

        assertEquals(ONE_LINE, storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":$ONE_LINE}"""), page.received)
    }

    @Test
    fun `a later call that is not the cart does not block an earlier cart call`() = runTest {
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        manager.onOperation("MobileApp.ViewProduct") { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
    }

    @Test
    fun `the body of another operation is not read when the config is there`() = runTest {
        val manager = createManager()
        var reads = 0

        manager.onOperation("MobileApp.ViewProduct") {
            reads++
            """{"productList":$TWO_LINES}"""
        }
        advanceUntilIdle()

        assertEquals(0, reads)
    }

    @Test
    fun `a set cart body that fails to be read does not change the cart and logs a warning`() = runTest {
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { error("body") }
        advanceUntilIdle()

        assertNull(storedCart)
        verify(exactly = 1) { MindboxLoggerImpl.w(any(), match { it.contains("no productList array") }) }
    }

    @Test
    fun `the config is asked only when the queued call runs`() {
        val held = HeldDispatcher()
        val manager = CartManager(configRepository, registry, Gson()) { CoroutineScope(held) }

        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        verify(exactly = 0) { configRepository.hasConfig() }

        held.tasks.single().run()
        verify(exactly = 1) { configRepository.hasConfig() }
    }

    @Test
    fun `a call made before the config of the session is stored once the config arrives`() = runTest {
        val config = noConfigYet()
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()
        assertNull(storedCart)

        config.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":$TWO_LINES}"""), page.received)
    }

    @Test
    fun `of the calls made before the config the last one is stored even when it is kept first`() {
        every { configRepository.hasConfig() } returns false
        val held = HeldDispatcher()
        val manager = CartManager(configRepository, registry, Gson()) { CoroutineScope(held) }

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        manager.onOperation("mobileapp.setcart") { """{"productList":$ONE_LINE}""" }
        held.tasks[1].run()
        held.tasks[0].run()
        held.tasks[2].run()

        assertEquals(ONE_LINE, storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":$ONE_LINE}"""), page.received)
    }

    @Test
    fun `a call kept while an earlier kept call is being stored is stored too`() {
        every { configRepository.hasConfig() } returns false
        val held = HeldDispatcher()
        val manager = CartManager(configRepository, registry, Gson()) { CoroutineScope(held) }
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        held.tasks[0].run()
        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        var laterCallRan = false
        every { MindboxPreferences.cart = any() } answers {
            storedCart = firstArg()
            if (!laterCallRan) {
                laterCallRan = true
                held.tasks[2].run()
            }
        }

        held.tasks[1].run()
        held.tasks.drop(3).forEach { task -> task.run() }

        assertEquals(ONE_LINE, storedCart)
    }

    @Test
    fun `another operation with a productList made before the config does not replace the cart call`() = runTest {
        val config = noConfigYet()
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        manager.onOperation("MobileApp.SetWishList") { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()
        config.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
    }

    @Test
    fun `calls made before the config are forgotten when the config names another operation`() = runTest {
        val firstConfig = noConfigYet()
        val manager = createManager()
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()
        firstConfig.complete(cartOperation("MobileApp.SetBasket"))
        advanceUntilIdle()

        val nextConfig = noConfigYet()
        manager.onOperation("MobileApp.SetWishList") { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()
        nextConfig.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertNull(storedCart)
        assertEquals(emptyList<Pair<WebViewAction, String>>(), page.received)
    }

    @Test
    fun `a call kept before the config is stored only once`() = runTest {
        val firstConfig = noConfigYet()
        val manager = createManager()
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()
        firstConfig.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        val nextConfig = noConfigYet()
        manager.onOperation("MobileApp.SetWishList") { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()
        nextConfig.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":$TWO_LINES}"""), page.received)
    }

    @Test
    fun `calls made before the config wait for it together`() = runTest {
        val config = noConfigYet()
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        manager.onOperation("MobileApp.SetWishList") { """{"productList":$ONE_LINE}""" }
        manager.onOperation("MobileApp.ViewProduct") { """{"viewProduct":{}}""" }
        advanceUntilIdle()

        coVerify(exactly = 1) { configRepository.getOperations() }
        config.complete(emptyMap())
    }

    @Test
    fun `a call kept before the config does not replace a later call that was stored at once`() = runTest {
        val config = CompletableDeferred<Map<OperationName, OperationSystemName>>()
        var asked = 0
        every { configRepository.hasConfig() } returns false
        coEvery { configRepository.getOperations() } coAnswers { if (asked++ == 0) config.await() else cartOperation(CART_OPERATION) }
        val manager = createManager()
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        every { configRepository.hasConfig() } returns true
        manager.onOperation(CART_OPERATION) { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()
        config.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertEquals(ONE_LINE, storedCart)
        assertEquals(listOf(WebViewAction.CART_CHANGED to """{"cart":$ONE_LINE}"""), page.received)
    }

    @Test
    fun `a call that found no config is stored when the config is there by the time the call is kept`() = runTest {
        every { configRepository.hasConfig() } returns false
        val manager = createManager()

        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
    }

    @Test
    fun `a call kept before a cancelled wait is stored when a later call waits again`() = runTest {
        val config = noConfigYet()
        val cancelled = CoroutineScope(StandardTestDispatcher(testScheduler))
        var current: CoroutineScope = cancelled
        val manager = CartManager(configRepository, registry, Gson()) { current }
        manager.onOperation(CART_OPERATION) { """{"productList":$TWO_LINES}""" }
        advanceUntilIdle()

        cancelled.cancel()
        current = this
        manager.onOperation("MobileApp.SetWishList") { """{"productList":$ONE_LINE}""" }
        advanceUntilIdle()
        config.complete(cartOperation(CART_OPERATION))
        advanceUntilIdle()

        assertEquals(TWO_LINES, storedCart)
    }

    private fun noConfigYet(): CompletableDeferred<Map<OperationName, OperationSystemName>> {
        val config = CompletableDeferred<Map<OperationName, OperationSystemName>>()
        every { configRepository.hasConfig() } returns false
        coEvery { configRepository.getOperations() } coAnswers { config.await() }
        return config
    }

    private fun TestScope.createManager() = CartManager(configRepository, registry, Gson()) { this }

    private fun cartOperation(name: String) = mapOf(OperationName.SET_CART to OperationSystemName(name.lowercase()))
}
