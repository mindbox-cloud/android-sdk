package cloud.mindbox.mobile_sdk.inapp.presentation.view

import cloud.mindbox.mobile_sdk.annotations.InternalMindboxApi
import cloud.mindbox.mobile_sdk.fromJson
import cloud.mindbox.mobile_sdk.getOrNull
import cloud.mindbox.mobile_sdk.logger.mindboxLogI
import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.CancellationException
import java.util.UUID

@InternalMindboxApi
public enum class WebViewAction {
    @SerializedName("init")
    INIT,

    @SerializedName("ready")
    READY,

    @SerializedName("click")
    CLICK,

    @SerializedName("close")
    CLOSE,

    @SerializedName("hide")
    HIDE,

    @SerializedName("back")
    BACK,

    @SerializedName("log")
    LOG,

    @SerializedName("syncOperation")
    SYNC_OPERATION,

    @SerializedName("asyncOperation")
    ASYNC_OPERATION,

    @SerializedName("openLink")
    OPEN_LINK,

    @SerializedName("navigationIntercepted")
    NAVIGATION_INTERCEPTED,

    @SerializedName("localState.get")
    LOCAL_STATE_GET,

    @SerializedName("localState.set")
    LOCAL_STATE_SET,

    @SerializedName("localState.init")
    LOCAL_STATE_INIT,

    @SerializedName("haptic")
    HAPTIC,

    @SerializedName(value = "permission.request")
    PERMISSION_REQUEST,

    @SerializedName(value = "settings.open")
    SETTINGS_OPEN,

    @SerializedName("motion.start")
    MOTION_START,

    @SerializedName("motion.stop")
    MOTION_STOP,

    @SerializedName("motion.event")
    MOTION_EVENT,

    @SerializedName("filterShowableInapps")
    FILTER_SHOWABLE_INAPPS,

    @SerializedName("localState.changed")
    LOCAL_STATE_CHANGED,

    @SerializedName("contentRendered")
    CONTENT_RENDERED,

    @SerializedName("showInApp")
    SHOW_IN_APP,

    @SerializedName("initDataUpdated")
    INIT_DATA_UPDATED,

    @SerializedName("cart.changed")
    CART_CHANGED,

    @SerializedName(UNKNOWN_ACTION_WIRE_NAME)
    UNKNOWN,
}

internal const val UNKNOWN_ACTION_WIRE_NAME: String = "unknown"

@InternalMindboxApi
public sealed class BridgeMessage {
    public abstract val version: Int
    public abstract val type: String
    public abstract val action: WebViewAction
    public abstract val payload: String?
    public abstract val id: String
    public abstract val timestamp: Long

    public data class Request(
        @SerializedName("version") override val version: Int,
        @SerializedName("action") override val action: WebViewAction,
        @SerializedName("payload") override val payload: String?,
        @SerializedName("id") override val id: String,
        @SerializedName("timestamp") override val timestamp: Long,
        @SerializedName("type") override val type: String = TYPE_REQUEST,
    ) : BridgeMessage()

    public data class Response(
        @SerializedName("version") override val version: Int,
        @SerializedName("action") override val action: WebViewAction,
        @SerializedName("payload") override val payload: String?,
        @SerializedName("id") override val id: String,
        @SerializedName("timestamp") override val timestamp: Long,
        @SerializedName("type") override val type: String = TYPE_RESPONSE,
    ) : BridgeMessage()

    public data class Error(
        @SerializedName("version") override val version: Int,
        @SerializedName("action") override val action: WebViewAction,
        @SerializedName("payload") override val payload: String?,
        @SerializedName("id") override val id: String,
        @SerializedName("timestamp") override val timestamp: Long,
        @SerializedName("type") override val type: String = TYPE_ERROR,
    ) : BridgeMessage()

    public companion object {
        public const val VERSION: Int = 1
        public const val EMPTY_PAYLOAD: String = "{}"
        public const val SUCCESS_PAYLOAD: String = """{"success":true}"""
        public const val TYPE_FIELD_NAME: String = "type"
        public const val TYPE_REQUEST: String = "request"
        public const val TYPE_RESPONSE: String = "response"
        public const val TYPE_ERROR: String = "error"

        public fun createAction(action: WebViewAction, payload: String): Request =
            Request(
                id = UUID.randomUUID().toString(),
                version = VERSION,
                action = action,
                payload = payload,
                timestamp = System.currentTimeMillis(),
            )

        public fun createResponseAction(message: Request, payload: String?): Response =
            Response(
                id = message.id,
                version = VERSION,
                action = message.action,
                payload = payload,
                timestamp = System.currentTimeMillis(),
            )

        public fun createErrorAction(message: Request, payload: String?): Error =
            Error(
                id = message.id,
                version = VERSION,
                action = message.action,
                payload = payload,
                timestamp = System.currentTimeMillis(),
            )
    }
}

internal fun BridgeMessage.toLogString(hasDynamicParams: Boolean): String {
    val carriesDynamicParams = hasDynamicParams &&
        ((this is BridgeMessage.Response && action == WebViewAction.READY) ||
            (this is BridgeMessage.Request && action == WebViewAction.INIT_DATA_UPDATED))
    if (!carriesDynamicParams) return toString()
    return "${javaClass.simpleName}(action=$action, id=$id, payload=<hidden: dynamic params>)"
}

internal data class ReceivedBridgeMessage(
    val message: BridgeMessage,
    val sentAction: String?,
)

