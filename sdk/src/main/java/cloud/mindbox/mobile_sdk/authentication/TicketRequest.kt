package cloud.mindbox.mobile_sdk.authentication

import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A request of the SDK for an authentication ticket, passed to [TicketProvider.requestTicket].
 */
public class TicketRequest internal constructor(
    private val onResult: (ticket: String?) -> Unit,
    private val onError: (error: Throwable) -> Unit,
) {

    private val answered = AtomicBoolean(false)

    /**
     * Answers the request. A non-empty [ticket] is used as the authentication ticket, `null` or an empty string
     * means there is no ticket. Only the first answer counts.
     */
    public fun resolve(ticket: String?) {
        if (!markAnswered()) return
        onResult(ticket?.takeIf { it.isNotEmpty() })
    }

    /**
     * Answers the request with the [error] the app got while obtaining the ticket. The SDK proceeds without a ticket
     * and writes the error type and message to its log. The class name of the [error] is sent to Mindbox,
     * its message is not. Only the first answer counts.
     */
    public fun reject(error: Throwable) {
        if (!markAnswered()) return
        onError(error)
    }

    private fun markAnswered(): Boolean {
        if (answered.compareAndSet(false, true)) return true
        mindboxLogW("Ticket request was already answered, the answer is ignored")
        return false
    }
}
