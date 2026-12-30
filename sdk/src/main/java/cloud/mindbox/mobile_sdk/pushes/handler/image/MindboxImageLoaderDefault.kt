package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import androidx.annotation.RequiresApi
import cloud.mindbox.mobile_sdk.R
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.pushes.MindboxRemoteMessage
import cloud.mindbox.mobile_sdk.pushes.handler.MessageHandlingState
import cloud.mindbox.mobile_sdk.utils.getImageHeightInPixels
import cloud.mindbox.mobile_sdk.utils.imageWidthInPixels
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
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
        private val GIF_SIGNATURES = setOf("GIF87a", "GIF89a")
        private const val GIF_SIGNATURE_LENGTH = 6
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
        return connection.getInputStream().buffered().use { input ->
            val isAnimatedImage = canSystemAnimatePushImage && runCatching { input.startsWithGifSignature() }
                .onFailure { MindboxLoggerImpl.w(this, "The image broke off in its first bytes, the push goes without it", it) }
                .getOrElse { return@use null }
            if (isAnimatedImage) {
                loadAnimatedImage(context, message, connection, input, deadline)
            } else {
                BitmapFactory.decodeStream(input)?.let(::PushImage)
            }
        }.also { MindboxLoggerImpl.d(this, "Image successfully decoded, image=$it") }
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

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun loadAnimatedImage(
        context: Context,
        message: MindboxRemoteMessage,
        connection: URLConnection,
        input: InputStream,
        deadline: TimeMark,
    ): PushImage? {
        val recording = RecordingInputStream(input, limit = PushImageFileStore.MAX_BYTES + 1)
        val firstFrame = BitmapFactory.decodeStream(recording) ?: return null
        val animatedImageUri = runCatching {
            val downloaded = connection.disconnectingAt(deadline) { PushImageFileStore.save(context, recording.replay()) }
            val file = fitIntoPush(context, message, firstFrame, downloaded)
            runCatching {
                file.requireSystemAnimates()
                PushImageFileStore.uriFor(context, file)
            }.onFailure { file.delete() }.getOrThrow()
        }.onFailure { MindboxLoggerImpl.w(this, "GIF does not animate, the push shows its first frame", it) }
        return PushImage(bitmap = firstFrame, animatedImageUri = animatedImageUri.getOrNull())
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun File.requireSystemAnimates() {
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(this)) { decoder, _, _ ->
            decoder.setTargetSize(1, 1)
        }
        if (drawable !is AnimatedImageDrawable) throw IOException("The system sees one frame in the file")
    }

    private fun fitIntoPush(
        context: Context,
        message: MindboxRemoteMessage,
        firstFrame: Bitmap,
        file: File,
    ): File {
        if (!context.resources.getBoolean(R.bool.mindbox_use_central_inside_notification_scale)) return file
        return runCatching {
            val gif = file.readBytes()
            val hasNewSides = GifPadding.addTransparentSides(
                gif = gif,
                imageWidth = firstFrame.width,
                imageHeight = firstFrame.height,
                areaWidth = imageWidthInPixels,
                areaHeight = getImageHeightInPixels(message.pushActions.isNotEmpty(), message.title.length),
            )
            if (hasNewSides) PushImageFileStore.save(context, gif.inputStream()).also { file.delete() } else file
        }.onFailure { MindboxLoggerImpl.w(this, "GIF keeps its proportions, the system may crop it", it) }
            .getOrDefault(file)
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

    private fun BufferedInputStream.startsWithGifSignature(): Boolean {
        mark(GIF_SIGNATURE_LENGTH)
        val signature = CharArray(GIF_SIGNATURE_LENGTH) { read().toChar() }.concatToString()
        reset()
        return signature in GIF_SIGNATURES
    }

    override fun toString(): String {
        return "DefaultLoader"
    }
}
