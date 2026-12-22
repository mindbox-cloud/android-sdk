package cloud.mindbox.mobile_sdk.inapp.presentation.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeMessageLogTest {

    private val ready = BridgeMessage.Request(
        version = 1,
        action = WebViewAction.READY,
        payload = "{}",
        id = "ready-1",
        timestamp = 1L,
    )

    private val personalPayload = """{"html":"<p>personal</p>"}"""

    @Test
    fun `the ready answer and the data push of a page with dynamic params are logged without their payload`() {
        val answer = BridgeMessage.createResponseAction(ready, personalPayload)
        val push = BridgeMessage.createAction(WebViewAction.INIT_DATA_UPDATED, personalPayload)

        listOf(answer, push).forEach { message ->
            val logged = message.toLogString(hasDynamicParams = true)

            assertFalse(logged, "personal" in logged)
            assertTrue(logged, message.id in logged)
        }
    }

    @Test
    fun `messages of a page without dynamic params and other messages keep their payload in the log`() {
        val answer = BridgeMessage.createResponseAction(ready, personalPayload)
        val otherAnswer = BridgeMessage.createResponseAction(ready.copy(action = WebViewAction.SYNC_OPERATION), personalPayload)

        assertEquals(answer.toString(), answer.toLogString(hasDynamicParams = false))
        assertEquals(otherAnswer.toString(), otherAnswer.toLogString(hasDynamicParams = true))
    }
}