internal fun Gson.fromBridgeMessage(json: String): ReceivedBridgeMessage? {
    val envelope = fromJson<JsonObject>(json).getOrNull() ?: return null
    val payload = envelope.getOrNull("payload")
    if (payload != null && (payload.isJsonObject || payload.isJsonArray)) {
        envelope.addProperty("payload", payload.toString())
    }
    val action = envelope.getOrNull("action")
    val sentAction = action?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    val isKnown = sentAction != null && isActionWireName(sentAction)
    if (!isKnown) {
        envelope.addProperty("action", UNKNOWN_ACTION_WIRE_NAME)
    }
    val message = fromJson<BridgeMessage>(envelope).getOrNull() ?: return null
    if (message is BridgeMessage.Request && sentAction == null) {
        mindboxLogW("[WebView] Bridge: dropping a request whose action is not a name: $action")
        return null
    }
    if (!isKnown) {
        mindboxLogW("[WebView] Bridge: unknown action $action")
    }
    return ReceivedBridgeMessage(message = message, sentAction = sentAction)
}

private fun Gson.isActionWireName(name: String): Boolean = runCatching {
    val action = fromJson(JsonPrimitive(name), WebViewAction::class.java)
    action != null && toJsonTree(action).asString == name
}.getOrDefault(false)

internal fun Gson.toBridgeJson(message: BridgeMessage, sentAction: String?): String {
    if (message.action != WebViewAction.UNKNOWN || sentAction == null) return toJson(message)
    return toJson(toJsonTree(message).asJsonObject.apply { addProperty("action", sentAction) })
}

internal fun Gson.toBridgeErrorPayload(error: Throwable): String = when (error) {
    is WebViewSyncOperationException -> error.payloadJson
    else -> toJson(BridgeErrorPayload(error = error.bridgeErrorCode.wireValue))
}

private data class BridgeErrorPayload(
    @SerializedName("error")
    val error: String,
)

@InternalMindboxApi
internal typealias BridgeMessageHandler = (BridgeMessage.Request) -> String

@InternalMindboxApi
internal typealias BridgeSuspendMessageHandler = suspend (BridgeMessage.Request) -> String

internal const val NOBODY_LOOKING_ERROR: String = "Nobody is looking at this page"

internal val WebViewAction.isAcknowledgedWhenUnserved: Boolean
    get() = when (this) {
        WebViewAction.INIT,
        WebViewAction.CLICK,
        WebViewAction.CLOSE,
        WebViewAction.HIDE,
        WebViewAction.LOG,
        WebViewAction.MOTION_STOP,
        WebViewAction.CONTENT_RENDERED -> true

        else -> false
    }

internal val WebViewAction.requiresUserPresence: Boolean
    get() = when (this) {
        WebViewAction.OPEN_LINK,
        WebViewAction.SETTINGS_OPEN,
        WebViewAction.PERMISSION_REQUEST,
        WebViewAction.HAPTIC,
        WebViewAction.MOTION_START,
        WebViewAction.SHOW_IN_APP -> true

        else -> false
    }

@InternalMindboxApi
internal class WebViewActionHandlers {

    private val handlersByActionValue: MutableMap<WebViewAction, BridgeMessageHandler> = mutableMapOf()
    private val suspendHandlersByActionValue: MutableMap<WebViewAction, BridgeSuspendMessageHandler> = mutableMapOf()

    fun register(actionValue: WebViewAction, handler: BridgeMessageHandler) {
        if (handlersByActionValue.containsKey(actionValue)) {
            mindboxLogW("Handler for action $actionValue already registered")
        }
        handlersByActionValue[actionValue] = handler
    }

    fun registerSuspend(actionValue: WebViewAction, handler: BridgeSuspendMessageHandler) {
        if (suspendHandlersByActionValue.containsKey(actionValue)) {
            mindboxLogW("Suspend handler for action $actionValue already registered")
        }
        suspendHandlersByActionValue[actionValue] = handler
    }

    fun handler(actionValue: WebViewAction): BridgeMessageHandler? = handlersByActionValue[actionValue]

    fun suspendHandler(actionValue: WebViewAction): BridgeSuspendMessageHandler? =
        suspendHandlersByActionValue[actionValue]
}

internal fun WebViewActionHandlers.dispatch(
    message: BridgeMessage.Request,
    isUserPresent: Boolean,
    isAlive: () -> Boolean = { true },
    launchSuspending: (suspend () -> Unit) -> Unit,
    respond: (String) -> Unit,
    refuse: (Throwable) -> Unit,
) {
    val suspending = suspendHandler(message.action)
    val blocking = handler(message.action)
    if (suspending == null && blocking == null) {
        if (message.action.isAcknowledgedWhenUnserved) {
            mindboxLogI("[WebView] Bridge: '${message.action}' is not served on this surface, acknowledging it")
            respond(BridgeMessage.SUCCESS_PAYLOAD)
        } else {
            val code = if (message.action == WebViewAction.UNKNOWN) BridgeErrorCode.UNKNOWN_ACTION else BridgeErrorCode.NOT_SERVED
            refuse(BridgeRefusalException(code, "Action ${message.action} is not served on this surface"))
        }
        return
    }
    if (message.action.requiresUserPresence && !isUserPresent) {
        refuse(BridgeRefusalException(BridgeErrorCode.NOT_VISIBLE, NOBODY_LOOKING_ERROR))
        return
    }
    when {
        suspending != null -> launchSuspending {
            if (!isAlive()) return@launchSuspending
            runCatching { suspending(message) }
                .onSuccess(respond)
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    refuse(error)
                }
        }

        blocking != null -> runCatching { blocking(message) }.fold(respond, refuse)
    }
}
