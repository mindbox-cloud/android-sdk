package cloud.mindbox.mobile_sdk.authentication

import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A request of the SDK for an authentication ticket, passed to [TicketProvider.requestTicket].
 */
public class TicketRequest internal constructor(
    private val onResult: (ticket: String?) -> Unit,
) {

    private val answered = AtomicBoolean(false)

    /**
     * Answers the request. A non-empty [ticket] is used as the authentication ticket, `null` or an empty string
     * means there is no ticket. Only the first call counts.
     */
    public fun resolve(ticket: String?) {
        if (!answered.compareAndSet(false, true)) {
            mindboxLogW("Ticket request was already answered, the answer is ignored")
            return
        }
        onResult(ticket?.takeIf { it.isNotEmpty() })
    }
}
