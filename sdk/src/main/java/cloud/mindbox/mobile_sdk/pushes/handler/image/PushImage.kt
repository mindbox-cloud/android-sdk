package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast

@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal val canSystemAnimatePushImage: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

internal data class PushImage(
    val bitmap: Bitmap,
    val animatedImageUri: Uri? = null,
)
