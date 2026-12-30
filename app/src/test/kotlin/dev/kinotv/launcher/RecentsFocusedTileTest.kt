package dev.kinotv.launcher

import dev.kinotv.core.model.*
import dev.kinotv.launcher.storage.AppIconLoader
import dev.kinotv.launcher.storage.ImageCache
import dev.kinotv.launcher.ui.StageLayout
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.screens.Recents
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RecentsFocusedTileTest {
    @Test fun focusedTileUsesFilteredRecentList() {
        val context = RuntimeEnvironment.getApplication()
        Theme.init(context)
        val stage = StageLayout(context)
        val loader = AppIconLoader(context, ImageCache(), queryPackageManager = false)
        val screen = Recents(context, stage, { it }, loader, { null to false })
        screen.attach()
        val ids = (0..5).map { ItemId.app("com.example.app$it") }
        val items = ids.takeLast(2).map { Item(it, it.raw, it.packageNameOrNull, true, "app") }
        val layout = Layout.safeDefault(onboarded = true).updateCurrentProfile { it.copy(recent = ids) }
        val state = UiState.initial(layout).copy(items = items, stack = listOf(Frame(RouteId.S07, FocusId(RouteId.S07, "row5"))))
        screen.bind(state, items.associateBy { it.id }, layout.appearance, 1f, null)
        assertEquals(items.last().name, screen.focusedTile(state)?.contentDescription)
    }
}
