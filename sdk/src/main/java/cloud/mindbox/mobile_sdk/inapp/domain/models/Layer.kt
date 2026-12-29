package cloud.mindbox.mobile_sdk.inapp.domain.models

import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning
import com.google.gson.JsonElement

internal sealed class Layer {
    internal data class ImageLayer(
        val action: Action,
        val source: Source
    ) : Layer() {
        internal sealed class Action {
            internal data class RedirectUrlAction(
                val url: String,
                val payload: String
            ) : Action()

            internal data class PushPermissionAction(
                val payload: String
            ) : Action()
        }

        internal sealed class Source {
            internal data class UrlSource(
                val url: String
            ) : Source()
        }
    }

    internal data class WebViewLayer(
        val baseUrl: String?,
        val contentUrl: String?,
        val type: String?,
        val params: Map<String, String> = emptyMap(),
        val dynamicParamsLoadingStrategy: DynamicParamsLoadingStrategy? = null,
        val dynamicParams: Map<String, JsonElement>? = null,
        val showWarnings: List<InAppShowWarning> = emptyList(),
    ) : Layer()
}
