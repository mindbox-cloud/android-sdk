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
import cloud.mindbox.mobile_sdk.pushes.MindboxRemoteMessage
import cloud.mindbox.mobile_sdk.utils.getImageHeightInPixels
import cloud.mindbox.mobile_sdk.utils.imageWidthInPixels
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

internal class PushImageReader(
    private val context: Context,
    private val message: MindboxRemoteMessage,
) {

    fun read(input: InputStream, savingAnimation: (save: () -> File) -> File = { save -> save() }): PushImage? {
        val bufferedInput = input.buffered()
        val image = if (canSystemAnimatePushImage) {
            readPossiblyAnimatedImage(bufferedInput, savingAnimation)
        } else {
            readStillImage(bufferedInput)
        }
        MindboxLoggerImpl.d(this, "Image successfully decoded, image=$image")
        return image
    }

    private fun readStillImage(input: InputStream): PushImage? = BitmapFactory.decodeStream(input)?.let(::PushImage)

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun readPossiblyAnimatedImage(
        input: BufferedInputStream,
        savingAnimation: (save: () -> File) -> File,
    ): PushImage? {
        val header = runCatching { input.peekHeader() }
            .onFailure { MindboxLoggerImpl.w(this, "The image broke off in its first bytes, the push goes without it", it) }
            .getOrNull() ?: return null
        val format = AnimatedImageFormat.fromHeader(header) ?: return readStillImage(input)
        val recording = RecordingInputStream(input, limit = PushImageFileStore.MAX_BYTES + 1)
        val firstFrame = when (format) {
            AnimatedImageFormat.GIF -> BitmapFactory.decodeStream(recording)
            AnimatedImageFormat.WEBP -> {
                val image = recording.readWebpToEndOfFirstFrame(PushImageFileStore.MAX_BYTES)
                    ?: return readStillImage(recording.replay())
                BitmapFactory.decodeStream(image.inputStream())
            }
        } ?: return null
        val animatedImageUri = runCatching {
            val saved = savingAnimation { PushImageFileStore.save(context, recording.replay(), format.fileExtension) }
            val file = fitIntoPush(format, firstFrame, saved)
            runCatching {
                file.requireSystemAnimates()
                PushImageFileStore.uriFor(context, file)
            }.onFailure { file.delete() }.getOrThrow()
        }.onFailure { MindboxLoggerImpl.w(this, "$format does not animate, the push shows its first frame", it) }
        return PushImage(bitmap = firstFrame, animatedImageUri = animatedImageUri.getOrNull())
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun File.requireSystemAnimates() {
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(this)) { decoder, _, _ ->
            decoder.setTargetSize(1, 1)
        }
        if (drawable !is AnimatedImageDrawable) throw IOException("The system sees one frame in the file")
    }

    private fun fitIntoPush(format: AnimatedImageFormat, firstFrame: Bitmap, file: File): File {
        if (!context.resources.getBoolean(R.bool.mindbox_use_central_inside_notification_scale)) return file
        return runCatching {
            val image = file.readBytes()
            val hasNewSides = format.padding.addTransparentSides(
                image = image,
                imageWidth = firstFrame.width,
                imageHeight = firstFrame.height,
                areaWidth = imageWidthInPixels,
                areaHeight = getImageHeightInPixels(message.pushActions.isNotEmpty(), message.title.length),
            )
            if (!hasNewSides) return file
            PushImageFileStore.save(context, image.inputStream(), format.fileExtension).also { file.delete() }
        }.onFailure { MindboxLoggerImpl.w(this, "$format keeps its proportions, the system may crop it", it) }
            .getOrDefault(file)
    }

    private fun BufferedInputStream.peekHeader(): String {
        mark(AnimatedImageFormat.HEADER_SIZE)
        val header = CharArray(AnimatedImageFormat.HEADER_SIZE) { read().toChar() }.concatToString()
        reset()
        return header
    }
}
