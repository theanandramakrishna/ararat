package org.anandram.xwordapp

import android.widget.ListView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsAboutTest {

    @Test
    fun aboutRowShowsNameExplanationAndVersion() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val list = activity.findViewById<ListView>(R.id.settings_list)

        assertEquals(3, list.adapter.count)
        assertEquals(activity.getString(R.string.about), list.adapter.getItem(1))
        assertEquals(activity.getString(R.string.email_diagnostic_logs),
                list.adapter.getItem(2))

        list.performItemClick(list, 1, list.adapter.getItemId(1))

        val dialog = ShadowDialog.getLatestDialog()
        val message = dialog?.findViewById<TextView>(android.R.id.message)
                ?.text?.toString().orEmpty()
        assertTrue(message.contains("Greek"))
        assertTrue(message.contains("Tamil"))
        assertTrue(message.contains(BuildConfig.VERSION_NAME))
    }
}
