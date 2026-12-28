package cloud.mindbox.mobile_sdk.pushes.handler.image

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.SequenceInputStream

internal class RecordingInputStream(
    private val source: InputStream,
    private val limit: Int,
) : InputStream() {

    private val recorded = ByteArrayOutputStream()

    fun replay(): InputStream = SequenceInputStream(recorded.toByteArray().inputStream(), source)

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = source.read(buffer, offset, length)
        if (count > 0) recorded.write(buffer, offset, minOf(count, limit - recorded.size()))
        return count
    }
}
