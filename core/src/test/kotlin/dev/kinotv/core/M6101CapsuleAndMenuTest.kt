package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.SearchMode
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M6101CapsuleAndMenuTest {
    private val red = KinoReducer()

    private fun catalog(): List<Item> = listOf(
        Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
        Item(ItemId.app("com.amazon.firetv.youtube"), "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "white"),
        Item(ItemId.app("com.amazon.cloud9"), "Silk", "com.amazon.cloud9", true, "silk", ItemCategory.APP, "ocean"),
        Item(ItemId.LOCAL_RECEIVER, "AirPlay", null, true, "local:receiver", ItemCategory.LOCAL, "purple"),
        Item(ItemId.app("com.amazon.venezia"), "Store", "com.amazon.venezia", true, "store", ItemCategory.APP, "blue"),
        Item(ItemId.LOCAL_SETTINGS, "Settings", null, true, "local:settings", ItemCategory.LOCAL, "gray"),
        Item(ItemId.LOCAL_YT_MUSIC, "YouTube Music", null, true, "local:yt_music", ItemCategory.LOCAL, "white"),
        Item(ItemId.app("com.example.a"), "App A", "com.example.a", true, "a", ItemCategory.APP, "blue"),
        Item(ItemId.app("com.example.b"), "App B", "com.example.b", true, "b", ItemCategory.APP, "ocean"),
        Item(ItemId.app("com.example.c"), "App C", "com.example.c", true, "c", ItemCategory.APP, "purple")
    )

    private fun baseHome(profiles: List<Profile>? = null): UiState {
        val baseLayout = Layout.safeDefault(locale = "ru", onboarded = true)
        val layout = if (profiles != null) {
            baseLayout.copy(profiles = profiles, activeProfile = profiles.first().id)
        } else baseLayout
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            items = catalog(),
            catalogLoaded = true,
            heroKey = "app:com.netflix.ninja",
            heroRevision = 10L
        )
    }

    @Test
    fun dockToCapsuleNavigationAndNoHeroChange() {
        val start = baseHome()
        // LEFT from pin0 is a strict no-op (legacy clock fallback removed)
        val leftFromPin0 = red.reduce(start, Action.Move(Direction.LEFT))
        assertEquals("pin0", leftFromPin0.next.top.focus.node)
        assertEquals(RouteId.S02, leftFromPin0.next.top.id)

        // Check UP from every dock column pin0..pin5 -> capsule_controls without opening S09 or touching hero
        var nav = start
        for (col in 0..5) {
            val heroKeyBefore = nav.heroKey
            val heroRevBefore = nav.heroRevision
            val upTr = red.reduce(nav, Action.Move(Direction.UP))
            assertEquals("UP from pin$col must stay on S02", RouteId.S02, upTr.next.top.id)
            assertEquals(FocusGraph.CAPSULE_CONTROLS, upTr.next.top.focus.node)
            assertEquals(col, upTr.next.top.preferredCol)
            assertEquals(heroKeyBefore, upTr.next.heroKey)
            assertEquals(heroRevBefore, upTr.next.heroRevision)
            assertTrue("Entering capsule must not schedule hero", upTr.effects.none { it is Effect.ScheduleHero })

            // Closed pill is a single unified node in M6.10.2d: RIGHT/LEFT stay clamped on CAPSULE_CONTROLS
            val rightClamped = red.reduce(upTr.next, Action.Move(Direction.RIGHT))
            assertEquals(FocusGraph.CAPSULE_CONTROLS, rightClamped.next.top.focus.node)
            assertEquals(col, rightClamped.next.top.preferredCol)
            assertTrue(rightClamped.effects.none { it is Effect.ScheduleHero })

            val leftClamped = red.reduce(upTr.next, Action.Move(Direction.LEFT))
            assertEquals(FocusGraph.CAPSULE_CONTROLS, leftClamped.next.top.focus.node)

            // DOWN returns to exact preferredCol without bumping heroRevision or scheduling hero
            val downTr = red.reduce(leftClamped.next, Action.Move(Direction.DOWN))
            assertEquals("pin$col", downTr.next.top.focus.node)
            assertEquals(heroRevBefore, downTr.next.heroRevision)
            assertTrue(downTr.effects.none { it is Effect.ScheduleHero })

            // Back from closed pill also restores exact preferredCol without hero reload
            val backTr = red.reduce(upTr.next, Action.Back)
            assertEquals("pin$col", backTr.next.top.focus.node)
            assertEquals(heroRevBefore, backTr.next.heroRevision)
            assertTrue(backTr.effects.none { it is Effect.ScheduleHero })

            // LongSelect on capsule is a no-op
            val longControls = red.reduce(upTr.next, Action.LongSelect).next
            assertEquals(RouteId.S02, longControls.top.id)
            assertEquals(FocusGraph.CAPSULE_CONTROLS, longControls.top.focus.node)

            if (col < 5) {
                nav = red.reduce(downTr.next, Action.Move(Direction.RIGHT)).next
            }
        }
    }

    @Test
    fun capsuleOkOpensControlsOnWifiAndAvatarOkOpensEmbeddedProfiles() {
        val home = baseHome(
            listOf(
                Profile(id = "p1", title = "Дом", pins = Layout.defaultPins(), wallpaper = Layout.BUILTIN_WALLPAPERS[0]),
                Profile(id = "p2", title = "Кино", pins = listOf(ItemId.app("com.example.a"), ItemId.LOCAL_SETTINGS, null, null, null, null), wallpaper = Layout.BUILTIN_WALLPAPERS[2])
            )
        )
        // UP -> OK -> S09 Controls on Wi-Fi
        val s09Controls = red.reduce(home, Action.Move(Direction.UP)).next
            .let { red.reduce(it, Action.Select) }
        assertEquals(RouteId.S09, s09Controls.next.top.id)
        assertEquals(ControlTab.CONTROLS, s09Controls.next.s09Tab)
        assertEquals(FocusGraph.S09_WIFI, s09Controls.next.top.focus.node)
        assertEquals("root:controls", s09Controls.next.top.argument)
        assertTrue(s09Controls.effects.contains(Effect.RefreshNetworkStatus))

        // Back closes directly to capsule_controls
        val closedFromControls = red.reduce(s09Controls.next, Action.Back).next
        assertEquals(RouteId.S02, closedFromControls.top.id)
        assertEquals(FocusGraph.CAPSULE_CONTROLS, closedFromControls.top.focus.node)

        // Open embedded Profiles from S09 header tab (Wi-Fi -> UP -> tab_profiles -> OK)
        val s09Profiles = red.reduce(s09Controls.next, Action.Move(Direction.UP)).next
            .let { red.reduce(it, Action.Select).next }
        assertEquals(RouteId.S09, s09Profiles.top.id)
        assertEquals(ControlTab.PROFILES, s09Profiles.s09Tab)
        assertEquals(FocusGraph.profileNode(0), s09Profiles.top.focus.node)

        // Back from embedded sub:tab_controls steps back to S09 Controls header, then closes S09
        val backToControls = red.reduce(s09Profiles, Action.Back).next
        assertEquals(RouteId.S09, backToControls.top.id)
        assertEquals(ControlTab.CONTROLS, backToControls.s09Tab)
        val closedDirect = red.reduce(backToControls, Action.Back).next
        assertEquals(RouteId.S02, closedDirect.top.id)
        assertEquals(FocusGraph.CAPSULE_CONTROLS, closedDirect.top.focus.node)
        assertEquals("p1", closedDirect.activeLayout.activeProfile)

        // Switch profile inside S09 -> resets stack to S02, bumps heroRevision, schedules hero, persists
        val s09PickP2 = red.reduce(s09Profiles, Action.Move(Direction.RIGHT)).next
            .let { red.reduce(it, Action.Select) }
        assertEquals(RouteId.S02, s09PickP2.next.top.id)
        assertEquals(1, s09PickP2.next.stack.size)
        assertEquals("p2", s09PickP2.next.activeLayout.activeProfile)
        assertEquals(ControlTab.CONTROLS, s09PickP2.next.s09Tab)
        assertTrue(s09PickP2.next.heroRevision > s09Profiles.heroRevision)
        assertTrue(s09PickP2.effects.any { it is Effect.Persist })
        assertTrue(s09PickP2.effects.any { it is Effect.ScheduleHero })
        assertTrue(s09PickP2.effects.any { it is Effect.ShowToast })
    }

    @Test
    fun embeddedProfilesSubpanelBackStepsOneLevelUp() {
        val s09 = red.reduce(baseHome(), Action.Menu).next
        assertEquals(RouteId.S09, s09.top.id)
        assertEquals(FocusGraph.S09_WIFI, s09.top.focus.node)
        assertEquals("root:controls", s09.top.argument)

        // Navigate Wi-Fi -> Left (AirPlay) -> Down (Recents) -> Down (Profiles circle) -> OK
        val profilesSub = s09
            .let { red.reduce(it, Action.Move(Direction.LEFT)).next }
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
            .let { red.reduce(it, Action.Move(Direction.DOWN)).next }
            .also { assertEquals(FocusGraph.S09_PROFILES, it.top.focus.node) }
            .let { red.reduce(it, Action.Select).next }

        assertEquals("Must stay inside S09", RouteId.S09, profilesSub.top.id)
        assertEquals(ControlTab.PROFILES, profilesSub.s09Tab)
        assertEquals("sub:${FocusGraph.S09_PROFILES}", profilesSub.top.argument)

        // First Back steps 1 level up to Controls on S09_PROFILES
        val backOne = red.reduce(profilesSub, Action.Back).next
        assertEquals(RouteId.S09, backOne.top.id)
        assertEquals(ControlTab.CONTROLS, backOne.s09Tab)
        assertEquals(FocusGraph.S09_PROFILES, backOne.top.focus.node)
        assertEquals("root:controls", backOne.top.argument)

        // Second Back closes S09
        val backTwo = red.reduce(backOne, Action.Back).next
        assertEquals(RouteId.S02, backTwo.top.id)

        // Menu pressed inside subpanel closes entire S09 immediately
        val menuClose = red.reduce(profilesSub, Action.Menu).next
        assertEquals(RouteId.S02, menuClose.top.id)
        assertEquals(ControlTab.CONTROLS, menuClose.s09Tab)
    }

    @Test
    fun autoRepeatBoundaryGuardsPreventJumpingAcrossZones() {
        val home = baseHome()
        // Holding UP on dock must NOT enter capsule
        val dockUpRepeat = red.reduce(home, Action.Move(Direction.UP, isRepeat = true)).next
        assertEquals(RouteId.S02, dockUpRepeat.top.id)
        assertEquals("pin0", dockUpRepeat.top.focus.node)

        // Holding DOWN in capsule must NOT jump back to dock
        val capsule = red.reduce(home, Action.Move(Direction.UP)).next
        val capDownRepeat = red.reduce(capsule, Action.Move(Direction.DOWN, isRepeat = true)).next
        assertEquals(FocusGraph.CAPSULE_CONTROLS, capDownRepeat.top.focus.node)

        // Holding UP on Library row 0 must stop cleanly on row 0
        val lib = red.reduce(home, Action.Move(Direction.DOWN)).next
        assertEquals(RouteId.S04, lib.top.id)
        val libUpRepeat = red.reduce(lib, Action.Move(Direction.UP, isRepeat = true)).next
        assertEquals(RouteId.S04, libUpRepeat.top.id)
        assertEquals("cell0", libUpRepeat.top.focus.node)

        // Fresh UP on Library row 0 returns to dock
        val libUpFresh = red.reduce(libUpRepeat, Action.Move(Direction.UP, isRepeat = false)).next
        assertEquals(RouteId.S02, libUpFresh.top.id)
    }

    @Test
    fun globalMenuOpensS09OnAllowedRoutesAndIsBlockedOnProtectedRoutes() {
        val home = baseHome()
        val withFolder = home.copy(
            layout = home.layout.updateCurrentProfile {
                it.copy(
                    folders = listOf(Folder("f1", "Кино", listOf(ItemId.app("com.example.a")))),
                    recent = listOf(ItemId.app("com.netflix.ninja"))
                )
            }
        )
        val allowedStates = listOf(
            withFolder, // S02
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S04, FocusId(RouteId.S04, "cell0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S06b, FocusId(RouteId.S06b, "tile0"), argument = "f1"))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S07, FocusId(RouteId.S07, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S08, FocusId(RouteId.S08, "key0"))), searchMode = SearchMode.SEARCH),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S11, FocusId(RouteId.S11, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S12, FocusId(RouteId.S12, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S14, FocusId(RouteId.S14, "row0"))))
        )
        for (st in allowedStates) {
            val opened = red.reduce(st, Action.Menu).next
            assertEquals("Menu must open S09 on ${st.top.id}", RouteId.S09, opened.top.id)
            assertEquals(st.stack.size + 1, opened.stack.size)
            val closed = red.reduce(opened, Action.Menu).next
            assertEquals(st.top.id, closed.top.id)
        }

        // Blocked screens (including S06a draft preservation & S08 NEW_PROFILE & S25b)
        val draft = withFolder.layout.updateCurrentProfile { it.copy(hidden = listOf(ItemId.app("com.example.c"))) }
        val s06a = withFolder.copy(
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S06a, FocusId(RouteId.S06a, "pin0"))),
            draftLayout = draft
        )
        val blockedStates = listOf(
            withFolder.copy(stack = listOf(Frame(RouteId.S01, FocusId(RouteId.S01, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S05, FocusId(RouteId.S05, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S05b, FocusId(RouteId.S05b, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S05c, FocusId(RouteId.S05c, "row0")))),
            s06a,
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S08, FocusId(RouteId.S08, "key0"))), searchMode = SearchMode.NEW_PROFILE),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S08, FocusId(RouteId.S08, "key0"))), searchMode = SearchMode.RENAME_FOLDER),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S10, FocusId(RouteId.S10, "profile0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S13, FocusId(RouteId.S13, "open")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S15, FocusId(RouteId.S15, "cancel")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S16, FocusId(RouteId.S16, "stop")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S17, FocusId(RouteId.S17, "retry")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S19, FocusId(RouteId.S19, "wake")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S25, FocusId(RouteId.S25, "row0")))),
            withFolder.copy(stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")), Frame(RouteId.S25b, FocusId(RouteId.S25b, "cancel"))))
        )
        for (st in blockedStates) {
            val after = red.reduce(st, Action.Menu).next
            assertEquals("Menu must be blocked on ${st.top.id} (mode=${st.searchMode})", st.top.id, after.top.id)
            assertEquals(st.stack.size, after.stack.size)
        }
        assertNotNull("S06a draft must remain intact", red.reduce(s06a, Action.Menu).next.draftLayout)
    }

    @Test
    fun closingS09RecoversFocusWhenAppDisappeared() {
        val homeOnYoutube = red.reduce(baseHome(), Action.Move(Direction.RIGHT)).next
        assertEquals("pin1", homeOnYoutube.top.focus.node)
        val s09 = red.reduce(homeOnYoutube, Action.Menu).next
        // Remove YouTube while S09 is open
        val withoutYt = s09.copy(items = s09.items.filterNot { it.id == ItemId.app("com.amazon.firetv.youtube") })
        val closed = red.reduce(withoutYt, Action.Back).next
        assertEquals(RouteId.S02, closed.top.id)
        assertFalse("Recovered focus must not point at disappeared app", closed.top.focus.item == ItemId.app("com.amazon.firetv.youtube"))
        assertTrue(FocusGraph.dockIndex(closed.top.focus.node) != null)
    }

    @Test
    fun capsuleReturnRecoversWhenAppDisappeared() {
        val homeOnYoutube = red.reduce(baseHome(), Action.Move(Direction.RIGHT)).next
        val capsule = red.reduce(homeOnYoutube, Action.Move(Direction.UP)).next
        val withoutYt = capsule.copy(items = capsule.items.filterNot { it.id == ItemId.app("com.amazon.firetv.youtube") })
        val returned = red.reduce(withoutYt, Action.Move(Direction.DOWN))
        assertEquals(RouteId.S02, returned.next.top.id)
        assertFalse(returned.next.top.focus.item == ItemId.app("com.amazon.firetv.youtube"))
    }

    @Test
    fun alreadyUninstalledDockPinRestoresExactSlotFromCapsuleAndS09() {
        val homeWithoutNetflix = baseHome().copy(
            items = catalog().filterNot { it.id == ItemId.app("com.netflix.ninja") }
        )
        // UP from already-uninstalled pin0 -> capsule -> OK (S09) -> Back (capsule) -> Back (pin0)
        val capsule = red.reduce(homeWithoutNetflix, Action.Move(Direction.UP)).next
        assertEquals(FocusGraph.CAPSULE_CONTROLS, capsule.top.focus.node)
        assertFalse(capsule.originDockItemAvailable)
        val s09 = red.reduce(capsule, Action.Select).next
        assertEquals(RouteId.S09, s09.top.id)
        val backToCapsule = red.reduce(s09, Action.Back).next
        assertEquals(FocusGraph.CAPSULE_CONTROLS, backToCapsule.top.focus.node)
        assertFalse(backToCapsule.originDockItemAvailable)
        val backToPin0 = red.reduce(backToCapsule, Action.Back).next
        assertEquals("pin0", backToPin0.top.focus.node)

        // Direct Menu -> Back on already-uninstalled pin0 also returns cleanly to pin0
        val menuS09 = red.reduce(homeWithoutNetflix, Action.Menu).next
        val menuBack = red.reduce(menuS09, Action.Back).next
        assertEquals("pin0", menuBack.top.focus.node)
    }
}
