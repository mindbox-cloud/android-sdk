package cloud.mindbox.mobile_sdk.pushes

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.R
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxImageLoaderDefault
import cloud.mindbox.mobile_sdk.pushes.handler.image.PushImage
import cloud.mindbox.mobile_sdk.pushes.handler.image.PushImageFileStore
import io.mockk.every
import io.mockk.spyk
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    private val webp = twoFramesWebp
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

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `a square gif is saved with transparent sides, wider ones when the push has a button`() {
        val button = PushAction(uniqueKey = "button_key", text = "Button", url = null)

        val image = loader.loadPushImage(context, messageWithImage(gif))
        assertEquals(listOf(listOf(0, Color.RED, Color.RED, Color.RED, Color.RED, 0, 0)), savedFiles().map(::firstRowOfPixels))
        assertEquals(PushImageFileStore.uriFor(context, savedFiles().single()), image?.animatedImageUri)

        pushImagesDirectory.deleteRecursively()
        loader.loadPushImage(context, messageWithImage(gif, listOf(button)))
        assertEquals(listOf(listOf(0, 0, Color.RED, Color.RED, Color.RED, Color.RED, 0, 0)), savedFiles().map(::firstRowOfPixels))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `a gif whose first frame is wider than its declared canvas gets its sides from the width of the frame`() {
        val canvasWidthIndex = 6
        val gifWithNarrowCanvas = gif.copyOf().also { it[canvasWidthIndex] = 2 }

        loader.loadPushImage(context, messageWithImage(gifWithNarrowCanvas))

        assertEquals(listOf(listOf(0, Color.RED, Color.RED, Color.RED, Color.RED, 0, 0)), savedFiles().map(::firstRowOfPixels))
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `a square gif is saved as it came when the host turned central inside off`() {
        val resources = spyk(context.resources) {
            every { getBoolean(R.bool.mindbox_use_central_inside_notification_scale) } returns false
        }
        val hostContext = object : ContextWrapper(context) {
            override fun getResources(): Resources = resources
        }

        loader.loadPushImage(hostContext, messageWithImage(gif))

        assertArrayEquals(gif, savedFiles().single().readBytes())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `a gif cut inside the header of its last frame still animates and is saved as it came`() {
        val startOfFrame: Byte = 0x2C
        val cutGif = gif.copyOf(gif.size - 1) + startOfFrame

        val image = loader.loadPushImage(context, messageWithImage(cutGif))

        assertNotNull(image?.animatedImageUri)
        assertArrayEquals(cutGif, savedFiles().single().readBytes())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun `a square animated webp keeps its first frame and a content uri to the file with transparent sides`() {
        val image = loader.loadPushImage(context, messageWithImage(webp))

        val file = savedFiles().single()
        assertNotNull(image?.bitmap)
        assertEquals(PushImageFileStore.uriFor(context, file), image?.animatedImageUri)
        assertEquals("webp", file.extension)
        assertEquals(listOf(0, 0) + List(8) { Color.RED } + listOf(0, 0, 0), firstRowOfPixels(file))
    }

    @Test
    fun `an animated webp whose first frame starts or ends above 10 MiB comes back as a still image and leaves no file`() {
        val riffSizeIndex = 4
        val profileSizeIndex = 34
        val profileStart = 38
        val profileEnd = 42
        val tenMebibytes = 10_485_760
        val elevenMebibytes = 11_534_336

        listOf(tenMebibytes - profileStart, elevenMebibytes).forEach { profileSize ->
            val start = webp.copyOf(profileStart)
            ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(riffSizeIndex, webp.size - 8 - 4 + profileSize)
                .putInt(profileSizeIndex, profileSize)
            val heavyWebp = start + ByteArray(profileSize) + webp.copyOfRange(profileEnd, webp.size)

            val image = loader.loadPushImage(context, messageWithImage(heavyWebp))

            assertStillImageWithoutFile(image)
        }
    }

    @Test
    fun `an animated webp that starts late and hangs after its first frame comes back at once as a still image`() {
        val impatientLoader = MindboxImageLoaderDefault(animationDeadline = Milliseconds(200L))
        val endOfFirstFrame = 104
        val url = serveOnce { output ->
            Thread.sleep(300L)
            output.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(webp.copyOf(endOfFirstFrame))
            output.flush()
            Thread.sleep(60_000L)
        }

        val (image, elapsed) = measureTimedValue { impatientLoader.loadPushImage(context, messageWithImageUrl(url)) }

        assertStillImageWithoutFile(image)
        assertTrue("The push waited for $elapsed", elapsed < 20.seconds)
    }

    private fun setSdk(sdkInt: Int) = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdkInt)

    private fun assertStillImageWithoutFile(image: PushImage?) {
        assertNotNull(image?.bitmap)
        assertNull(image?.animatedImageUri)
        assertEquals(0, savedFiles().size)
    }

    private fun firstRowOfPixels(file: File): List<Int> {
        val bitmap = BitmapFactory.decodeFile(file.path)
        return (0 until bitmap.width).map { bitmap.getPixel(it, 0) }
    }

    private fun messageWithImage(bytes: ByteArray, pushActions: List<PushAction> = emptyList()): MindboxRemoteMessage {
        val file = File.createTempFile("push", ".image", context.filesDir).apply { writeBytes(bytes) }
        return messageWithImageUrl(file.toURI().toString(), pushActions)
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

    private fun messageWithImageUrl(
        imageUrl: String,
        pushActions: List<PushAction> = emptyList(),
    ) = MindboxRemoteMessage(
        uniqueKey = "unique_key",
        title = "Title",
        description = "Description",
        pushActions = pushActions,
        pushLink = null,
        imageUrl = imageUrl,
        payload = null,
    )
}
