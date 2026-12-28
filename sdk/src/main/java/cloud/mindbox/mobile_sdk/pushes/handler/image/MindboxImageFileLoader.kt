package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import cloud.mindbox.mobile_sdk.pushes.MindboxRemoteMessage
import cloud.mindbox.mobile_sdk.pushes.handler.MessageHandlingState
import java.io.File

/**
 * Image loader that returns the image as a file, so that a GIF or an animated WebP can play in the notification.
 *
 * Extend it instead of implementing [MindboxImageLoader] when the app downloads push images with its own library
 * and animated images have to play. The animation plays in the expanded notification on Android 14 and later.
 * On earlier versions, and when the file is larger than 10 MiB or the system cannot animate it,
 * the notification shows the first frame. Android 7 and earlier cannot read an animated WebP:
 * there the message is displayed without image.
 *
 * Example with Glide:
 *
 *  class GlideImageFileLoader : MindboxImageFileLoader() {
 *
 *      override fun onLoadImageFile(
 *          context: Context,
 *          message: MindboxRemoteMessage,
 *          state: MessageHandlingState,
 *      ): File? {
 *          val url = message.imageUrl?.takeIf { it.isNotBlank() } ?: return null
 *          val glide = Glide.with(context)
 *          val target = glide.asFile().load(url).submit()
 *          return try {
 *              target.get(10, TimeUnit.SECONDS)
 *          } finally {
 *              glide.clear(target)
 *          }
 *      }
 *  }
 *
 * @see MindboxImageLoader.Companion.default
 */
public abstract class MindboxImageFileLoader : MindboxImageLoader {

    /**
     * Loading an image from a message to a file
     *
     * Called on a background thread. The SDK does not limit the time of the call. Push services give an app
     * about 20 seconds to handle a message, so limit the download yourself.
     *
     * The SDK makes a copy of an animated image and never changes or deletes the returned file,
     * so a file from the cache of an image library is fine. Keep it until the notification is shown.
     *
     * Called for every message. In a message without image [MindboxRemoteMessage.imageUrl] is null or empty: return null.
     *
     * @param context Android context
     * @param message Notification message
     * @param state Current state of message handling
     *
     * @return File with the image or null.
     * If the file is null, then the message will be displayed without image
     *
     * @throws Throwable If an exception is thrown or the file does not exist,
     * the error will be passed to [MindboxImageFailureHandler]
     */
    public abstract fun onLoadImageFile(
        context: Context,
        message: MindboxRemoteMessage,
        state: MessageHandlingState,
    ): File?

    /**
     * Returns the first frame of the file from [onLoadImageFile]
     */
    final override fun onLoadImage(
        context: Context,
        message: MindboxRemoteMessage,
        state: MessageHandlingState,
    ): Bitmap? = onLoadImageFile(context, message, state)?.inputStream()?.use(BitmapFactory::decodeStream)
}
