package cloud.mindbox.mobile_sdk.authentication

/**
 * Supplies a Mindbox authentication ticket of the current customer.
 *
 * The SDK calls [requestTicket] on a background thread each time it needs a ticket and never stores the result.
 * Answer with [TicketRequest.resolve], or with [TicketRequest.reject] if obtaining the ticket failed, from any thread.
 * An answer that does not come in time counts as no ticket.
 */
public fun interface TicketProvider {

    public fun requestTicket(request: TicketRequest)
}
