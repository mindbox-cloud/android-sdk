package cloud.mindbox.mobile_sdk

import android.app.Application
import android.content.Context
import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.inapp.presentation.view.MindboxWebViewOperationSender
import cloud.mindbox.mobile_sdk.managers.CartManager
import cloud.mindbox.mobile_sdk.managers.MindboxEventManager
import cloud.mindbox.mobile_sdk.models.operation.request.OperationBodyRequestBase
import cloud.mindbox.mobile_sdk.utils.mockLogger
import cloud.mindbox.mobile_sdk.utils.setMindboxScope
import com.google.gson.annotations.SerializedName
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class MindboxCartInterceptionTest {

    private companion object {
        const val WAIT_MS = 10_000L
        const val CART_OPERATION = "MobileApp.SetCart"
    }

    private val context: Context = mockk(relaxed = true)
    private val application: Application = mockk(relaxed = true)
    private val cartManager: CartManager = mockk(relaxed = true)
    private val originalMindboxScope = Mindbox.mindboxScope
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun setUp() {
        mockLogger()
        setMindboxScope(scope)
        mockkObject(Mindbox)
        every { Mindbox.initComponents(any()) } just runs
        mockkObject(MindboxDI)
        every { MindboxDI.appModule } returns mockk { every { cartManager } returns this@MindboxCartInterceptionTest.cartManager }
        mockkObject(InitializeLock)
        coEvery { InitializeLock.await(any()) } coAnswers { awaitCancellation() }
        mockkObject(MindboxEventManager)
        every { MindboxEventManager.asyncOperation(any(), any(), any()) } just runs
        every { MindboxEventManager.syncOperation(any(), any<String>(), any(), any()) } just runs
    }

    @After
    fun tearDown() {
        scope.cancel()
        setMindboxScope(originalMindboxScope)
        unmockkAll()
    }

    @Test
    fun `operations reach the cart manager in call order before the SDK has started`() {
        Mindbox.executeAsyncOperation(context, CART_OPERATION, """{"productList":[1]}""")
        Mindbox.executeSyncOperation(context, CART_OPERATION, """{"productList":[2]}""", onSuccess = {}, onError = {})
        Mindbox.executeAsyncOperation(context, CART_OPERATION, """{"productList":[3]}""")

        verifyOrder {
            cartManager.onOperation(CART_OPERATION, match { it() == """{"productList":[1]}""" })
            cartManager.onOperation(CART_OPERATION, match { it() == """{"productList":[2]}""" })
            cartManager.onOperation(CART_OPERATION, match { it() == """{"productList":[3]}""" })
        }
        verify(exactly = 0) { MindboxEventManager.asyncOperation(any(), any(), any()) }
    }

    @Test
    fun `typed sync body reaches the cart manager as JSON`() {
        Mindbox.executeSyncOperation(
            context = context,
            operationSystemName = CART_OPERATION,
            operationBody = CartBody(productList = emptyList()),
            onSuccess = {},
            onError = {},
        )

        val body = slot<() -> String>()
        verify(exactly = 1) { cartManager.onOperation(CART_OPERATION, capture(body)) }
        assertEquals("""{"productList":[]}""", body.captured())
    }

    @Test
    fun `typed sync body is not turned into JSON by the call itself`() {
        Mindbox.executeSyncOperation(
            context = context,
            operationSystemName = CART_OPERATION,
            operationBody = CartBody(productList = emptyList()),
            onSuccess = {},
            onError = {},
        )

        verify(exactly = 0) { MindboxEventManager.operationBodyJson(any<CartBody>()) }
    }

    @Test
    fun `operation with an invalid name is not intercepted`() {
        Mindbox.executeAsyncOperation(context, "MobileApp_SetCart", """{"productList":[]}""")

        verify(exactly = 0) { cartManager.onOperation(any(), any()) }
    }

    @Test
    fun `failing cart manager does not stop the operation`() {
        coEvery { InitializeLock.await(any()) } just runs
        every { cartManager.onOperation(any(), any()) } throws IllegalStateException("cart")

        Mindbox.executeAsyncOperation(context, CART_OPERATION, """{"productList":[]}""")
        Mindbox.executeSyncOperation(context, CART_OPERATION, """{"productList":[]}""", onSuccess = {}, onError = {})

        verify(timeout = WAIT_MS, exactly = 1) { MindboxEventManager.asyncOperation(context, CART_OPERATION, """{"productList":[]}""") }
        verify(timeout = WAIT_MS, exactly = 1) { MindboxEventManager.syncOperation(CART_OPERATION, """{"productList":[]}""", any(), any()) }
    }

    @Test
    fun `operations from a page are intercepted and still sent when the cart manager fails`() {
        every { cartManager.onOperation(any(), any()) } throws IllegalStateException("cart")

        MindboxWebViewOperationSender.asyncOperation(application, CART_OPERATION, """{"productList":[]}""")
        MindboxWebViewOperationSender.syncOperation(CART_OPERATION, """{"productList":[]}""", onSuccess = {}, onError = {})

        verify(exactly = 2) { cartManager.onOperation(CART_OPERATION, match { it() == """{"productList":[]}""" }) }
        verify(exactly = 1) { MindboxEventManager.asyncOperation(application, CART_OPERATION, """{"productList":[]}""") }
        verify(exactly = 1) { MindboxEventManager.syncOperation(CART_OPERATION, """{"productList":[]}""", any(), any()) }
    }

    private class CartBody(
        @SerializedName("productList") val productList: List<Any>,
    ) : OperationBodyRequestBase()
}
