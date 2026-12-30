package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import cloud.mindbox.mobile_sdk.pushes.MindboxRemoteMessage
import cloud.mindbox.mobile_sdk.pushes.handler.MessageHandlingState

@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal val canSystemAnimatePushImage: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

internal data class PushImage(
    val bitmap: Bitmap,
    val animatedImageUri: Uri? = null,
)

internal fun MindboxImageLoader.loadPushImage(
    context: Context,
    message: MindboxRemoteMessage,
    state: MessageHandlingState,
): PushImage? = when (this) {
    is MindboxImageLoaderDefault -> loadPushImage(context, message)
    is MindboxImageFileLoader -> onLoadImageFile(context, message, state)?.inputStream()?.use { input ->
        PushImageReader(context, message).read(input)
    }
    else -> onLoadImage(context, message, state)?.let(::PushImage)
}
