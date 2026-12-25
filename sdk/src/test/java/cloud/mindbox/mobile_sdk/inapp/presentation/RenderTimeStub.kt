package cloud.mindbox.mobile_sdk.inapp.presentation

import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.utils.PausableStopwatch

internal fun stubRenderTime(now: () -> Long = { 0L }): PausableStopwatch = PausableStopwatch { Milliseconds(now()) }
