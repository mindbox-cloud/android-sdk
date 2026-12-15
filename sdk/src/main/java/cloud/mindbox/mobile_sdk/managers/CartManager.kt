package cloud.mindbox.mobile_sdk.managers

import cloud.mindbox.mobile_sdk.annotations.InternalMindboxApi
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.MobileConfigRepository
import cloud.mindbox.mobile_sdk.inapp.domain.models.OperationName
import cloud.mindbox.mobile_sdk.inapp.domain.models.OperationSystemName
import cloud.mindbox.mobile_sdk.inapp.presentation.view.MindboxWebPageRegistry
import cloud.mindbox.mobile_sdk.inapp.presentation.view.WebViewAction
import cloud.mindbox.mobile_sdk.logger.mindboxLogI
import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import cloud.mindbox.mobile_sdk.repository.MindboxPreferences
import cloud.mindbox.mobile_sdk.utils.loggingRunCatching
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

@OptIn(InternalMindboxApi::class)
internal class CartManager(
    private val mobileConfigRepository: MobileConfigRepository,
    private val webPageRegistry: MindboxWebPageRegistry,
    private val gson: Gson,
    private val scope: () -> CoroutineScope,
) {

    private companion object {
        const val PRODUCT_LIST_FIELD = "productList"
        const val CART_FIELD = "cart"
    }

    private class WaitingCall(val number: Long, val name: String, val productList: JsonArray)

    private val lastCallNumber = AtomicLong()
    private val storeLock = Any()
    private var lastStoredCallNumber = 0L
    private val callsWaitingForConfig = mutableMapOf<String, WaitingCall>()
    private var configWait: Job? = null

    fun cart(): JsonArray = MindboxPreferences.cart.jsonArrayOrNull() ?: JsonArray()

    fun onOperation(name: String, bodyJson: () -> String) {
        val callNumber = lastCallNumber.incrementAndGet()
        scope().launch {
            if (!mobileConfigRepository.hasConfig()) {
                val productList = readProductList(bodyJson) ?: return@launch
                keepUntilConfig(WaitingCall(callNumber, name, productList))
                return@launch
            }
            val cartOperation = mobileConfigRepository.getOperations()[OperationName.SET_CART]?.systemName
            if (!cartOperation.equals(name, ignoreCase = true)) return@launch
            val productList = readProductList(bodyJson)
            if (productList == null) {
                this@CartManager.mindboxLogW("Cart: '$name' is the set cart operation, but its body has no productList array, the cart is unchanged")
                return@launch
            }
            store(callNumber, name, productList)
        }
    }

    private fun keepUntilConfig(call: WaitingCall) = synchronized(storeLock) {
        val key = call.name.lowercase()
        if ((callsWaitingForConfig[key]?.number ?: 0L) < call.number) callsWaitingForConfig[key] = call
        if (configWait?.isActive == true) return@synchronized
        configWait = scope().launch { storeCallKeptFor(mobileConfigRepository.getOperations()) }
    }

    private fun storeCallKeptFor(operations: Map<OperationName, OperationSystemName>) {
        val call = synchronized(storeLock) {
            val cartOperation = operations[OperationName.SET_CART]?.systemName
            val kept = cartOperation?.let { callsWaitingForConfig[it.lowercase()] }
            callsWaitingForConfig.clear()
            configWait = null
            kept
        } ?: return
        store(call.number, call.name, call.productList)
    }

    private fun readProductList(bodyJson: () -> String): JsonArray? =
        loggingRunCatching(defaultValue = null) { bodyJson().productListOrNull() }

    fun clear() = synchronized(storeLock) {
        lastStoredCallNumber = lastCallNumber.get() + 1
        MindboxPreferences.cart = ""
        mindboxLogI("Cart: cleared, the SDK is initialized for another domain or endpoint")
    }

    private fun store(callNumber: Long, name: String, productList: JsonArray) = synchronized(storeLock) {
        if (callNumber < lastStoredCallNumber) {
            mindboxLogI("Cart: '$name' call #$callNumber skipped, the cart was cleared or a later call was stored after it")
            return@synchronized
        }
        lastStoredCallNumber = callNumber
        MindboxPreferences.cart = gson.toJson(productList)
        mindboxLogI("Cart: stored ${productList.size()} item(s) from '$name'")
        val payload = gson.toJson(JsonObject().apply { add(CART_FIELD, productList) })
        webPageRegistry.broadcast(WebViewAction.CART_CHANGED, payload, excludingAuthor = null)
    }

    private fun String.productListOrNull(): JsonArray? = runCatching { JsonParser.parseString(this) }
        .getOrNull()
        ?.takeIf { body -> body.isJsonObject }
        ?.asJsonObject
        ?.get(PRODUCT_LIST_FIELD)
        ?.takeIf { productList -> productList.isJsonArray }
        ?.asJsonArray

    private fun String.jsonArrayOrNull(): JsonArray? = runCatching { JsonParser.parseString(this) }
        .getOrNull()
        ?.takeIf { stored -> stored.isJsonArray }
        ?.asJsonArray
}
