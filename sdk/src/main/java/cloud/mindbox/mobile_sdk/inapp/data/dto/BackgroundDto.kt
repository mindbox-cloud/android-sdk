package cloud.mindbox.mobile_sdk.inapp.data.dto

import cloud.mindbox.mobile_sdk.inapp.data.dto.deserializers.TicketRequiredDeserializer
import cloud.mindbox.mobile_sdk.inapp.data.dto.deserializers.WebViewParamsDeserializer
import com.google.gson.JsonObject
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName

internal data class BackgroundDto(
    @SerializedName("layers")
    val layers: List<LayerDto?>?
) {
    internal sealed class LayerDto {
        internal data class ImageLayerDto(
            @SerializedName("action")
            val action: ActionDto?,
            @SerializedName("source")
            val source: SourceDto?,
            @SerializedName("${"$"}type")
            val type: String?
        ) : LayerDto() {
            internal companion object {
                const val IMAGE_TYPE_JSON_NAME = "image"
            }

            internal sealed class ActionDto {

                internal data class RedirectUrlActionDto(
                    @SerializedName("intentPayload")
                    val intentPayload: String?,
                    @SerializedName("${"$"}type")
                    val type: String?,
                    @SerializedName("value")
                    val value: String?
                ) : ActionDto() {
                    internal companion object {
                        const val REDIRECT_URL_ACTION_TYPE_JSON_NAME = "redirectUrl"
                    }
                }

                internal data class PushPermissionActionDto(
                    @SerializedName("intentPayload")
                    val intentPayload: String?,
                    @SerializedName("${"$"}type")
                    val type: String?,
                ) : ActionDto() {
                    internal companion object {
                        const val PUSH_PERMISSION_TYPE_JSON_NAME = "pushPermission"
                    }
                }
            }

            internal sealed class SourceDto {
                internal data class UrlSourceDto(
                    @SerializedName("${"$"}type")
                    val type: String?,
                    @SerializedName("value")
                    val value: String?
                ) : SourceDto() {
                    internal companion object {
                        const val URL_SOURCE_JSON_NAME = "url"
                    }
                }
            }
        }

        internal data class WebViewLayerDto(
            @SerializedName("baseUrl")
            val baseUrl: String?,
            @SerializedName("contentUrl")
            val contentUrl: String?,
            @SerializedName("${"$"}type")
            val type: String?,
            @SerializedName("params")
            @JsonAdapter(WebViewParamsDeserializer::class)
            val params: Map<String, String>?,
            @SerializedName("dynamicParamsLoadingStrategy")
            val dynamicParamsLoadingStrategy: DynamicParamsLoadingStrategyDto?,
        ) : LayerDto() {
            internal companion object {
                const val WEBVIEW_TYPE_JSON_NAME = "webview"
            }

            internal data class DynamicParamsLoadingStrategyDto(
                @SerializedName("${"$"}type")
                val type: String?,
                @SerializedName("ticket")
                val ticket: TicketDto?,
                @SerializedName("operation")
                val operation: String?,
                @SerializedName("body")
                val body: JsonObject?,
                @SerializedName("successCondition")
                val successCondition: JsonObject?,
                @SerializedName("url")
                val url: String?,
                @SerializedName("params")
                val params: JsonObject?,
            ) {
                internal data class TicketDto(
                    @SerializedName("required")
                    @JsonAdapter(TicketRequiredDeserializer::class)
                    val required: Boolean?,
                    @SerializedName("timeout")
                    val timeout: String?,
                )

                internal companion object {
                    const val BY_OPERATION_TYPE_JSON_NAME = "ByOperationLoadingStrategy"
                    const val BY_URL_TYPE_JSON_NAME = "ByUrlLoadingStrategy"
                }
            }
        }
    }
}
