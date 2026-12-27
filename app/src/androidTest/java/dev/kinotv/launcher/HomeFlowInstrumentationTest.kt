package dev.kinotv.launcher

import android.view.KeyEvent
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kinotv.core.model.RouteId
import dev.kinotv.launcher.ui.StageLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented UI test suite compiled via :app:assembleDebugAndroidTest.
 * Executed only on an explicitly selected API 28 emulator — NEVER on physical Fire TV.
 */
@RunWith(AndroidJUnit4::class)
class HomeFlowInstrumentationTest {

    @Test
    fun launchCompleteOnboardingNavigateDockAndVerifyCancelGuard() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertNotNull(content)
                val stage = content.getChildAt(0) as? StageLayout
                assertNotNull("Root child must be StageLayout", stage)
                val storeField = HomeActivity::class.java.getDeclaredField("store").apply { isAccessible = true }
                val store = storeField.get(activity) as Store

                val bounds = stage!!.exportVirtualBounds()
                assertTrue("Stage should export visible node bounds", bounds.isNotEmpty())

                // Step through S01 if not yet onboarded
                if (store.state.top.id == RouteId.S01) {
                    repeat(3) {
                        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                    }
                }

                // Verify D-pad right moves focus on S02 when on home
                if (store.state.top.id == RouteId.S02) {
                    val beforeNode = store.state.top.focus.node
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
                    assertTrue(
                        "Focus should move right from $beforeNode",
                        beforeNode == "pin5" || store.state.top.focus.node != beforeNode
                    )

                    // Canceled OK UP must not leave S02
                    val activeNode = store.state.top.focus.node
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                    val canceledUp = KeyEvent.changeFlags(
                        KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER),
                        KeyEvent.FLAG_CANCELED
                    )
                    activity.dispatchKeyEvent(canceledUp)
                    assertEquals(RouteId.S02, store.state.top.id)
                    assertEquals(activeNode, store.state.top.focus.node)
                }
            }
        }
    }
}
