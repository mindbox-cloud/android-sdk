package cloud.mindbox.mobile_sdk.inapp.domain.models

import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning

internal data class InAppShowData(
    val inAppId: String,
    val timeToDisplay: Milliseconds,
    val tags: Map<String, String>?,
    val warnings: List<InAppShowWarning>,
)
