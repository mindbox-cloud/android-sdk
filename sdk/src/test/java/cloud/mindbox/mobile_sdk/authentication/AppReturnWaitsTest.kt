package cloud.mindbox.mobile_sdk.authentication

import cloud.mindbox.mobile_sdk.models.Milliseconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AppReturnWaitsTest {

    private var clock = Milliseconds(0L)

    private val waits = AppReturnWaits(monotonicNow = { clock })

    private fun advance(milliseconds: Long) {
        clock = Milliseconds(clock.interval + milliseconds)
    }

    @Test
    fun `without waits the elapsed time stays as it is`() {
        assertEquals(Milliseconds(700L), waits.excludedFrom(Milliseconds(700L)))
    }

    @Test
    fun `every wait is excluded`() = runTest {
        waits.track { advance(15_000L) }
        advance(500L)
        waits.track { advance(4_000L) }
        advance(300L)

        assertEquals(Milliseconds(800L), waits.excludedFrom(clock))
    }

    @Test
    fun `only the part of a wait after the start of the count is excluded`() = runTest {
        waits.track { advance(2_000L) }
        waits.track { advance(10_000L) }
        advance(300L)
        val since = Milliseconds(5_000L)

        assertEquals(Milliseconds(300L), waits.excludedFrom(Milliseconds(clock.interval - since.interval), since))
    }

    @Test
    fun `a cancelled wait is excluded too`() = runTest {
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) { waits.track { awaitCancellation() } }
        advance(6_000L)
        waiting.cancelAndJoin()
        advance(200L)

        assertEquals(Milliseconds(200L), waits.excludedFrom(clock))
    }

    @Test
    fun `the time left is never negative`() = runTest {
        waits.track { advance(5_000L) }

        assertEquals(Milliseconds(0L), waits.excludedFrom(Milliseconds(4_990L)))
    }
}
