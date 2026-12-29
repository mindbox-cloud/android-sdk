package cloud.mindbox.mobile_sdk.inapp.domain

import cloud.mindbox.mobile_sdk.authentication.TicketManager
import cloud.mindbox.mobile_sdk.authentication.TicketResult
import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionStorageManager
import cloud.mindbox.mobile_sdk.inapp.data.managers.isLiveSession
import cloud.mindbox.mobile_sdk.inapp.domain.models.DynamicParamsLoadingStrategy
import cloud.mindbox.mobile_sdk.logger.mindboxLogE
import cloud.mindbox.mobile_sdk.logger.mindboxLogI
import cloud.mindbox.mobile_sdk.managers.DbManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarningReason
import com.android.volley.VolleyError
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

internal sealed interface DynamicParamsResult {

    data class Loaded(
        val params: Map<String, JsonElement>,
        val warnings: List<InAppShowWarning> = emptyList(),
    ) : DynamicParamsResult

    data class Failed(val description: String, val isNetworkError: Boolean) : DynamicParamsResult

    data object SessionEnded : DynamicParamsResult
}

internal class DynamicParamsLoader(
    private val ticketManager: TicketManager,
    private val gatewayManager: GatewayManager,
    private val isFileCacheEnabled: () -> Boolean,
    private val sessionStorageManager: SessionStorageManager,
    private val operationTimeout: Milliseconds = DEFAULT_OPERATION_TIMEOUT,
    private val fileTimeout: Milliseconds = DEFAULT_FILE_TIMEOUT,
    private val configurationProvider: suspend () -> Configuration = { DbManager.listenConfigurations().first() },
) {

    internal suspend fun load(strategy: DynamicParamsLoadingStrategy): DynamicParamsResult {
        val sessionEpoch = sessionStorageManager.sessionEpoch
        val result = when (strategy) {
            is DynamicParamsLoadingStrategy.ByOperation -> loadByOperation(strategy)
            is DynamicParamsLoadingStrategy.ByUrl -> loadByUrl(strategy)
        }
        if (!sessionStorageManager.isLiveSession(sessionEpoch)) {
            mindboxLogI("${strategy.source()}: the session has ended while its dynamic params were loading, dropping them")
            return DynamicParamsResult.SessionEnded
        }
        if (result is DynamicParamsResult.Loaded) {
            mindboxLogI("${strategy.source()} returned dynamic params: ${result.params.keys}")
        }
        return result
    }

    private fun DynamicParamsLoadingStrategy.source(): String = when (this) {
        is DynamicParamsLoadingStrategy.ByOperation -> "Operation $operation"
        is DynamicParamsLoadingStrategy.ByUrl -> "File $url"
    }

    private suspend fun loadByOperation(strategy: DynamicParamsLoadingStrategy.ByOperation): DynamicParamsResult =
        runCatching {
            val configuration = configurationProvider()
            val ticketResult = if (strategy.withTicket) ticketManager.requestTicket(strategy.ticketTimeout) else TicketResult.NoTicket
            if (ticketResult == TicketResult.SessionEnded) return DynamicParamsResult.SessionEnded
            withTimeoutOrNull(operationTimeout.interval.milliseconds) {
                val response = gatewayManager.sendDynamicParamsOperation(
                    configuration = configuration,
                    operation = strategy.operation,
                    body = strategy.bodyWith((ticketResult as? TicketResult.Received)?.ticket),
                    timeout = operationTimeout,
                )
                strategy.paramsFrom(response).withWarnings(ticketResult.warnings())
            } ?: DynamicParamsResult.Failed(
                "Operation ${strategy.operation} did not answer within ${operationTimeout.interval} ms",
                isNetworkError = true,
            )
        }.getOrElse { error -> error.asFailureOf(strategy.source()) }

    private suspend fun loadByUrl(strategy: DynamicParamsLoadingStrategy.ByUrl): DynamicParamsResult =
        runCatching {
            withTimeoutOrNull(fileTimeout.interval.milliseconds) {
                val file = gatewayManager.fetchDynamicParamsFile(
                    url = strategy.url,
                    timeout = fileTimeout,
                    shouldCache = isFileCacheEnabled(),
                )
                val content = file.asJsonObjectOrNull()
                    ?: return@withTimeoutOrNull failed("${strategy.source()} is something other than a JSON object")
                content.paramsAt(strategy.params, strategy.source())
            } ?: DynamicParamsResult.Failed(
                "${strategy.source()} did not load within ${fileTimeout.interval} ms",
                isNetworkError = true,
            )
        }.getOrElse { error -> error.asFailureOf(strategy.source()) }

    private fun Throwable.asFailureOf(source: String): DynamicParamsResult.Failed {
        if (this is CancellationException) throw this
        if (this !is VolleyError) mindboxLogE("$source crashed", this)
        return DynamicParamsResult.Failed("$source failed: ${describe()}", isNetworkError = this is VolleyError)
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

    private fun TicketResult.warnings(): List<InAppShowWarning> = when (this) {
        is TicketResult.ProviderFailed ->
            listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_FAILED, details = error.javaClass.name))
        TicketResult.Timeout -> listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_TIMEOUT))
        is TicketResult.Received, TicketResult.NoTicket, TicketResult.SessionEnded -> emptyList()
    }

    private fun DynamicParamsResult.withWarnings(warnings: List<InAppShowWarning>): DynamicParamsResult = when (this) {
        is DynamicParamsResult.Loaded -> copy(warnings = warnings)
        is DynamicParamsResult.Failed, DynamicParamsResult.SessionEnded -> this
    }

    private fun DynamicParamsLoadingStrategy.ByOperation.paramsFrom(response: String): DynamicParamsResult {
        val answer = response.asJsonObjectOrNull()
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
        return answer.paramsAt(params, "Operation $operation answer")
    }

    private fun JsonObject.paramsAt(paths: Map<String, String>, source: String): DynamicParamsResult {
        val loaded = paths.mapValues { (name, path) ->
            valueAt(path)?.takeUnless { value -> value.isEmptyValue() }
                ?: return failed("$source has no value at $path for param $name")
        }
        return DynamicParamsResult.Loaded(loaded)
    }

    private fun String.asJsonObjectOrNull(): JsonObject? =
        runCatching { JsonParser.parseString(this) }.getOrNull()
            ?.takeIf { element -> element.isJsonObject }
            ?.asJsonObject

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
        val DEFAULT_FILE_TIMEOUT = Milliseconds(3_000L)
        private const val CUSTOMER = "customer"
        private const val AUTHENTICATION_TICKET = "authenticationTicket"
        private const val STATUS = "status"
        private const val STATUS_SUCCESS = "Success"
        private const val PATH_SEPARATOR = "."
        private const val MAX_DESCRIBED_VALUE_LENGTH = 64
    }
}
