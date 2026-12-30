package cloud.mindbox.mobile_sdk.pushes.handler.image

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val FILE_HEADER_SIZE = 12
private const val CHUNK_HEADER_SIZE = 8
private const val CHUNK_SIZE_INDEX = 4
private const val FRAME_CHUNK = "ANMF"

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun InputStream.readWebpToEndOfFirstFrame(limit: Int): ByteArray? {
    val image = ByteArrayOutputStream()
    runCatching {
        image.write(readNBytes(FILE_HEADER_SIZE))
        do {
            if (image.size() + CHUNK_HEADER_SIZE > limit) return null
            val chunkHeader = readNBytes(CHUNK_HEADER_SIZE)
            image.write(chunkHeader)
            val chunkSize = ByteBuffer.wrap(chunkHeader).order(ByteOrder.LITTLE_ENDIAN).getInt(CHUNK_SIZE_INDEX)
            if (chunkSize > limit - image.size()) return null
            image.write(readNBytes(chunkSize + chunkSize % 2))
        } while (!chunkHeader.decodeToString().startsWith(FRAME_CHUNK))
    }
    return image.toByteArray()
}
