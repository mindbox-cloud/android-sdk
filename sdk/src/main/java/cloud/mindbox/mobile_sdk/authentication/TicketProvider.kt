package cloud.mindbox.mobile_sdk.authentication

/**
 * Supplies a Mindbox authentication ticket of the current customer.
 *
 * The SDK calls [requestTicket] on a background thread each time it needs a ticket and never stores the result.
 * Answer with [TicketRequest.resolve], or with [TicketRequest.reject] if obtaining the ticket failed, from any thread.
 * An exception thrown from [requestTicket] is handled as [TicketRequest.reject].
 * An answer that does not come in time counts as no ticket.
 * If the app goes to the background before the answer, or right after a failure or a timeout, the SDK drops that request
 * and calls [requestTicket] again once the app is back. The dropped call is not interrupted, so calls may overlap: make
 * the implementation safe for that.
 *
 * Do not open a login screen, a browser or another app from [requestTicket]. That may send the app to the background,
 * and the SDK would then call [requestTicket] again after every return. If the customer is not logged in, answer with `null`.
 */
public fun interface TicketProvider {

    public fun requestTicket(request: TicketRequest)
}
