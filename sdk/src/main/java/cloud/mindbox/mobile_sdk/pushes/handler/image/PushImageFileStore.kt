package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.os.BundleCompat
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.Timestamp
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

internal object PushImageFileStore {

    const val MAX_BYTES = 10 * 1024 * 1024
    private const val DIRECTORY = "mindbox_push_images"
    private const val AUTHORITY_SUFFIX = ".mindbox.pushimages"
    private val staleAfter = Milliseconds(3_600_000L)

    fun save(context: Context, input: InputStream, fileExtension: String): File {
        val directory = File(context.cacheDir, DIRECTORY).apply { mkdirs() }
        val file = File(directory, "${UUID.randomUUID()}.$fileExtension")
        return runCatching {
            file.outputStream().use { output -> input.copyWithinLimit(output) }
            file
        }.onFailure { file.delete() }.getOrThrow()
    }

    private fun InputStream.copyWithinLimit(output: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var copied = 0
        while (true) {
            val count = read(buffer)
            if (count < 0) return
            copied += count
            if (copied > MAX_BYTES) throw IOException("The image is larger than $MAX_BYTES bytes")
            output.write(buffer, 0, count)
        }
    }

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)

    @RequiresApi(Build.VERSION_CODES.S)
    fun removeStale(context: Context, activeNotifications: List<Notification>, now: Timestamp) {
        val authority = context.packageName + AUTHORITY_SUFFIX
        val shownFileNames = activeNotifications
            .mapNotNull { BundleCompat.getParcelable(it.extras, Notification.EXTRA_PICTURE_ICON, Icon::class.java) }
            .filter { it.type == Icon.TYPE_URI && it.uri.authority == authority }
            .mapNotNull { it.uri.lastPathSegment }
            .toSet()
        File(context.cacheDir, DIRECTORY).listFiles()
            ?.filter { it.name !in shownFileNames && now.ms - it.lastModified() > staleAfter.interval }
            ?.forEach { it.delete() }
    }
}
