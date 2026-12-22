package cloud.mindbox.mobile_sdk.inapp.domain

import cloud.mindbox.mobile_sdk.authentication.TicketManager
import cloud.mindbox.mobile_sdk.inapp.domain.models.DynamicParamsLoadingStrategy
import cloud.mindbox.mobile_sdk.logger.mindboxLogE
import cloud.mindbox.mobile_sdk.logger.mindboxLogI
import cloud.mindbox.mobile_sdk.managers.DbManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.Milliseconds
import com.android.volley.VolleyError
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

internal sealed interface DynamicParamsResult {

    data class Loaded(val params: Map<String, JsonElement>) : DynamicParamsResult

    data class Failed(val description: String, val isNetworkError: Boolean) : DynamicParamsResult
}

internal class DynamicParamsLoader(
    private val ticketManager: TicketManager,
    private val gatewayManager: GatewayManager,
    private val operationTimeout: Milliseconds = DEFAULT_OPERATION_TIMEOUT,
    private val configurationProvider: suspend () -> Configuration = { DbManager.listenConfigurations().first() },
) {

    internal suspend fun load(strategy: DynamicParamsLoadingStrategy): DynamicParamsResult = when (strategy) {
        is DynamicParamsLoadingStrategy.ByOperation -> loadByOperation(strategy)
        is DynamicParamsLoadingStrategy.ByUrl -> DynamicParamsResult.Failed("ByUrlLoadingStrategy is not supported yet", isNetworkError = false)
    }

    private suspend fun loadByOperation(strategy: DynamicParamsLoadingStrategy.ByOperation): DynamicParamsResult {
        val result = runCatching {
            val configuration = configurationProvider()
            val ticket = if (strategy.withTicket) ticketManager.requestTicket(strategy.ticketTimeout) else null
            withTimeoutOrNull(operationTimeout.interval.milliseconds) {
                val response = gatewayManager.sendDynamicParamsOperation(
                    configuration = configuration,
                    operation = strategy.operation,
                    body = strategy.bodyWith(ticket),
                    timeout = operationTimeout,
                )
                strategy.paramsFrom(response)
            } ?: DynamicParamsResult.Failed(
                "Operation ${strategy.operation} did not answer within ${operationTimeout.interval} ms",
                isNetworkError = true,
            )
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (error !is VolleyError) mindboxLogE("Operation ${strategy.operation} crashed", error)
            DynamicParamsResult.Failed(
                "Operation ${strategy.operation} failed: ${error.describe()}",
                isNetworkError = error is VolleyError,
            )
        }
        if (result is DynamicParamsResult.Loaded) {
            mindboxLogI("Operation ${strategy.operation} returned dynamic params: ${result.params.keys}")
        }
        return result
    }

    private fun DynamicParamsLoadingStrategy.ByOperation.bodyWith(ticket: String?): String {
        val requestBody = body.deepCopy()
        if (ticket != null) {
            val customer = requestBody.get(CUSTOMER)?.takeIf { element -> element.isJsonObject }?.asJsonObject
                ?: JsonObject().also { created -> requestBody.add(CUSTOMER, created) }
            customer.addProperty(AUTHENTICATION_TICKET, ticket)
        }
        return requestBody.toString()
    }

    private fun DynamicParamsLoadingStrategy.ByOperation.paramsFrom(response: String): DynamicParamsResult {
        val answer = runCatching { JsonParser.parseString(response) }.getOrNull()
            ?.takeIf { element -> element.isJsonObject }
            ?.asJsonObject
            ?: return failed("Operation $operation answered with something other than a JSON object")
        val status = answer.valueAt(STATUS)
        if (status?.describeValue() != STATUS_SUCCESS) {
            return failed("Operation $operation answered with status ${status?.describeValue()}")
        }
        successCondition.forEach { (path, expected) ->
            if (!answer.valueAt(path).matches(expected)) {
                return failed("Operation $operation answer does not meet the success condition: $path is not ${expected.describeValue()}")
            }
        }
        val loaded = params.mapValues { (name, path) ->
            answer.valueAt(path)?.takeUnless { value -> value.isEmptyValue() }
                ?: return failed("Operation $operation answer has no value at $path for param $name")
        }
        return DynamicParamsResult.Loaded(loaded)
    }

    private fun failed(description: String): DynamicParamsResult.Failed =
        DynamicParamsResult.Failed(description, isNetworkError = false)

    private fun JsonObject.valueAt(path: String): JsonElement? {
        var current: JsonElement = this
        path.split(PATH_SEPARATOR).forEach { key ->
            current = current.takeIf { element -> element.isJsonObject }?.asJsonObject?.get(key) ?: return null
        }
        return current.takeUnless { element -> element.isJsonNull }
    }

    private fun JsonElement?.matches(expected: JsonElement): Boolean =
        if (expected.isJsonNull) this == null else this == expected

    private fun JsonElement.isEmptyValue(): Boolean = when {
        isJsonPrimitive -> asJsonPrimitive.isString && asString.isBlank()
        isJsonArray -> asJsonArray.size() == 0
        isJsonObject -> asJsonObject.size() == 0
        else -> true
    }

    private fun JsonElement.describeValue(): String = when {
        isJsonNull -> "null"
        isJsonPrimitive -> asString.take(MAX_DESCRIBED_VALUE_LENGTH)
        else -> "a non-primitive value"
    }

    private fun Throwable.describe(): String {
        val statusCode = (this as? VolleyError)?.networkResponse?.statusCode
        return if (statusCode != null) "${javaClass.simpleName}, statusCode=$statusCode" else javaClass.simpleName
    }

    internal companion object {
        val DEFAULT_OPERATION_TIMEOUT = Milliseconds(3_000L)
        private const val CUSTOMER = "customer"
        private const val AUTHENTICATION_TICKET = "authenticationTicket"
        private const val STATUS = "status"
        private const val STATUS_SUCCESS = "Success"
        private const val PATH_SEPARATOR = "."
        private const val MAX_DESCRIBED_VALUE_LENGTH = 64
    }
}
