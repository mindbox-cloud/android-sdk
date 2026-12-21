package cloud.mindbox.mobile_sdk.network

import cloud.mindbox.mobile_sdk.Mindbox
import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.logger.mindboxLogD
import cloud.mindbox.mobile_sdk.models.MindboxRequest
import cloud.mindbox.mobile_sdk.models.withMaskedTrackingIds
import cloud.mindbox.mobile_sdk.utils.LoggingExceptionHandler
import com.android.volley.Request
import com.android.volley.RequestQueue
import com.android.volley.VolleyLog
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal class MindboxServiceGenerator(private val requestQueue: RequestQueue) {

    init {
        LoggingExceptionHandler.runCatching {
            VolleyLog.DEBUG = MindboxDI.appModule.isDebug()
            Mindbox.mindboxScope.launch {
                bindRequestQueueWithMindboxScope()
            }
        }
    }

    private suspend fun bindRequestQueueWithMindboxScope() =
        suspendCancellableCoroutine<Unit> { continuation ->
            continuation.invokeOnCancellation {
                requestQueue.cancelAll { request ->
                    request !is WebViewContentRequest && request !is DynamicParamsFileRequest && request !is PushDeliveredRequest
                }
            }
        }

    internal fun addToRequestQueue(request: MindboxRequest) = LoggingExceptionHandler.runCatching {
        requestQueue.let { requestQueue ->
            requestQueue.add(request)
            logMindboxRequest(request)
        }
    }

    internal fun addToRequestQueue(request: Request<*>) = LoggingExceptionHandler.runCatching {
        requestQueue.add(request)
        mindboxLogD(
            """
            ---> Method: ${request.method} ${request.url}
            ---> End of request
            """.trimIndent()
        )
    }

    private fun logMindboxRequest(request: MindboxRequest) {
        LoggingExceptionHandler.runCatching {
            val builder = StringBuilder()
            builder.appendLine("---> Method: ${request.methodType} ${request.fullUrl}")
            builder.appendLine(request.headers
                .map { (key, value) -> "$key: $value" }
                .joinToString(separator = System.getProperty("line.separator") ?: "\n"))
            request.jsonRequest?.let { body -> builder.appendLine(body.toString().withMaskedTrackingIds()) }
            builder.append("---> End of request")

            mindboxLogD(builder.toString())
        }
    }
}
