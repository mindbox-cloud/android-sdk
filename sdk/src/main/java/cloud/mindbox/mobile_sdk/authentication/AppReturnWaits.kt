package cloud.mindbox.mobile_sdk.authentication

import cloud.mindbox.mobile_sdk.models.Milliseconds
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class AppReturnWaits(
    private val monotonicNow: () -> Milliseconds,
) : AbstractCoroutineContextElement(AppReturnWaits) {

    companion object Key : CoroutineContext.Key<AppReturnWaits>

    private class Wait(val startedAt: Milliseconds, val endedAt: Milliseconds) {
        fun lengthSince(tick: Milliseconds): Long =
            (endedAt.interval - maxOf(startedAt.interval, tick.interval)).coerceAtLeast(0L)
    }

    private val waits = CopyOnWriteArrayList<Wait>()

    suspend fun track(wait: suspend () -> Unit) {
        val startedAt = monotonicNow()
        try {
            wait()
        } finally {
            waits.add(Wait(startedAt, endedAt = monotonicNow()))
        }
    }

    fun excludedFrom(elapsed: Milliseconds, since: Milliseconds = Milliseconds(0L)): Milliseconds =
        Milliseconds((elapsed.interval - waits.sumOf { wait -> wait.lengthSince(since) }).coerceAtLeast(0L))
}
