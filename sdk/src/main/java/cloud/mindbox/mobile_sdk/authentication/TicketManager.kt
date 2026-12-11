package cloud.mindbox.mobile_sdk.authentication

import cloud.mindbox.mobile_sdk.logger.mindboxLogE
import cloud.mindbox.mobile_sdk.logger.mindboxLogI
import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import cloud.mindbox.mobile_sdk.models.Milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

internal class TicketManager(
    private val resumedActivityState: () -> StateFlow<Boolean>?,
    private val scope: () -> CoroutineScope,
) {

    @Volatile
    private var provider: TicketProvider? = null

    fun setProvider(provider: TicketProvider) {
        this.provider = provider
        mindboxLogI("Ticket provider set")
    }

    suspend fun requestTicket(timeout: Milliseconds): String? {
        if (provider == null) {
            mindboxLogI("Ticket requested: no ticket provider")
            return null
        }
        awaitResumedActivity()
        val currentProvider = provider ?: return null
        val result = withContext(Dispatchers.Default) {
            withTimeoutOrNull(timeout.interval.milliseconds) { awaitProviderAnswer(currentProvider) }
        } ?: TicketRequestResult.Timeout
        when (result) {
            is TicketRequestResult.Received -> {
                mindboxLogI("Ticket requested: provider returned a ticket")
                mindboxLogE("TEMPORARY, remove before release. Ticket: ${result.ticket}")
            }
            TicketRequestResult.NoTicket -> mindboxLogI("Ticket requested: provider returned no ticket")
            TicketRequestResult.Timeout -> mindboxLogW("Ticket requested: provider did not answer in ${timeout.interval} ms")
            is TicketRequestResult.ProviderFailed -> mindboxLogW("Ticket requested: provider failed with ${result.error}")
        }
        return (result as? TicketRequestResult.Received)?.ticket
    }

    private suspend fun awaitResumedActivity() {
        val resumed = resumedActivityState() ?: return
        if (resumed.value) return
        mindboxLogI("Ticket requested: waiting for the app to resume")
        resumed.first { isResumed -> isResumed }
    }

    private suspend fun awaitProviderAnswer(provider: TicketProvider): TicketRequestResult {
        val answer = CompletableDeferred<TicketRequestResult>()
        val completeAnswer = { result: TicketRequestResult ->
            if (!answer.complete(result)) {
                mindboxLogW("Ticket provider answered after the request ended, the answer is ignored")
            }
        }
        val request = TicketRequest(
            onResult = { ticket -> completeAnswer(ticket?.let(TicketRequestResult::Received) ?: TicketRequestResult.NoTicket) },
            onError = { error -> completeAnswer(TicketRequestResult.ProviderFailed(error.describe())) },
        )
        scope().launch(Dispatchers.IO) {
            runCatching { provider.requestTicket(request) }
                .onFailure { error -> answer.complete(TicketRequestResult.ProviderFailed(error.describe())) }
        }
        return try {
            answer.await()
        } finally {
            answer.cancel()
        }
    }

    private sealed class TicketRequestResult {
        class Received(val ticket: String) : TicketRequestResult()

        data object NoTicket : TicketRequestResult()

        data object Timeout : TicketRequestResult()

        class ProviderFailed(val error: String) : TicketRequestResult()
    }

    private fun Throwable.describe(): String = message?.let { "${javaClass.simpleName}: $it" } ?: javaClass.simpleName
}
