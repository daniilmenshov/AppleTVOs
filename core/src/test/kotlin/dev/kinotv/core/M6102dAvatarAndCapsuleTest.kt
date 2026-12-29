package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.ControlTab
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutJson
import dev.kinotv.core.model.LayoutValidationResult
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.FocusGraph
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M6102dAvatarAndCapsuleTest {
    private val red = KinoReducer()

    private fun baseState(profiles: List<Profile>? = null): UiState {
        val def = Layout.safeDefault("ru", onboarded = true)
        val layout = if (profiles != null) def.copy(profiles = profiles, activeProfile = profiles.first().id) else def
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            isResumed = true,
            isVisible = true,
            catalogLoaded = true,
            items = listOf(
                Item(ItemId.app("com.netflix.ninja"), "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "night"),
                Item(ItemId.LOCAL_SETTINGS, "Настройки", null, true, "local:settings", ItemCategory.LOCAL, "gray")
            )
        )
    }

    @Test
    fun avatarMonogramAndValidation() {
        val p1 = Profile(id = "a", title = "Даниил Меньшов", pins = Layout.defaultPins())
        assertEquals("Д", p1.avatarInitial)
        assertEquals("ДМ", p1.avatarMonogram)

        val p2 = Profile(id = "b", title = "Кино", pins = Layout.defaultPins())
        assertEquals("К", p2.avatarMonogram)

        val p3 = Profile(id = "c", title = "   ", pins = Layout.defaultPins())
        assertEquals("K", p3.avatarMonogram)

        assertTrue(Profile.isValidAvatarSpec("memoji:0"))
        assertTrue(Profile.isValidAvatarSpec("memoji:7"))
        assertFalse(Profile.isValidAvatarSpec("memoji:8"))
        assertFalse(Profile.isValidAvatarSpec("memoji:-1"))
        assertTrue(Profile.isValidAvatarSpec("initials"))
        assertTrue(Profile.isValidAvatarSpec("initials:0"))
        assertTrue(Profile.isValidAvatarSpec("initials:5"))
        assertFalse(Profile.isValidAvatarSpec("initials:6"))
        assertTrue(Profile.isValidAvatarSpec("photo:custom_home_12345.jpg"))
        assertFalse(Profile.isValidAvatarSpec("photo:../secret.jpg"))
        assertFalse(Profile.isValidAvatarSpec("photo:sub/file.jpg"))
        assertFalse(Profile.isValidAvatarSpec("photo:"))
        assertFalse(Profile.isValidAvatarSpec("http://evil.example/a.png"))
    }

    @Test
    fun layoutJsonRoundTripsAvatarAndKeepsLegacyNullCompatible() {
        val withAvatar = Layout.safeDefault("ru", onboarded = true).copy(
            profiles = listOf(
                Profile(id = "home", title = "Даниил Меньшов", pins = Layout.defaultPins(), avatar = "initials:2")
            )
        )
        val encoded = LayoutJson.encode(withAvatar)
        assertTrue(encoded.contains("\"avatar\": \"initials:2\""))
        val decoded = LayoutJson.decodeAndValidate(encoded) as LayoutValidationResult.Valid
        assertEquals("initials:2", decoded.layout.currentProfile().avatar)

        // Legacy JSON without avatar key decodes cleanly with avatar == null
        val legacyJson = encoded.replace(Regex(""",\s*"avatar":\s*"[^"]+""""), "")
        val legacyDecoded = LayoutJson.decodeAndValidate(legacyJson) as LayoutValidationResult.Valid
        assertNull(legacyDecoded.layout.currentProfile().avatar)

        // Invalid avatar fails validation
        val badJson = encoded.replace("initials:2", "photo:../escape.jpg")
        assertTrue(LayoutJson.decodeAndValidate(badJson) is LayoutValidationResult.Invalid)
    }

    @Test
    fun s11Row8ScrollsAndOpensS10bAvatarPicker() {
        var st = baseState().copy(stack = listOf(Frame(RouteId.S11, FocusId(RouteId.S11, "row0"))))
        repeat(8) {
            st = red.reduce(st, Action.Move(Direction.DOWN)).next
        }
        assertEquals("row8", st.top.focus.node)
        assertEquals(8, st.settingsDetailRow)
        assertEquals(1, st.top.firstRow)

        val backUp = red.reduce(st, Action.Move(Direction.UP)).next
        assertEquals("row7", backUp.top.focus.node)
        assertEquals(1, backUp.top.firstRow)

        val opened = red.reduce(st, Action.Select).next
        assertEquals(RouteId.S10b, opened.top.id)
        assertEquals("home", opened.top.argument)
        assertEquals("cell0", opened.top.focus.node)
    }

    @Test
    fun s10bOpensFromLongOkOnS09AndS10ProfilesAndAppliesAllModes() {
        val profiles = listOf(
            Profile(id = "home", title = "Даниил Меньшов", pins = Layout.defaultPins()),
            Profile(id = "kate", title = "Катя", pins = Layout.defaultPins())
        )
        // Long OK on S09 Profiles tab opens S10b for focused profile
        val s09Prof = baseState(profiles).copy(
            s09Tab = ControlTab.PROFILES,
            stack = listOf(
                Frame(RouteId.S02, FocusId(RouteId.S02, "pin0")),
                Frame(RouteId.S09, FocusId(RouteId.S09, FocusGraph.profileNode(1)), argument = "root:profiles")
            )
        )
        val s10bFromS09 = red.reduce(s09Prof, Action.LongSelect).next
        assertEquals(RouteId.S10b, s10bFromS09.top.id)
        assertEquals("kate", s10bFromS09.top.argument)

        // Long OK on S10 opens S10b
        val s10 = baseState(profiles).copy(
            stack = listOf(Frame(RouteId.S10, FocusId(RouteId.S10, FocusGraph.profileNode(0))))
        )
        val s10b = red.reduce(s10, Action.LongSelect).next
        assertEquals(RouteId.S10b, s10b.top.id)
        assertEquals("home", s10b.top.argument)

        // Navigate 3-row categorized layout:
        // Row 0: [0, 1, 8, 9] | Row 1: [2, 3, 4, 5, 6, 7] | Row 2: [10..15]
        var nav = s10b
        nav = red.reduce(nav, Action.Move(Direction.RIGHT)).next
        assertEquals("cell1", nav.top.focus.node)
        nav = red.reduce(nav, Action.Move(Direction.RIGHT)).next
        assertEquals("cell8", nav.top.focus.node)
        nav = red.reduce(nav, Action.Move(Direction.RIGHT)).next
        assertEquals("cell9", nav.top.focus.node)
        val pickPhotoFromCell9 = red.reduce(nav, Action.Select)
        assertTrue(pickPhotoFromCell9.effects.contains(Effect.PickProfilePhoto("home")))

        // DOWN from Row 0 col 3 (cell9) lands on Row 1 col 3 (cell5 Frog), DOWN again scrolls to Row 2 col 3 (cell13)
        nav = red.reduce(nav, Action.Move(Direction.DOWN)).next
        assertEquals("cell5", nav.top.focus.node)
        assertEquals(0, nav.top.firstRow)
        nav = red.reduce(nav, Action.Move(Direction.DOWN)).next
        assertEquals("cell13", nav.top.focus.node)
        assertEquals(1, nav.top.firstRow)
        val monogramTr = red.reduce(nav, Action.Select)
        assertEquals("initials:3", monogramTr.next.activeLayout.currentProfile().avatar)
        assertTrue(monogramTr.effects.any { it is Effect.Persist })

        // Selecting cell8 cycles initials palette cleanly
        val onCell8 = s10b.copy(stack = s10b.stack.dropLast(1) + s10b.top.copy(focus = FocusId(RouteId.S10b, "cell8")))
        val firstInitials = red.reduce(onCell8, Action.Select)
        val spec1 = firstInitials.next.activeLayout.currentProfile().avatar
        assertTrue("Expected initials spec, got $spec1", spec1?.startsWith("initials:") == true)
        assertTrue(firstInitials.effects.any { it is Effect.Persist })

        val secondInitials = red.reduce(firstInitials.next, Action.Select)
        val spec2 = secondInitials.next.activeLayout.currentProfile().avatar
        assertTrue("Color cycle should advance palette", spec2 != spec1 && spec2?.startsWith("initials:") == true)

        // Selecting memoji:5 updates profile avatar cleanly
        val onMemoji5 = s10b.copy(stack = s10b.stack.dropLast(1) + s10b.top.copy(focus = FocusId(RouteId.S10b, "cell5")))
        val memojiTr = red.reduce(onMemoji5, Action.Select)
        assertEquals("memoji:5", memojiTr.next.activeLayout.currentProfile().avatar)
        assertTrue(memojiTr.effects.any { it is Effect.Persist })

        // Back pops S10b back to S10
        val popped = red.reduce(memojiTr.next, Action.Back).next
        assertEquals(RouteId.S10, popped.top.id)
    }

    @Test
    fun closedSinglePillNavigationKeepsHeroSteady() {
        val start = baseState().copy(heroKey = "app:com.netflix.ninja", heroRevision = 7L)
        val up = red.reduce(start, Action.Move(Direction.UP))
        assertEquals(RouteId.S02, up.next.top.id)
        assertEquals(FocusGraph.CAPSULE_CONTROLS, up.next.top.focus.node)
        assertEquals(7L, up.next.heroRevision)

        assertEquals(FocusGraph.CAPSULE_CONTROLS, red.reduce(up.next, Action.Move(Direction.RIGHT)).next.top.focus.node)
        assertEquals(FocusGraph.CAPSULE_CONTROLS, red.reduce(up.next, Action.Move(Direction.LEFT)).next.top.focus.node)

        val opened = red.reduce(up.next, Action.Select).next
        assertEquals(RouteId.S09, opened.top.id)
        assertEquals(ControlTab.CONTROLS, opened.s09Tab)
        assertEquals(FocusGraph.S09_WIFI, opened.top.focus.node)

        val back = red.reduce(opened, Action.Back).next
        assertEquals(RouteId.S02, back.top.id)
        assertEquals(FocusGraph.CAPSULE_CONTROLS, back.top.focus.node)
    }
}
