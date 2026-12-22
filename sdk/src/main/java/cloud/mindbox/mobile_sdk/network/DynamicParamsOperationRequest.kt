package cloud.mindbox.mobile_sdk.network

import androidx.annotation.VisibleForTesting
import cloud.mindbox.mobile_sdk.logger.mindboxLogD
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.MindboxRequest
import cloud.mindbox.mobile_sdk.utils.loggingRunCatching
import com.android.volley.DefaultRetryPolicy
import com.android.volley.NetworkResponse
import com.android.volley.Response
import com.android.volley.toolbox.HttpHeaderParser
import com.android.volley.toolbox.StringRequest
import java.nio.charset.Charset

internal class DynamicParamsOperationRequest(
    url: String,
    private val body: String,
    private val configuration: Configuration,
    timeout: Milliseconds,
    listener: Response.Listener<String>,
    errorListener: Response.ErrorListener,
) : StringRequest(Method.POST, url, listener, errorListener) {

    init {
        setShouldCache(false)
        retryPolicy = DefaultRetryPolicy(timeout.interval.toInt(), MAX_RETRIES, DefaultRetryPolicy.DEFAULT_BACKOFF_MULT)
    }

    override fun getHeaders(): MutableMap<String, String> = MindboxRequest.buildHeaders(configuration)

    override fun getBodyContentType(): String = BODY_CONTENT_TYPE

    override fun getBody(): ByteArray = body.toByteArray(Charsets.UTF_8)

    @VisibleForTesting(otherwise = VisibleForTesting.PROTECTED)
    public override fun parseNetworkResponse(response: NetworkResponse): Response<String> {
        loggingRunCatching {
            mindboxLogD("<--- ${response.statusCode} $url in ${response.networkTimeMs} ms, ${response.data?.size ?: 0} bytes")
        }
        val charset = Charset.forName(HttpHeaderParser.parseCharset(response.headers, DEFAULT_RESPONSE_CHARSET))
        return Response.success(
            String(response.data ?: ByteArray(0), charset),
            HttpHeaderParser.parseCacheHeaders(response),
        )
    }

    private companion object {
        const val MAX_RETRIES = 0
        const val BODY_CONTENT_TYPE = "application/json; charset=utf-8"
        const val DEFAULT_RESPONSE_CHARSET = "UTF-8"
    }
}
