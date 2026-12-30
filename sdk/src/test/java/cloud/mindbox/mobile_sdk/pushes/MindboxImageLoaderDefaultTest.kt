package cloud.mindbox.mobile_sdk.pushes

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxImageLoaderDefault
import cloud.mindbox.mobile_sdk.pushes.handler.image.PushImage
import cloud.mindbox.mobile_sdk.pushes.handler.image.PushImageFileStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MindboxImageLoaderDefaultTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val loader = MindboxImageLoaderDefault()
    private val pushImagesDirectory = File(context.cacheDir, "mindbox_push_images")
    private val gif = twoFramesGif
    private val originalSdk = Build.VERSION.SDK_INT

    @Before
    fun attachProvider() = attachPushImageProvider(context)

    @After
    fun restoreSdk() = setSdk(originalSdk)

    @Test
    fun `a gif on android 14 keeps its first frame and a content uri to the saved file`() {
        setSdk(34)

        val image = loader.loadPushImage(context, messageWithImage(gif))

        assertNotNull(image?.bitmap)
        assertEquals(PushImageFileStore.uriFor(context, savedFiles().single()), image?.animatedImageUri)
    }

    @Test
    fun `a gif below android 14 comes back as a still image and saves nothing`() {
        setSdk(33)

        val image = loader.loadPushImage(context, messageWithImage(gif))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a png on android 14 comes back as a still image and saves nothing`() {
        val png = ByteArrayOutputStream()
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, png)

        val image = loader.loadPushImage(context, messageWithImage(png.toByteArray()))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a gif whose first frame does not decode gives no image and leaves no file`() {
        val brokenGif = "GIF89a".toByteArray() + ByteArray(32) { it.toByte() }

        val image = loader.loadPushImage(context, messageWithImage(brokenGif))

        assertNull(image)
        assertEquals(0, savedFiles().size)
    }

    @Test
    fun `a gif cut inside its first frame comes back as a still image and leaves no file`() {
        val image = loader.loadPushImage(context, messageWithImage(gif.copyOf(70)))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a gif with one frame comes back as a still image and leaves no file`() {
        val endOfFirstFrame = 74
        val endOfGif: Byte = 0x3B

        val image = loader.loadPushImage(context, messageWithImage(gif.copyOf(endOfFirstFrame) + endOfGif))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a gif in an app without the push image provider comes back as a still image and leaves no file`() {
        val hostContext = object : ContextWrapper(context) {
            override fun getPackageName() = "app.without.provider"
        }

        val image = loader.loadPushImage(hostContext, messageWithImage(gif))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a gif whose download breaks after the first frame comes back as a still image and leaves no file`() {
        val url = serveOnce { output ->
            output.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n1000\r\n".toByteArray())
            output.write(gif)
        }

        val image = loader.loadPushImage(context, messageWithImageUrl(url))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a download that breaks in its first bytes gives no image, not an error`() {
        val url = serveOnce { output ->
            output.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n1000\r\n".toByteArray())
            output.write("GIF".toByteArray())
        }

        val image = loader.loadPushImage(context, messageWithImageUrl(url))

        assertNull(image)
    }

    @Test
    fun `a gif whose download hangs comes back as a still image at the deadline and leaves no file`() {
        val impatientLoader = MindboxImageLoaderDefault(animationDeadline = Milliseconds(1_000L))
        val url = serveOnce { output ->
            output.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(gif.copyOf(100_000))
            output.flush()
            Thread.sleep(60_000L)
        }

        val (image, elapsed) = measureTimedValue { impatientLoader.loadPushImage(context, messageWithImageUrl(url)) }

        assertStillImageWithoutFile(image)
        assertTrue("The push waited for $elapsed", elapsed < 20.seconds)
    }

    @Test
    fun `the wait for the first frame counts towards the deadline, so a late gif comes back as a still image`() {
        val impatientLoader = MindboxImageLoaderDefault(animationDeadline = Milliseconds(200L))
        val url = serveOnce { output ->
            Thread.sleep(300L)
            output.write("HTTP/1.1 200 OK\r\nContent-Length: ${gif.size}\r\n\r\n".toByteArray())
            output.write(gif)
        }

        val image = impatientLoader.loadPushImage(context, messageWithImageUrl(url))

        assertStillImageWithoutFile(image)
    }

    @Test
    fun `a gif animates up to 10 MiB and comes back as a still image one byte above`() {
        val tenMebibytes = 10_485_760

        val atLimit = loader.loadPushImage(context, messageWithImage(gif.copyOf(tenMebibytes)))
        assertNotNull(atLimit?.animatedImageUri)
        assertEquals(listOf(tenMebibytes.toLong()), savedFiles().map { it.length() })

        val aboveLimit = loader.loadPushImage(context, messageWithImage(gif.copyOf(tenMebibytes + 1)))
        assertNotNull(aboveLimit?.bitmap)
        assertNull(aboveLimit?.animatedImageUri)
        assertEquals(1, savedFiles().size)
    }

    private fun setSdk(sdkInt: Int) = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdkInt)

    private fun assertStillImageWithoutFile(image: PushImage?) {
        assertNotNull(image?.bitmap)
        assertNull(image?.animatedImageUri)
        assertEquals(0, savedFiles().size)
    }

    private fun messageWithImage(bytes: ByteArray): MindboxRemoteMessage {
        val file = File.createTempFile("push", ".image", context.filesDir).apply { writeBytes(bytes) }
        return messageWithImageUrl(file.toURI().toString())
    }

    private fun serveOnce(respond: (OutputStream) -> Unit): String {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            server.use {
                it.accept().use { client ->
                    val request = client.getInputStream().bufferedReader()
                    while (!request.readLine().isNullOrEmpty()) Unit
                    runCatching { respond(client.getOutputStream()) }
                }
            }
        }
        return "http://${server.inetAddress.hostAddress}:${server.localPort}/image.gif"
    }

    private fun savedFiles(): List<File> = pushImagesDirectory.listFiles()?.toList().orEmpty()

    private fun messageWithImageUrl(imageUrl: String) = MindboxRemoteMessage(
        uniqueKey = "unique_key",
        title = "Title",
        description = "Description",
        pushActions = emptyList(),
        pushLink = null,
        imageUrl = imageUrl,
        payload = null,
    )
}
