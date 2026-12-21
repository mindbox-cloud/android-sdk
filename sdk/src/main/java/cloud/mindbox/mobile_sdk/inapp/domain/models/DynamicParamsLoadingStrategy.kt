package cloud.mindbox.mobile_sdk.inapp.domain.models

import cloud.mindbox.mobile_sdk.models.Milliseconds
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal sealed class DynamicParamsLoadingStrategy {

    internal data class ByOperation(
        val withTicket: Boolean,
        val ticketTimeout: Milliseconds,
        val operation: String,
        val body: JsonObject,
        val successCondition: Map<String, JsonElement>,
        val params: Map<String, String>,
    ) : DynamicParamsLoadingStrategy()

    internal data class ByUrl(
        val url: String,
        val params: Map<String, String>,
    ) : DynamicParamsLoadingStrategy()
}
