package cloud.mindbox.mobile_sdk.authentication

import io.mockk.verify
import io.mockk.mockk
import io.mockk.unmockkObject
import io.mockk.runs
import io.mockk.mockkObject
import io.mockk.just
import io.mockk.every
import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionStorageManager
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.SessionEpoch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

class TicketManagerTest {

    private val resumedActivityState = MutableStateFlow(true)

    private val backgroundEntryCount = MutableStateFlow(0)

    private val sessionStorageManager = SessionStorageManager(mockk(relaxed = true))

    private val timeout = Milliseconds(2_000L)

    private fun TestScope.ticketManager() =
        TicketManager(
            resumedActivityState = { resumedActivityState },
            backgroundEntryCount = { backgroundEntryCount },
            sessionStorageManager = sessionStorageManager,
            scope = { backgroundScope },
        )

    private fun TicketResult.ticketOrNull(): String? = (this as? TicketResult.Received)?.ticket

    private fun goToBackground() {
        resumedActivityState.value = false
        backgroundEntryCount.value++
    }

    private suspend fun awaitUntil(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000.milliseconds) {
            while (!condition()) delay(5.milliseconds)
        }
    }

    private suspend fun waitFor(milliseconds: Long) = withContext(Dispatchers.Default) { delay(milliseconds.milliseconds) }

    @Test
    fun `no provider gives no ticket`() = runTest {
        assertEquals(TicketResult.NoTicket, ticketManager().requestTicket(timeout))
    }

    @Test
    fun `non-empty answer is the ticket`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request -> request.resolve("ticket-1") }

        assertEquals("ticket-1", manager.requestTicket(timeout).ticketOrNull())
    }

    @Test
    fun `empty or null answer gives no ticket`() = runTest {
        listOf("", null).forEach { answer ->
            val manager = ticketManager()
            manager.setProvider { request -> request.resolve(answer) }

            assertEquals("answer <$answer>", TicketResult.NoTicket, manager.requestTicket(timeout))
        }
    }

    @Test
    fun `a provider that throws fails the request with its error`() = runTest {
        val manager = ticketManager()
        val failure = IllegalStateException("backend is down")
        manager.setProvider { throw failure }

        val result = manager.requestTicket(timeout)

        assertSame(failure, (result as TicketResult.ProviderFailed).error)
    }

    @Test
    fun `a rejection ends the request at once with its error`() = runTest {
        val manager = ticketManager()
        val failure = IllegalStateException("backend is down")
        manager.setProvider { request ->
            thread { request.reject(failure) }
        }

        val result: TicketResult
        val elapsed = measureTime { result = withContext(Dispatchers.Default) { manager.requestTicket(Milliseconds(5_000L)) } }

        assertSame(failure, (result as TicketResult.ProviderFailed).error)
        assertTrue("took $elapsed", elapsed < 1_000.milliseconds)
    }

    @Test
    fun `answer after the timeout is ignored`() = runTest {
        val manager = ticketManager()
        var late: TicketRequest? = null
        manager.setProvider { request -> late = request }

        assertEquals(TicketResult.Timeout, manager.requestTicket(Milliseconds(100L)))
        late?.resolve("late-ticket")
    }

    @Test
    fun `a provider that blocks its thread does not hold the request past the timeout`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request ->
            Thread.sleep(1_000L)
            request.resolve("late-ticket")
        }

        val result: TicketResult
        val elapsed = measureTime { result = withContext(Dispatchers.Default) { manager.requestTicket(Milliseconds(100L)) } }

        assertEquals(TicketResult.Timeout, result)
        assertTrue("took $elapsed", elapsed < 800.milliseconds)
    }

    @Test
    fun `first of two answers wins`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request ->
            request.resolve("first")
            request.resolve("second")
        }

        assertEquals("first", manager.requestTicket(timeout).ticketOrNull())
    }

    @Test
    fun `provider is asked on every request`() = runTest {
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { request -> request.resolve("ticket-${calls.incrementAndGet()}") }

        assertEquals("ticket-1", manager.requestTicket(timeout).ticketOrNull())
        assertEquals("ticket-2", manager.requestTicket(timeout).ticketOrNull())
    }

    @Test
    fun `a later provider replaces the earlier one`() = runTest {
        val manager = ticketManager()
        manager.setProvider { request -> request.resolve("old") }
        manager.setProvider { request -> request.resolve("new") }

        assertEquals("new", manager.requestTicket(timeout).ticketOrNull())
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

        assertEquals("ticket", ticket.await().ticketOrNull())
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

        assertEquals("new", ticket.await().ticketOrNull())
    }

    @Test
    fun `without lifecycle state the provider is asked at once`() = runTest {
        val manager = TicketManager(resumedActivityState = { null }, backgroundEntryCount = { null }, sessionStorageManager = sessionStorageManager, scope = { backgroundScope })
        manager.setProvider { request -> request.resolve("ticket") }

        assertEquals("ticket", manager.requestTicket(timeout).ticketOrNull())
    }

    @Test
    fun `a received ticket is never written to the log`() = runTest {
        mockkObject(MindboxLoggerImpl)
        try {
            every { MindboxLoggerImpl.i(any(), any()) } just runs
            every { MindboxLoggerImpl.w(any(), any()) } just runs
            val manager = ticketManager()
            manager.setProvider { request -> request.resolve("marker-ticket") }

            assertEquals("marker-ticket", manager.requestTicket(timeout).ticketOrNull())

            verify(exactly = 0) { MindboxLoggerImpl.i(any(), match { message -> "marker-ticket" in message }) }
            verify(exactly = 0) { MindboxLoggerImpl.e(any(), any<String>()) }
            verify(exactly = 0) { MindboxLoggerImpl.w(any(), match { message -> "marker-ticket" in message }) }
        } finally {
            unmockkObject(MindboxLoggerImpl)
        }
    }

    @Test
    fun `going to the background drops the request and the provider is asked again only after the return`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { requests.size == 1 }

        goToBackground()
        waitFor(200L)
        assertEquals(1, requests.size)
        resumedActivityState.value = true
        awaitUntil { requests.size == 2 }
        requests[0].resolve("late-ticket")
        requests[1].resolve("fresh-ticket")

        assertEquals("fresh-ticket", result.await().ticketOrNull())
        assertEquals(2, requests.size)
    }

    @Test
    fun `a failure reported by the dropped request does not reach the result`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { requests.size == 1 }

        goToBackground()
        waitFor(100L)
        requests[0].reject(IllegalStateException("cut off in the background"))
        resumedActivityState.value = true
        awaitUntil { requests.size == 2 }
        requests[1].resolve(null)

        assertEquals(TicketResult.NoTicket, result.await())
    }

    @Test
    fun `a request whose session ended while the app was away asks the provider nothing after the return`() = runTest {
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { calls.incrementAndGet() }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { calls.get() == 1 }

        goToBackground()
        waitFor(100L)
        sessionStorageManager.clearSessionData()
        resumedActivityState.value = true

        assertEquals(TicketResult.SessionEnded, result.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun `a request asks the provider nothing once its session is found over, before the new one begins`() = runTest {
        val session = mockk<SessionStorageManager>()
        every { session.sessionEpoch } returns SessionEpoch.FIRST
        every { session.isSessionEnding } returns false
        val manager = TicketManager({ resumedActivityState }, { backgroundEntryCount }, session, { backgroundScope })
        val calls = AtomicInteger()
        manager.setProvider { calls.incrementAndGet() }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { calls.get() == 1 }

        goToBackground()
        waitFor(100L)
        every { session.isSessionEnding } returns true
        resumedActivityState.value = true

        assertEquals(TicketResult.SessionEnded, result.await())
        assertEquals(1, calls.get())
    }

    @Test
    fun `a failure dropped by a background entry is written to the log`() = runTest {
        withLoggedWarnings { warnings ->
            val manager = ticketManager()
            val calls = AtomicInteger()
            manager.setProvider { request ->
                if (calls.incrementAndGet() > 1) return@setProvider request.resolve(null)
                resumedActivityState.value = false
                request.reject(IllegalStateException("backend is down"))
            }
            val result = async { manager.requestTicket(timeout) }
            runCurrent()
            awaitUntil { warnings.any { message -> "IllegalStateException: backend is down" in message } }
            backgroundEntryCount.value++
            waitFor(100L)
            resumedActivityState.value = true

            assertEquals(TicketResult.NoTicket, result.await())
            assertEquals(2, calls.get())
        }
    }

    @Test
    fun `a failure reported after its request was dropped is written to the log`() = runTest {
        withLoggedWarnings { warnings ->
            val manager = ticketManager()
            val calls = AtomicInteger()
            val isCutOff = AtomicBoolean(false)
            manager.setProvider { request ->
                if (calls.incrementAndGet() > 1) return@setProvider request.resolve(null)
                while (!isCutOff.get()) Thread.sleep(5L)
                error("cut off in the background")
            }
            val result = async { manager.requestTicket(timeout) }
            runCurrent()
            awaitUntil { calls.get() == 1 }

            goToBackground()
            waitFor(100L)
            isCutOff.set(true)
            awaitUntil { warnings.any { message -> "IllegalStateException: cut off in the background" in message } }
            resumedActivityState.value = true

            assertEquals(TicketResult.NoTicket, result.await())
        }
    }

    private suspend fun withLoggedWarnings(action: suspend (List<String>) -> Unit) {
        val warnings = CopyOnWriteArrayList<String>()
        mockkObject(MindboxLoggerImpl)
        try {
            every { MindboxLoggerImpl.i(any(), any()) } just runs
            every { MindboxLoggerImpl.w(any(), any()) } answers { warnings.add(secondArg()) }
            action(warnings)
        } finally {
            unmockkObject(MindboxLoggerImpl)
        }
    }

    @Test
    fun `the time in the background is not counted and the new request gets the whole timeout`() = runTest {
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { calls.incrementAndGet() }
        val result = async { manager.requestTicket(Milliseconds(600L)) }
        runCurrent()
        awaitUntil { calls.get() == 1 }
        waitFor(300L)

        goToBackground()
        waitFor(700L)
        runCurrent()
        assertFalse(result.isCompleted)

        val elapsed = measureTime {
            resumedActivityState.value = true
            assertEquals(TicketResult.Timeout, result.await())
        }

        assertTrue("took $elapsed", elapsed >= 590.milliseconds)
        assertEquals(2, calls.get())
    }

    @Test
    fun `every trip to the background asks the provider once more`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()

        repeat(2) { trip ->
            awaitUntil { requests.size == trip + 1 }
            goToBackground()
            waitFor(100L)
            runCurrent()
            resumedActivityState.value = true
            runCurrent()
        }
        awaitUntil { requests.size == 3 }
        requests[2].resolve("third")

        assertEquals("third", result.await().ticketOrNull())
    }

    @Test
    fun `a screen paused while the app stays in the foreground keeps the request`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { requests.size == 1 }

        resumedActivityState.value = false
        waitFor(100L)
        resumedActivityState.value = true
        waitFor(100L)
        requests[0].resolve("ticket")

        assertEquals("ticket", result.await().ticketOrNull())
        assertEquals(1, requests.size)
    }

    @Test
    fun `a timeout between the pause and the background entry asks the provider again after the return`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(Milliseconds(300L)) }
        runCurrent()
        awaitUntil { requests.size == 1 }

        resumedActivityState.value = false
        waitFor(600L)
        runCurrent()
        assertFalse(result.isCompleted)
        backgroundEntryCount.value++
        waitFor(100L)
        resumedActivityState.value = true
        awaitUntil { requests.size == 2 }
        requests[1].resolve("fresh-ticket")

        assertEquals("fresh-ticket", result.await().ticketOrNull())
    }

    @Test
    fun `a failure between the pause and the background entry asks the provider again after the return`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { requests.size == 1 }

        resumedActivityState.value = false
        requests[0].reject(IllegalStateException("cut off on the way to the background"))
        waitFor(100L)
        runCurrent()
        assertFalse(result.isCompleted)
        backgroundEntryCount.value++
        waitFor(100L)
        resumedActivityState.value = true
        awaitUntil { requests.size == 2 }
        requests[1].resolve("fresh-ticket")

        assertEquals("fresh-ticket", result.await().ticketOrNull())
    }

    @Test
    fun `a timeout under a paused screen is reported when the app does not go to the background`() = runTest {
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { calls.incrementAndGet() }
        val result = async { manager.requestTicket(Milliseconds(200L)) }
        runCurrent()
        awaitUntil { calls.get() == 1 }

        resumedActivityState.value = false

        val elapsed = measureTime { assertEquals(TicketResult.Timeout, result.await()) }
        assertTrue("took $elapsed", elapsed >= 1_000.milliseconds)
        assertEquals(1, calls.get())
    }

    @Test
    fun `a failure under a paused screen is reported at once when the screen resumes`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { requests.size == 1 }
        val failure = IllegalStateException("no session")

        resumedActivityState.value = false
        requests[0].reject(failure)
        waitFor(100L)

        val elapsed = measureTime {
            resumedActivityState.value = true
            assertSame(failure, (result.await() as TicketResult.ProviderFailed).error)
        }
        assertTrue("took $elapsed", elapsed < 700.milliseconds)
        assertEquals(1, requests.size)
    }

    @Test
    fun `a ticket received under a paused screen is used at once`() = runTest {
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { requests.size == 1 }

        resumedActivityState.value = false
        val elapsed = measureTime {
            requests[0].resolve("ticket")
            assertEquals("ticket", result.await().ticketOrNull())
        }

        assertTrue("took $elapsed", elapsed < 700.milliseconds)
    }

    @Test
    fun `the waits for the app to return are tracked and the time of the requests is not`() = runTest {
        var clock = 0L
        val waits = AppReturnWaits(monotonicNow = { Milliseconds(clock) })
        val manager = ticketManager()
        val requests = CopyOnWriteArrayList<TicketRequest>()
        manager.setProvider { request -> requests.add(request) }
        resumedActivityState.value = false
        val result = async(waits) { manager.requestTicket(timeout) }
        runCurrent()

        clock += 15_000L
        resumedActivityState.value = true
        runCurrent()
        awaitUntil { requests.size == 1 }
        clock += 300L
        goToBackground()
        waitFor(100L)
        runCurrent()
        clock += 20_000L
        resumedActivityState.value = true
        runCurrent()
        awaitUntil { requests.size == 2 }
        clock += 400L
        requests[1].resolve("ticket")

        assertEquals("ticket", result.await().ticketOrNull())
        assertEquals(Milliseconds(700L), waits.excludedFrom(Milliseconds(clock)))
    }

    @Test
    fun `a request cancelled in the background never asks the provider again`() = runTest {
        val manager = ticketManager()
        val calls = AtomicInteger()
        manager.setProvider { calls.incrementAndGet() }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        awaitUntil { calls.get() == 1 }

        goToBackground()
        waitFor(100L)
        result.cancel()
        runCurrent()
        resumedActivityState.value = true
        waitFor(100L)

        assertEquals(1, calls.get())
    }

    @Test
    fun `a background entry just before the request starts keeps the provider waiting for the return`() = runTest {
        val isEntryPending = AtomicBoolean(true)
        val manager = TicketManager(
            resumedActivityState = { resumedActivityState },
            backgroundEntryCount = {
                if (isEntryPending.getAndSet(false)) goToBackground()
                backgroundEntryCount
            },
            sessionStorageManager = sessionStorageManager,
            scope = { backgroundScope },
        )
        val calls = AtomicInteger()
        manager.setProvider { request ->
            calls.incrementAndGet()
            request.resolve("ticket")
        }
        val result = async { manager.requestTicket(timeout) }
        runCurrent()
        waitFor(100L)
        assertEquals(0, calls.get())

        resumedActivityState.value = true

        assertEquals("ticket", result.await().ticketOrNull())
        assertEquals(1, calls.get())
    }

    @Test
    fun `an answer right after the background entry is never the result`() = runTest {
        repeat(300) { attempt ->
            resumedActivityState.value = true
            val manager = ticketManager()
            val calls = AtomicInteger()
            manager.setProvider { request ->
                if (calls.incrementAndGet() == 1) {
                    goToBackground()
                    request.resolve("dropped")
                } else {
                    request.resolve("fresh")
                }
            }
            val result = async(Dispatchers.Default) { manager.requestTicket(timeout) }
            awaitUntil { !resumedActivityState.value }
            waitFor(1L)
            resumedActivityState.value = true

            assertEquals("attempt $attempt", "fresh", result.await().ticketOrNull())
        }
    }
}
