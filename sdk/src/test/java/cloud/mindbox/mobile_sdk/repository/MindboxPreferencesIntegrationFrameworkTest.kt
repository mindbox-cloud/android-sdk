package cloud.mindbox.mobile_sdk.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cloud.mindbox.mobile_sdk.managers.SharedPreferencesManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
internal class MindboxPreferencesIntegrationFrameworkTest {

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("preferences", Context.MODE_PRIVATE).edit().clear().apply()
        SharedPreferencesManager.with(context)
    }

    @Test
    fun `stored integration framework is absent by default`() {
        assertNull(MindboxPreferences.integrationFramework)
    }

    @Test
    fun `storing null clears the stored integration framework`() {
        MindboxPreferences.integrationFramework = "flutter/3.47.8; mindbox-flutter/2.16.0"
        assertEquals("flutter/3.47.8; mindbox-flutter/2.16.0", MindboxPreferences.integrationFramework)

        MindboxPreferences.integrationFramework = null

        assertNull(MindboxPreferences.integrationFramework)
    }
}
