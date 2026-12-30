package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M611aHeroFreezeTest {

    private val reducer = KinoReducer()

    private fun demoItems(): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "red"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "red"),
        Item(ItemId.app("com.amazon.cloud9"), "Silk", "com.amazon.cloud9", true, "silk", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "amber"),
        Item(ItemId.app("com.amazon.venezia"), "App Store", "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, "Settings", null, true, "local:settings", ItemCategory.LOCAL, "slate"),
        Item(ItemId.app("org.videolan.vlc"), "VLC", "org.videolan.vlc", true, "vlc", ItemCategory.APP, "amber"),
        Item(ItemId.app("com.spotify.tv.android"), "Spotify", "com.spotify.tv.android", true, "spotify", ItemCategory.APP, "green")
    )

    private fun homeState(heroKey: String? = "app:com.netflix.ninja", heroRevision: Long = 5L): UiState {
        val layout = Layout.safeDefault("ru", onboarded = true)
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            items = demoItems(),
            catalogLoaded = true,
            isResumed = true,
            isVisible = true,
            heroKey = heroKey,
            heroRevision = heroRevision,
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", ItemId.app("com.netflix.ninja"))))
        )
    }

    @Test
    fun downToLibraryInvalidatesPendingHeroAndDropsLateHeroReady() {
        val start = homeState(heroKey = "app:com.netflix.ninja", heroRevision = 10L)
        val moved = reducer.reduce(start, Action.Move(Direction.RIGHT))
        val pendingRev = moved.next.heroRevision
        assertTrue(pendingRev > start.heroRevision)
        assertTrue(moved.effects.any { it is Effect.ScheduleHero })

        val intoLib = reducer.reduce(moved.next, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, intoLib.top.id)
        assertTrue("Entering Library must bump heroRevision to cancel pending S02 hero", intoLib.heroRevision > pendingRev)

        val afterStale = reducer.reduce(intoLib, Action.HeroReady(pendingRev, "app:com.amazon.firetv.youtube")).next
        assertEquals("app:com.netflix.ninja", afterStale.heroKey)

        // Even a matching revision must be dropped while on S04
        val afterMatching = reducer.reduce(intoLib, Action.HeroReady(intoLib.heroRevision, "app:com.amazon.firetv.youtube")).next
        assertEquals("app:com.netflix.ninja", afterMatching.heroKey)
    }

    @Test
    fun lateHeroReadyDroppedOnFolderControlCenterMenuSearchRecents() {
        val base = homeState(heroKey = "app:com.netflix.ninja", heroRevision = 12L).let {
            it.copy(layout = it.activeLayout.updateCurrentProfile { p -> p.copy(folders = listOf(Folder("f1", "Media", emptyList()))) })
        }
        val routes = listOf(
            Frame(RouteId.S06b, FocusId(RouteId.S06b, "actions"), argument = "f1"),
            Frame(RouteId.S09, FocusId(RouteId.S09, "wifi")),
            Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = "app:com.netflix.ninja|0"),
            Frame(RouteId.S08, FocusId(RouteId.S08, "key0")),
            Frame(RouteId.S07, FocusId(RouteId.S07, "row0"))
        )
        for (overlay in routes) {
            val onOverlay = base.copy(stack = base.stack + overlay)
            val result = reducer.reduce(onOverlay, Action.HeroReady(onOverlay.heroRevision, "local:settings")).next
            assertEquals("HeroReady must be dropped on ${overlay.id}", "app:com.netflix.ninja", result.heroKey)
        }
    }

    @Test
    fun upFromLibraryToSameDockTileDoesNotRestartHero() {
        val start = homeState(heroKey = "app:com.netflix.ninja", heroRevision = 8L)
        val inLib = reducer.reduce(start, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, inLib.top.id)
        val revInLib = inLib.heroRevision

        val backHome = reducer.reduce(inLib, Action.Move(Direction.UP))
        assertEquals(RouteId.S02, backHome.next.top.id)
        assertEquals("pin0", backHome.next.top.focus.node)
        assertEquals("Same settled dock tile must not bump heroRevision", revInLib, backHome.next.heroRevision)
        assertTrue(
            "Same settled dock tile must not re-schedule hero showcase",
            backHome.effects.none { it is Effect.ScheduleHero }
        )
        assertEquals("app:com.netflix.ninja", backHome.next.heroKey)
    }

    @Test
    fun upFromLibraryToDifferentColumnSchedulesNewHero() {
        val start = homeState(heroKey = "app:com.netflix.ninja", heroRevision = 8L)
        val inLib = reducer.reduce(start, Action.Move(Direction.DOWN)).next
        // Force column to pin3 (local:receiver) while heroKey is still Netflix
        val movedCol = inLib.copy(
            stack = inLib.stack.dropLast(1) + inLib.top.copy(preferredCol = 3)
        )
        val backHome = reducer.reduce(movedCol, Action.Move(Direction.UP))
        assertEquals(RouteId.S02, backHome.next.top.id)
        assertEquals("pin3", backHome.next.top.focus.node)
        assertTrue("Different dock tile must bump heroRevision", backHome.next.heroRevision > movedCol.heroRevision)
        val sched = backHome.effects.filterIsInstance<Effect.ScheduleHero>()
        assertEquals(1, sched.size)
        assertEquals(ItemId.LOCAL_RECEIVER, sched.single().itemId)
    }
}
