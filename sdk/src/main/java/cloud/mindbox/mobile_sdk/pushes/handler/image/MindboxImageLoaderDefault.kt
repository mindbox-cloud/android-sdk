package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.pushes.MindboxRemoteMessage
import cloud.mindbox.mobile_sdk.pushes.handler.MessageHandlingState
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.util.Timer
import kotlin.concurrent.schedule
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Default image loading implementation
 */
public fun MindboxImageLoader.Companion.default(): MindboxImageLoader = DefaultLoader

private val DefaultLoader: MindboxImageLoader = MindboxImageLoaderDefault()

internal class MindboxImageLoaderDefault(
    private val animationDeadline: Milliseconds = Milliseconds(10_000L),
) : MindboxImageLoader {

    companion object {

        private const val IMAGE_CONNECTION_TIMEOUT = 30_000
    }

    override fun onLoadImage(
        context: Context,
        message: MindboxRemoteMessage,
        state: MessageHandlingState,
    ): Bitmap? {
        val connection = openConnection(message) ?: return null
        val bitmap = connection.getInputStream().use(BitmapFactory::decodeStream)
        MindboxLoggerImpl.d(this, "Image successfully decoded, bitmap=$bitmap")
        return bitmap
    }

    fun loadPushImage(context: Context, message: MindboxRemoteMessage): PushImage? {
        val deadline = TimeSource.Monotonic.markNow() + animationDeadline.interval.milliseconds
        val connection = openConnection(message) ?: return null
        return connection.getInputStream().use { input ->
            PushImageReader(context, message).read(input) { save -> connection.disconnectingAt(deadline, save) }
        }
    }

    private fun openConnection(message: MindboxRemoteMessage): URLConnection? {
        val imageUrl = message.imageUrl
        val logMessage = buildString {
            append("Image loading started, imageUrl=")
            append(imageUrl)
            if (imageUrl.isNullOrBlank()) {
                append(" (Image upload is not required)")
            }
        }
        MindboxLoggerImpl.d(this, logMessage)
        if (imageUrl.isNullOrBlank()) return null
        return URL(imageUrl).openConnection().apply {
            readTimeout = IMAGE_CONNECTION_TIMEOUT
            connectTimeout = IMAGE_CONNECTION_TIMEOUT
        }
    }

    private fun <T> URLConnection.disconnectingAt(deadline: TimeMark, block: () -> T): T {
        val timeLeft = -deadline.elapsedNow()
        if (!timeLeft.isPositive()) throw SocketTimeoutException("The first frame took all the time for the image")
        val timer = Timer(true)
        timer.schedule(timeLeft.inWholeMilliseconds) {
            runCatching { (this@disconnectingAt as? HttpURLConnection)?.disconnect() }
        }
        return try {
            block()
        } finally {
            timer.cancel()
        }
    }

    override fun toString(): String {
        return "DefaultLoader"
    }
}
