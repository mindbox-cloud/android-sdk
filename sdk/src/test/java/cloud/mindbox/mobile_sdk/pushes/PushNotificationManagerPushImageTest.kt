package cloud.mindbox.mobile_sdk.pushes

import android.R
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import androidx.core.os.BundleCompat
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.pushes.handler.MessageHandlingState
import cloud.mindbox.mobile_sdk.pushes.handler.MindboxMessageHandler
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxImageFailureHandler
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxImageFileLoader
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxImageLoader
import cloud.mindbox.mobile_sdk.pushes.handler.image.PushImageFileStore
import cloud.mindbox.mobile_sdk.pushes.handler.image.applyDefaultStrategy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class PushNotificationManagerPushImageTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val gifFile = File.createTempFile("push", ".gif", context.filesDir).apply { writeBytes(twoFramesGif) }
    private val gifPush = MindboxRemoteMessage(
        uniqueKey = "unique_key",
        title = "Title",
        description = "Description",
        pushActions = emptyList(),
        pushLink = null,
        imageUrl = gifFile.toURI().toString(),
        payload = null,
    )
    private val originalMessageHandler = PushNotificationManager.messageHandler

    @Before
    fun attachProvider() = attachPushImageProvider(context)

    @After
    fun restoreMessageHandler() {
        PushNotificationManager.messageHandler = originalMessageHandler
    }

    @Test
    fun `a gif push shows the saved gif by its content uri and the first frame as the large icon`() = runTest {
        val notification = notificationOfGifPush()

        val savedGif = File(context.cacheDir, "mindbox_push_images").listFiles().orEmpty().single()
        assertEquals(Icon.TYPE_URI, notification.pictureIcon?.type)
        assertEquals(PushImageFileStore.uriFor(context, savedGif), notification.pictureIcon?.uri)
        assertNotNull(notification.getLargeIcon())
    }

    @Test
    fun `a gif push deletes the gif of a push that is long gone`() = runTest {
        val twoHoursAgo = System.currentTimeMillis() - 7_200_000L
        val oldGif = PushImageFileStore.save(context, "GIF89a".byteInputStream(), "gif").apply { setLastModified(twoHoursAgo) }

        notificationOfGifPush()

        assertFalse(oldGif.exists())
    }

    @Test
    fun `an image from a loader of the host stays a still picture fitted into the push`() = runTest {
        val squareImage = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        PushNotificationManager.messageHandler = MindboxMessageHandler(
            imageLoader = object : MindboxImageLoader {
                override fun onLoadImage(
                    context: Context,
                    message: MindboxRemoteMessage,
                    state: MessageHandlingState,
                ): Bitmap = squareImage
            },
        )

        val notification = notificationOfGifPush()

        val picture = checkNotNull(notification.picture)
        assertTrue(picture.width > picture.height)
        assertNull(notification.pictureIcon)
    }

    @Test
    fun `a gif file from a loader of the host plays from a copy and stays as it was`() = runTest {
        val gifOfHost = File(context.cacheDir, "of_host.gif").apply { writeBytes(twoFramesGif) }
        PushNotificationManager.messageHandler = MindboxMessageHandler(imageLoader = fileLoaderOfHost(gifOfHost))

        val notification = notificationOfGifPush()

        val copy = File(context.cacheDir, "mindbox_push_images").listFiles().orEmpty().single()
        assertEquals(PushImageFileStore.uriFor(context, copy), notification.pictureIcon?.uri)
        assertArrayEquals(twoFramesGif, gifOfHost.readBytes())
    }

    @Test
    fun `a file that a loader of the host did not save goes to the failure handler instead of a push without a picture`() = runTest {
        PushNotificationManager.messageHandler = MindboxMessageHandler(
            imageLoader = fileLoaderOfHost(File(context.cacheDir, "not_saved.gif")),
            imageFailureHandler = MindboxImageFailureHandler.applyDefaultStrategy(
                defaultImage = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888),
            ),
        )

        assertNotNull(notificationOfGifPush().picture)
    }

    @Test
    fun `a file loader of the host gives the first frame to those who ask for a bitmap`() {
        val image = fileLoaderOfHost(gifFile).onLoadImage(context, gifPush, MessageHandlingState(1, false))

        assertEquals(4 to 4, image?.run { width to height })
        assertEquals(Color.RED, image?.getPixel(0, 0))
    }

    private fun fileLoaderOfHost(file: File) = object : MindboxImageFileLoader() {
        override fun onLoadImageFile(
            context: Context,
            message: MindboxRemoteMessage,
            state: MessageHandlingState,
        ): File = file
    }

    private val Notification.picture: Bitmap?
        get() = BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE, Bitmap::class.java)

    private val Notification.pictureIcon: Icon?
        get() = BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE_ICON, Icon::class.java)

    private suspend fun notificationOfGifPush(): Notification {
        PushNotificationManager.tryNotifyRemoteMessage(
            notificationId = 1,
            context = context,
            remoteMessage = gifPush,
            channelId = "channel",
            channelName = "Channel",
            pushSmallIcon = R.drawable.ic_dialog_info,
            channelDescription = null,
            activities = null,
            defaultActivity = Activity::class.java,
            state = MessageHandlingState(attemptNumber = 1, isMessageDisplayed = false),
        )
        return shadowOf(notificationManager).allNotifications.single()
    }
}
