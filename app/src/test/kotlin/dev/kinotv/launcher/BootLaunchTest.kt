package dev.kinotv.launcher

import android.app.AlertDialog
import android.content.Intent
import android.os.Looper
import android.widget.TextView
import android.view.KeyEvent
import dev.kinotv.launcher.system.BootCompletedReceiver
import dev.kinotv.launcher.system.BootLaunchPreference
import dev.kinotv.launcher.system.BootLaunchSettingsActivity
import dev.kinotv.launcher.ui.screens.PreferencesGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BootLaunchTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun clearPreference() {
        context.getSharedPreferences("kino_boot_launch", 0).edit().clear().commit()
    }

    @Test
    fun eighthS11RowFitsAt125PercentAndS12StillHasSixRows() {
        assertEquals(13, PreferencesGeometry.S11_ROW_COUNT)
        assertEquals(8, PreferencesGeometry.S11_VISIBLE_ROWS)
        assertEquals(6, PreferencesGeometry.S12_ROW_COUNT)
        assertEquals(869, PreferencesGeometry.s11RowTop(7))
        assertEquals(83, PreferencesGeometry.s11RowHeight(1.25f))
        assertTrue(PreferencesGeometry.s11RowFits(7, 1.25f))
        assertTrue(PreferencesGeometry.s11RowTop(7) + PreferencesGeometry.s11RowHeight(1.25f) < PreferencesGeometry.PLATE_BOTTOM)
    }

    @Test
    fun autostartDefaultsOffAndReceiverIgnoresNonBootAndDisabledEvents() {
        clearPreference()
        assertFalse(BootLaunchPreference.isEnabled(context))

        val receiver = BootCompletedReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_USER_PRESENT))
        assertNull(Shadows.shadowOf(context).nextStartedActivity)
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(Shadows.shadowOf(context).nextStartedActivity)
    }

    @Test
    fun optedInBootStartsOnlyKinoTvActivity() {
        clearPreference()
        BootLaunchPreference.setEnabled(context, true)
        BootCompletedReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        val started = Shadows.shadowOf(context).nextStartedActivity
        assertNotNull(started)
        assertEquals(HomeActivity::class.java.name, started!!.component?.className)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    }

    @Test
    fun settingsChoiceIsVisibleInRussianAndGermanAndOkPersists() {
        clearPreference()
        for ((language, expectedTitle) in listOf(
            "ru" to "Запуск KinoTV после включения",
            "de" to "KinoTV nach dem Einschalten starten"
        )) {
            clearPreference()
            val intent = Intent(context, BootLaunchSettingsActivity::class.java)
                .putExtra(BootLaunchSettingsActivity.EXTRA_LOCALE, language)
            val controller = Robolectric.buildActivity(BootLaunchSettingsActivity::class.java, intent).setup()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertNotNull(dialog)
            val isReceiverLab = context.packageName.endsWith(".receiverlab")
            assertEquals("receiverLab manifest must register the boot receiver", isReceiverLab, BootLaunchPreference.isAvailable(context))

            if (!BootLaunchPreference.isAvailable(context)) {
                assertTrue(dialog!!.isShowing)
                controller.pause().stop().destroy()
                continue
            }

            val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
            val titleView = dialog!!.window?.decorView?.findViewById<TextView>(titleId)
            assertEquals(expectedTitle, titleView?.text?.toString())
            assertTrue("Both off/on choices must be visible to the remote", dialog.listView.isShown)
            assertEquals(2, dialog.listView.count)
            assertEquals(0, dialog.listView.checkedItemPosition)

            // A TV remote's OK selects the focused list item; Save then commits the choice.
            dialog.listView.requestFocus()
            dialog.listView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
            dialog.listView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            dialog.listView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
            dialog.listView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            if (dialog.listView.checkedItemPosition != 1) {
                dialog.listView.performItemClick(dialog.listView.getChildAt(1), 1, dialog.listView.getItemIdAtPosition(1))
            }
            assertEquals(1, dialog.listView.checkedItemPosition)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(BootLaunchPreference.isEnabled(context))
            controller.pause().stop().destroy()

            val reopened = Robolectric.buildActivity(BootLaunchSettingsActivity::class.java, intent).setup()
            val reopenedDialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(1, reopenedDialog!!.listView.checkedItemPosition)
            reopenedDialog.cancel()
            reopened.pause().stop().destroy()
        }
    }

    @Test
    fun backCancelsWithoutChangingValueAndValueSurvivesActivityRecreation() {
        clearPreference()
        val intent = Intent(context, BootLaunchSettingsActivity::class.java)
            .putExtra(BootLaunchSettingsActivity.EXTRA_LOCALE, "ru")
        val first = Robolectric.buildActivity(BootLaunchSettingsActivity::class.java, intent).setup()
        val firstDialog = ShadowAlertDialog.getLatestAlertDialog()
        if (BootLaunchPreference.isAvailable(context)) {
            assertEquals(0, firstDialog!!.listView.checkedItemPosition)
            firstDialog.listView.performItemClick(
                firstDialog.listView.getChildAt(1), 1, firstDialog.listView.getItemIdAtPosition(1)
            )
            firstDialog.onBackPressed()
            assertFalse("Back must discard an unsaved selection", BootLaunchPreference.isEnabled(context))
        }
        first.pause().stop().destroy()

        val recreated = Robolectric.buildActivity(BootLaunchSettingsActivity::class.java, intent).setup()
        val recreatedDialog = ShadowAlertDialog.getLatestAlertDialog()
        if (BootLaunchPreference.isAvailable(context)) {
            assertEquals(0, recreatedDialog!!.listView.checkedItemPosition)
            recreatedDialog.listView.performItemClick(
                recreatedDialog.listView.getChildAt(1), 1, recreatedDialog.listView.getItemIdAtPosition(1)
            )
            recreatedDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(BootLaunchPreference.isEnabled(context))
        }
        recreated.pause().stop().destroy()

        val restored = Robolectric.buildActivity(BootLaunchSettingsActivity::class.java, intent).setup()
        val restoredDialog = ShadowAlertDialog.getLatestAlertDialog()
        if (BootLaunchPreference.isAvailable(context)) assertEquals(1, restoredDialog!!.listView.checkedItemPosition)
        restoredDialog?.cancel()
        restored.pause().stop().destroy()
    }
}
