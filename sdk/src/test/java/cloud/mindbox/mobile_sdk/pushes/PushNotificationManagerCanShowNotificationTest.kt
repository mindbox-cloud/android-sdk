package cloud.mindbox.mobile_sdk.pushes

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.logger.MindboxLoggerImpl
import cloud.mindbox.mobile_sdk.utils.mockLogger
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
internal class PushNotificationManagerCanShowNotificationTest {

    private companion object {
        const val CHANNEL_ID = "channel"
        const val TURNED_OFF_CHANNEL_ID = "turned_off_channel"
        const val GROUP_ID = "group"
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Before
    fun setUp() {
        mockLogger()
    }

    @After
    fun tearDown() {
        unmockkObject(MindboxLoggerImpl)
    }

    @Test
    fun `a push can be shown in a channel that is not created yet`() {
        assertCanBeShown(CHANNEL_ID)
    }

    @Test
    fun `a push can be shown in a channel the user left on`() {
        createChannel(NotificationManager.IMPORTANCE_HIGH)

        assertCanBeShown(CHANNEL_ID)
    }

    @Test
    fun `a push can be shown in a channel the user made silent`() {
        createChannel(NotificationManager.IMPORTANCE_MIN)

        assertCanBeShown(CHANNEL_ID)
    }

    @Test
    fun `a push cannot be shown in a channel the user turned off`() {
        createChannel(NotificationManager.IMPORTANCE_NONE)

        assertCannotBeShown(CHANNEL_ID, turnedOff = "the channel $CHANNEL_ID")
    }

    @Test
    fun `a push cannot be shown in a channel whose group the user turned off`() {
        createGroup(isBlocked = true)
        createChannel(NotificationManager.IMPORTANCE_HIGH, groupId = GROUP_ID)

        assertCannotBeShown(CHANNEL_ID, turnedOff = "the group $GROUP_ID of the channel $CHANNEL_ID")
    }

    @Test
    fun `a push can be shown in a channel whose group the user left on`() {
        createGroup(isBlocked = false)
        createChannel(NotificationManager.IMPORTANCE_HIGH, groupId = GROUP_ID)

        assertCanBeShown(CHANNEL_ID)
    }

    @Test
    fun `a push cannot be shown while the notifications of the app are turned off`() {
        createChannel(NotificationManager.IMPORTANCE_HIGH)
        shadowOf(notificationManager).setNotificationsEnabled(false)

        assertCannotBeShown(CHANNEL_ID, turnedOff = "the app")
        assertCannotBeShown(null, turnedOff = "the app")
    }

    @Test
    fun `without a channel id only the notifications of the app decide, even when a channel is turned off`() {
        createChannel(NotificationManager.IMPORTANCE_NONE)

        assertCanBeShown(null)
    }

    @Test
    @Config(sdk = [25])
    fun `before Android 8 only the notifications of the app decide whether a push can be shown`() {
        assertCanBeShown(CHANNEL_ID)

        shadowOf(notificationManager).setNotificationsEnabled(false)

        assertCannotBeShown(CHANNEL_ID, turnedOff = "the app")
    }

    @Test
    @Config(sdk = [27])
    fun `on Android 8 a push can be shown in a channel of a group and cannot be shown in a channel turned off`() {
        notificationManager.createNotificationChannelGroup(NotificationChannelGroup(GROUP_ID, "Group"))
        createChannel(NotificationManager.IMPORTANCE_HIGH, groupId = GROUP_ID)
        createChannel(NotificationManager.IMPORTANCE_NONE, groupId = GROUP_ID, id = TURNED_OFF_CHANNEL_ID)

        assertCanBeShown(CHANNEL_ID)
        assertCannotBeShown(TURNED_OFF_CHANNEL_ID, turnedOff = "the channel $TURNED_OFF_CHANNEL_ID")
    }

    @Test
    fun `a push counts as shown when the notification settings cannot be read`() {
        val brokenContext = mockk<Context> {
            every { getSystemService(any<String>()) } throws SecurityException()
        }

        assertTrue(PushNotificationManager.canShowNotification(brokenContext, CHANNEL_ID))
        verify(exactly = 1) { MindboxLoggerImpl.e(any(), any(), any()) }
    }

    private fun assertCanBeShown(channelId: String?) {
        assertTrue(PushNotificationManager.canShowNotification(context, channelId))
        verify(exactly = 0) { MindboxLoggerImpl.e(any(), any(), any()) }
        verify(exactly = 0) { MindboxLoggerImpl.i(any(), match<String> { it.startsWith("Notifications of") }) }
    }

    private fun assertCannotBeShown(channelId: String?, turnedOff: String) {
        assertFalse(PushNotificationManager.canShowNotification(context, channelId))
        verify { MindboxLoggerImpl.i(any(), "Notifications of $turnedOff are turned off") }
    }

    private fun createChannel(importance: Int, groupId: String? = null, id: String = CHANNEL_ID) {
        notificationManager.createNotificationChannel(
            NotificationChannel(id, "Channel", importance).apply { group = groupId }
        )
    }

    private fun createGroup(isBlocked: Boolean) {
        val group = NotificationChannelGroup(GROUP_ID, "Group")
        ReflectionHelpers.callInstanceMethod<Unit>(
            group,
            "setBlocked",
            ClassParameter.from(Boolean::class.javaPrimitiveType, isBlocked),
        )
        notificationManager.createNotificationChannelGroup(group)
    }
}
