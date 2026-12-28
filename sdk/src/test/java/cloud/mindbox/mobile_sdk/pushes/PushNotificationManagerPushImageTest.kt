package cloud.mindbox.mobile_sdk.pushes

import android.R
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import androidx.core.os.BundleCompat
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.pushes.handler.MessageHandlingState
import cloud.mindbox.mobile_sdk.pushes.handler.MindboxMessageHandler
import cloud.mindbox.mobile_sdk.pushes.handler.image.MindboxImageLoader
import cloud.mindbox.mobile_sdk.pushes.handler.image.PushImageFileStore
import kotlinx.coroutines.test.runTest
import org.junit.After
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

    private val Notification.picture: Bitmap?
        get() = BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE, Bitmap::class.java)

    private val Notification.pictureIcon: Icon?
        get() = BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE_ICON, Icon::class.java)

    private suspend fun notificationOfGifPush(): Notification {
        PushNotificationManager.tryNotifyRemoteMessage(
            notificationId = 1,
            context = context,
            remoteMessage = MindboxRemoteMessage(
                uniqueKey = "unique_key",
                title = "Title",
                description = "Description",
                pushActions = emptyList(),
                pushLink = null,
                imageUrl = gifFile.toURI().toString(),
                payload = null,
            ),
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
