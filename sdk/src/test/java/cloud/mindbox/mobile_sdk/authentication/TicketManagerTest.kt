package cloud.mindbox.mobile_sdk.authentication

import io.mockk.verify
import io.mockk.unmockkObject
import io.mockk.runs
import io.mockk.mockkObject
import io.mockk.just
import io.mockk.every
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.models.Milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

class TicketManagerTest {

    private val resumedActivityState = MutableStateFlow(true)

    private val timeout = Milliseconds(2_000L)

    private fun TestScope.ticketManager() =
        TicketManager(resumedActivityState = { resumedActivityState }, scope = { backgroundScope })

    @Test
    fun `no provider gives no ticket`() = runTest {
        assertNull(ticketManager().requestTicket(timeout))
    }

    @Test
    fun `non-empty answer is the ticket`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request -> request.resolve("ticket-1") }

        assertEquals("ticket-1", manager.requestTicket(timeout))
    }

    @Test
    fun `empty or null answer gives no ticket`() = runTest {
        listOf("", null).forEach { answer ->
            val manager = ticketManager()
            manager.setProvider { request -> request.resolve(answer) }

            assertNull("answer <$answer>", manager.requestTicket(timeout))
        }
    }

    @Test
    fun `provider failure gives no ticket`() = runTest {
        val manager = ticketManager()
        manager.setProvider { error("backend is down") }

        assertNull(manager.requestTicket(timeout))
    }

    @Test
    fun `a rejection ends the request at once without a ticket`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request ->
            thread { request.reject(IllegalStateException("backend is down")) }
        }

        val ticket: String?
        val elapsed = measureTime { ticket = withContext(Dispatchers.Default) { manager.requestTicket(Milliseconds(5_000L)) } }

        assertNull(ticket)
        assertTrue("took $elapsed", elapsed < 1_000.milliseconds)
    }

    @Test
    fun `answer after the timeout is ignored`() = runTest {
        val manager = ticketManager()
        var late: TicketRequest? = null
        manager.setProvider { request -> late = request }

        assertNull(manager.requestTicket(Milliseconds(100L)))
        late?.resolve("late-ticket")
    }

    @Test
    fun `a provider that blocks its thread does not hold the request past the timeout`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request ->
            Thread.sleep(1_000L)
            request.resolve("late-ticket")
        }

        val ticket: String?
        val elapsed = measureTime { ticket = withContext(Dispatchers.Default) { manager.requestTicket(Milliseconds(100L)) } }

        assertNull(ticket)
        assertTrue("took $elapsed", elapsed < 800.milliseconds)
    }

    @Test
    fun `first of two answers wins`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request ->
            request.resolve("first")
            request.resolve("second")
        }

        assertEquals("first", manager.requestTicket(timeout))
    }

    @Test
    fun `provider is asked on every request`() = runTest {
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { request -> request.resolve("ticket-${calls.incrementAndGet()}") }

        assertEquals("ticket-1", manager.requestTicket(timeout))
        assertEquals("ticket-2", manager.requestTicket(timeout))
    }

    @Test
    fun `a later provider replaces the earlier one`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request -> request.resolve("old") }
        manager.setProvider { request -> request.resolve("new") }

        assertEquals("new", manager.requestTicket(timeout))
    }

    @Test
    fun `provider is asked only after an activity resumes and the timeout counts from that call`() = runTest {
        resumedActivityState.value = false
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { request ->
            calls.incrementAndGet()
            request.resolve("ticket")
        }

        val ticket = async { manager.requestTicket(Milliseconds(200L)) }
        runCurrent()
        withContext(Dispatchers.Default) { delay(400.milliseconds) }
        assertEquals(0, calls.get())

        resumedActivityState.value = true

        assertEquals("ticket", ticket.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun `a provider replaced while waiting for the activity is the one asked`() = runTest {
        resumedActivityState.value = false
        val manager = ticketManager()
        manager.setProvider { request -> request.resolve(null) }

        val ticket = async { manager.requestTicket(timeout) }
        runCurrent()
        manager.setProvider { request -> request.resolve("new") }
        resumedActivityState.value = true

        assertEquals("new", ticket.await())
    }

    @Test
    fun `without lifecycle state the provider is asked at once`() = runTest {
        val manager = TicketManager(resumedActivityState = { null }, scope = { backgroundScope })
        manager.setProvider { request -> request.resolve("ticket") }

        assertEquals("ticket", manager.requestTicket(timeout))
    }

    @Test
    fun `a received ticket is never written to the log`() = runTest {
        mockkObject(MindboxLoggerImpl)
        try {
            every { MindboxLoggerImpl.i(any(), any()) } just runs
            every { MindboxLoggerImpl.w(any(), any()) } just runs
            val manager = ticketManager()
            manager.setProvider { request -> request.resolve("marker-ticket") }

            assertEquals("marker-ticket", manager.requestTicket(timeout))

            verify(exactly = 0) { MindboxLoggerImpl.i(any(), match { message -> "marker-ticket" in message }) }
            verify(exactly = 0) { MindboxLoggerImpl.e(any(), any<String>()) }
            verify(exactly = 0) { MindboxLoggerImpl.w(any(), match { message -> "marker-ticket" in message }) }
        } finally {
            unmockkObject(MindboxLoggerImpl)
        }
    }
}
