package cloud.mindbox.mobile_sdk.pushes

import android.content.Context
import android.content.pm.PackageManager
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxPushImageProvider
import org.robolectric.Robolectric

internal fun attachPushImageProvider(context: Context) {
    val authority = "${context.packageName}.mindbox.pushimages"
    val providerInfo = checkNotNull(context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA))
    Robolectric.buildContentProvider(MindboxPushImageProvider::class.java).create(providerInfo)
}
