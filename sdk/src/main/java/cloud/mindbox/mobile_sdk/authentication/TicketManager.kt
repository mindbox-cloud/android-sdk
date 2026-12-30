package cloud.mindbox.mobile_sdk.authentication

import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionStorageManager
import cloud.mindbox.mobile_sdk.inapp.data.managers.isLiveSession
import cloud.mindbox.mobile_sdk.logger.mindboxLogI
import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import cloud.mindbox.mobile_sdk.models.Milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

internal sealed interface TicketResult {

    class Received(val ticket: String) : TicketResult

    data object NoTicket : TicketResult

    data object Timeout : TicketResult

    class ProviderFailed(val error: Throwable) : TicketResult

    data object SessionEnded : TicketResult
}

internal class TicketManager(
    private val resumedActivityState: () -> StateFlow<Boolean>?,
    private val backgroundEntryCount: () -> StateFlow<Int>?,
    private val sessionStorageManager: SessionStorageManager,
    private val scope: () -> CoroutineScope,
) {

    private companion object {
        const val BACKGROUND_ENTRY_WAIT_MS = 1_000L
    }

    @Volatile
    private var provider: TicketProvider? = null

    fun setProvider(provider: TicketProvider) {
        this.provider = provider
        mindboxLogI("Ticket provider set")
    }

    suspend fun requestTicket(timeout: Milliseconds): TicketResult {
        if (provider == null) {
            mindboxLogI("Ticket requested: no ticket provider")
            return TicketResult.NoTicket
        }
        val sessionEpoch = sessionStorageManager.sessionEpoch
        while (true) {
            awaitResumedActivity()
            if (!sessionStorageManager.isLiveSession(sessionEpoch)) {
                mindboxLogI("Ticket requested: the session has ended, not asking the provider")
                return TicketResult.SessionEnded
            }
            val currentProvider = provider ?: return TicketResult.NoTicket
            val result = askUntilBackground(currentProvider, timeout)
            if (result != null) return result
            mindboxLogI("Ticket requested: the app left the screen, asking the provider after the return")
        }
    }

    private fun logResult(result: TicketResult, timeout: Milliseconds) {
        when (result) {
            is TicketResult.Received -> mindboxLogI("Ticket requested: provider returned a ticket")
            TicketResult.NoTicket -> mindboxLogI("Ticket requested: provider returned no ticket")
            TicketResult.Timeout -> mindboxLogW("Ticket requested: provider did not answer in ${timeout.interval} ms")
            is TicketResult.ProviderFailed -> mindboxLogW("Ticket requested: provider failed with ${result.error.describe()}")
            TicketResult.SessionEnded -> Unit
        }
    }

    private suspend fun awaitResumedActivity() {
        val resumed = resumedActivityState() ?: return
        if (resumed.value) return
        mindboxLogI("Ticket requested: waiting for the app to resume")
        val awaitResumed: suspend () -> Unit = { resumed.first { isResumed -> isResumed } }
        currentCoroutineContext()[AppReturnWaits]?.track(awaitResumed) ?: awaitResumed()
    }

    private suspend fun askUntilBackground(provider: TicketProvider, timeout: Milliseconds): TicketResult? {
        val backgroundEntries = backgroundEntryCount()
        val entriesAtStart = backgroundEntries?.value
        if (resumedActivityState()?.value == false) return null
        return withContext(Dispatchers.Default) {
            val answer = async {
                val result = withTimeoutOrNull(timeout.interval.milliseconds) { awaitProviderAnswer(provider) }
                    ?: TicketResult.Timeout
                logResult(result, timeout)
                if (result is TicketResult.Timeout || result is TicketResult.ProviderFailed) awaitPossibleBackgroundEntry()
                result
            }
            val background = launch {
                backgroundEntries?.first { entries -> entries != entriesAtStart } ?: awaitCancellation()
            }
            try {
                select {
                    background.onJoin { null }
                    answer.onAwait { result -> result.takeIf { backgroundEntries?.value == entriesAtStart } }
                }
            } finally {
                answer.cancel()
                background.cancel()
            }
        }
    }

    private suspend fun awaitPossibleBackgroundEntry() {
        val resumed = resumedActivityState() ?: return
        if (resumed.value) return
        mindboxLogI("Ticket requested: no ticket and no resumed activity, checking whether the app is going to the background")
        withTimeoutOrNull(BACKGROUND_ENTRY_WAIT_MS.milliseconds) { resumed.first { isResumed -> isResumed } }
    }

    private suspend fun awaitProviderAnswer(provider: TicketProvider): TicketResult {
        val answer = CompletableDeferred<TicketResult>()
        val completeAnswer = { result: TicketResult ->
            if (!answer.complete(result)) {
                val late = if (result is TicketResult.ProviderFailed) "failed with ${result.error.describe()}" else "answered"
                mindboxLogW("Ticket provider $late after the request ended, the answer is ignored")
            }
        }
        val request = TicketRequest(
            onResult = { ticket -> completeAnswer(ticket?.let(TicketResult::Received) ?: TicketResult.NoTicket) },
            onError = { error -> completeAnswer(TicketResult.ProviderFailed(error)) },
        )
        scope().launch(Dispatchers.IO) {
            runCatching { provider.requestTicket(request) }
                .onFailure { error -> completeAnswer(TicketResult.ProviderFailed(error)) }
        }
        return try {
            answer.await()
        } finally {
            answer.cancel()
        }
    }

    private fun Throwable.describe(): String = message?.let { "${javaClass.simpleName}: $it" } ?: javaClass.simpleName
}
