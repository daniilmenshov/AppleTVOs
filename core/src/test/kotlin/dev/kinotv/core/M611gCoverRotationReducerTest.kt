package dev.kinotv.core

import dev.kinotv.core.model.Capabilities
import dev.kinotv.core.model.CoverPoolSlot
import dev.kinotv.core.model.CoverPoolSnapshot
import dev.kinotv.core.model.CoverProviderKind
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.Action
import dev.kinotv.core.state.Direction
import dev.kinotv.core.state.Effect
import dev.kinotv.core.state.KinoReducer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M611gCoverRotationReducerTest {

    private val reducer = KinoReducer()
    private val netflixId = ItemId.app("com.netflix.ninja")
    private val youtubeId = ItemId.app("com.amazon.firetv.youtube")
    private val settingsId = ItemId.LOCAL_SETTINGS

    private fun items(): List<Item> = listOf(
        Item(netflixId, "Netflix", "com.netflix.ninja", true, "netflix", ItemCategory.APP, "red"),
        Item(youtubeId, "YouTube", "com.amazon.firetv.youtube", true, "youtube", ItemCategory.APP, "red"),
        Item(settingsId, "Settings", null, true, "local:settings", ItemCategory.LOCAL, "slate")
    )

    private fun twoProfileLayout(active: String = "p1", locale: String = "ru"): Layout {
        val base = Layout.safeDefault(locale, onboarded = true)
        val p1 = base.currentProfile().copy(
            id = "p1",
            title = "Daniil",
            pins = listOf(netflixId, youtubeId, settingsId, null, null, null)
        )
        val p2 = Profile(
            id = "p2",
            title = "Guest",
            avatar = "blue",
            pins = listOf(netflixId, youtubeId, settingsId, null, null, null)
        )
        return base.copy(profiles = listOf(p1, p2), activeProfile = active)
    }

    private fun homeState(
        activeProfile: String = "p1",
        locale: String = "ru",
        idleSeconds: Int = 120
    ): UiState {
        val layout = twoProfileLayout(activeProfile, locale).let {
            it.copy(appearance = it.appearance.copy(idleSeconds = idleSeconds))
        }
        return UiState.initial(layout, Capabilities(isDebugBuild = true)).copy(
            items = items(),
            stateLoaded = true,
            catalogLoaded = true,
            isResumed = true,
            isVisible = true,
            heroKey = netflixId.raw,
            heroRevision = 1L,
            stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", netflixId)))
        )
    }

    private fun pool(
        profileId: String = "p1",
        provider: CoverProviderKind = CoverProviderKind.NETFLIX_TMDB,
        locale: String = "ru",
        region: String = "DE",
        cacheEpoch: Long = 0L,
        entries: List<CoverPoolSlot>
    ) = CoverPoolSnapshot(profileId, provider, locale, region, cacheEpoch, entries)

    private fun slots(count: Int, readyCount: Int = count, verPrefix: String = "v"): List<CoverPoolSlot> =
        (1..count).map { idx ->
            CoverPoolSlot(id = "e$idx", ready = idx <= readyCount, contentVersion = "$verPrefix$idx")
        }

    private fun settleOnNetflixWithPool(count: Int = 3, readyCount: Int = count): UiState {
        val s0 = homeState()
        val s1 = reducer.reduce(s0, Action.HeroReady(s0.heroRevision, netflixId.raw)).next
        return reducer.reduce(
            s1,
            Action.CoverPoolUpdated(pool(entries = slots(count, readyCount)), nowMs = 300L)
        ).next
    }

    @Test
    fun firstEntryShowsFirstReadyAndRepeatedPoolDoesNotAdvance() {
        val s1 = settleOnNetflixWithPool(count = 3)
        assertEquals("e1", s1.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        val visibleTr = reducer.reduce(
            s1,
            Action.CoverFrameVisible(s1.coverRotation.generation, "e1", "v1", nowMs = 350L)
        )
        assertEquals(listOf(Effect.ScheduleCoverRotation(s1.coverRotation.generation, 9_000L)), visibleTr.effects)
        assertEquals(350L, visibleTr.next.coverRotation.shownAtMs)

        // Repeated identical pool update must not advance cursor or re-arm duplicate timer.
        val repeated = reducer.reduce(
            visibleTr.next,
            Action.CoverPoolUpdated(pool(entries = slots(3)), nowMs = 2_000L)
        )
        assertEquals("e1", repeated.next.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertTrue(repeated.effects.none { it is Effect.ScheduleCoverRotation })
        assertTrue(repeated.effects.none { it is Effect.CancelCoverRotation })

        // Duplicate visible frame for same generation/id/version is ignored.
        val dupFrame = reducer.reduce(
            repeated.next,
            Action.CoverFrameVisible(repeated.next.coverRotation.generation, "e1", "v1", nowMs = 4_000L)
        )
        assertTrue(dupFrame.effects.isEmpty())
        assertEquals(350L, dupFrame.next.coverRotation.shownAtMs)
    }

    @Test
    fun fastFlickDoesNotAdvanceWhileConfirmedReEntryAdvancesCyclically() {
        val s0 = settleOnNetflixWithPool(count = 3)
        val visible = reducer.reduce(
            s0,
            Action.CoverFrameVisible(s0.coverRotation.generation, "e1", "v1", nowMs = 300L)
        ).next

        // Fast flick A -> B (<300ms, no HeroReady for B) -> A (HeroReady)
        val toYt = reducer.reduce(visible, Action.Move(Direction.RIGHT))
        assertTrue(toYt.next.heroSettling)
        assertTrue(toYt.effects.any { it is Effect.CancelCoverRotation })
        val backFast = reducer.reduce(toYt.next, Action.Move(Direction.LEFT)).next
        val settledBackFast = reducer.reduce(
            backFast,
            Action.HeroReady(backFast.heroRevision, netflixId.raw)
        ).next
        assertEquals("e1", settledBackFast.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        // Confirmed re-entry A -> B (non-dynamic Settings, HeroReady) -> A (HeroReady)
        val toYt2 = reducer.reduce(settledBackFast, Action.Move(Direction.RIGHT)).next
        val toSettings = reducer.reduce(toYt2, Action.Move(Direction.RIGHT)).next
        val settledSettings = reducer.reduce(
            toSettings,
            Action.HeroReady(toSettings.heroRevision, settingsId.raw)
        ).next
        assertEquals(settingsId, settledSettings.coverRotation.lastSettledItemId)

        val backToYt = reducer.reduce(settledSettings, Action.Move(Direction.LEFT)).next
        val backToNetflix = reducer.reduce(backToYt, Action.Move(Direction.LEFT)).next
        val reEntered = reducer.reduce(
            backToNetflix,
            Action.HeroReady(backToNetflix.heroRevision, netflixId.raw)
        ).next
        assertEquals("e2", reEntered.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertNull(reEntered.coverRotation.shownAtMs)
    }

    @Test
    fun tickAdvancesAndWrapsFrom12To1() {
        val s1 = settleOnNetflixWithPool(count = 12)
        var cur = s1
        for (expected in 1..12) {
            assertEquals("e$expected", cur.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
            val gen = cur.coverRotation.generation
            val vis = reducer.reduce(cur, Action.CoverFrameVisible(gen, "e$expected", "v$expected", nowMs = expected * 10_000L))
            assertEquals(listOf(Effect.ScheduleCoverRotation(gen, 9_000L)), vis.effects)
            cur = reducer.reduce(vis.next, Action.CoverRotationTick(gen, nowMs = expected * 10_000L + 9_000L)).next
        }
        assertEquals("e1", cur.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
    }

    @Test
    fun overlaysPauseVisibilityAirPlayAndPendingLaunchPauseWithoutAdvancing() {
        val base = settleOnNetflixWithPool(count = 3).let {
            reducer.reduce(it, Action.CoverFrameVisible(it.coverRotation.generation, "e1", "v1", nowMs = 300L)).next
        }

        // Overlays: S05, S04, S09, S08, S19
        val overlayActions = listOf(
            Action.LongSelect,
            Action.Move(Direction.DOWN),
            Action.DebugOpenScenario(RouteId.S09),
            Action.DebugOpenScenario(RouteId.S08),
            Action.IdleTimeout
        )
        for (act in overlayActions) {
            val paused = reducer.reduce(base, act)
            assertFalse("Expected ineligible after $act", paused.next.coverRotation.timerArmedGeneration != 0L)
            assertTrue(
                "Expected cancel on $act",
                paused.effects.any { it is Effect.CancelCoverRotation || it is Effect.CancelWork }
            )
            assertEquals("e1", paused.next.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
            assertNull(paused.next.coverRotation.shownAtMs)

            // Resuming via Back / Wake after > 9s keeps e1 and demands fresh 9s.
            val backAct = if (act is Action.IdleTimeout) Action.Wake else Action.Back
            val resumed = reducer.reduce(paused.next, backAct).next
            if (resumed.top.id == RouteId.S02) {
                assertEquals("e1", resumed.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
                assertNull(resumed.coverRotation.shownAtMs)
                val reShown = reducer.reduce(
                    resumed,
                    Action.CoverFrameVisible(resumed.coverRotation.generation, "e1", "v1", nowMs = 25_000L)
                )
                assertEquals(listOf(Effect.ScheduleCoverRotation(resumed.coverRotation.generation, 9_000L)), reShown.effects)
            }
        }

        // Pause & Resume
        val paused = reducer.reduce(base, Action.Pause(1_000L))
        assertTrue(paused.effects.any { it is Effect.CancelWork })
        assertEquals(0L, paused.next.coverRotation.timerArmedGeneration)
        val resumed = reducer.reduce(paused.next, Action.Resume(30_000L)).next
        assertEquals("e1", resumed.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertNull(resumed.coverRotation.shownAtMs)

        // Visibility(false) -> true
        val hidden = reducer.reduce(base, Action.Visibility(false))
        assertTrue(hidden.effects.any { it is Effect.CancelWork })
        val shown = reducer.reduce(hidden.next, Action.Visibility(true)).next
        assertEquals("e1", shown.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertNull(shown.coverRotation.shownAtMs)

        // AirPlay PAIRING, CONNECTING, STREAMING
        val receiverEnabled = base.copy(
            layout = base.activeLayout.copy(features = base.activeLayout.features.copy(receiver = true, receiverMode = "always")),
            desiredReceiverMode = dev.kinotv.core.model.ReceiverMode.ALWAYS
        )
        for (st in listOf(ReceiverConnectionState.PAIRING, ReceiverConnectionState.CONNECTING, ReceiverConnectionState.STREAMING)) {
            val airplay = reducer.reduce(
                receiverEnabled,
                Action.ReceiverChanged(
                    ReceiverSnapshot(
                        state = st,
                        mode = dev.kinotv.core.model.ReceiverMode.ALWAYS,
                        installed = true,
                        registered = true,
                        sessionId = "sess-1",
                        instanceId = "inst-1",
                        sequence = 1L
                    )
                )
            )
            assertEquals(0L, airplay.next.coverRotation.timerArmedGeneration)
            assertTrue(airplay.effects.any { it is Effect.CancelCoverRotation || it is Effect.CancelWork })
        }

        // Pending launch
        val launched = reducer.reduce(base, Action.Select)
        assertNotEquals(null, launched.next.pending)
        assertEquals(0L, launched.next.coverRotation.timerArmedGeneration)
        assertTrue(launched.effects.any { it is Effect.CancelCoverRotation || it is Effect.CancelWork })
    }

    @Test
    fun profileSwitchIsolatesCursorsPerProfile() {
        val p1Base = settleOnNetflixWithPool(count = 4)
        val p1Gen = p1Base.coverRotation.generation
        val p1Shown = reducer.reduce(p1Base, Action.CoverFrameVisible(p1Gen, "e1", "v1", nowMs = 300L)).next
        val p1AtE2 = reducer.reduce(p1Shown, Action.CoverRotationTick(p1Gen, nowMs = 9_300L)).next
        assertEquals("e2", p1AtE2.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        // Switch active profile to p2 via Saved layout.
        val layoutP2 = p1AtE2.activeLayout.copy(activeProfile = "p2")
        val onP2 = reducer.reduce(p1AtE2, Action.Saved(p1AtE2.nextRequestId, layoutP2)).next
        assertEquals("p2", onP2.activeLayout.activeProfile)
        assertNull(onP2.coverRotation.lastSettledItemId)
        val p2Ready = reducer.reduce(onP2, Action.HeroReady(onP2.heroRevision, netflixId.raw)).next
        val p2Pooled = reducer.reduce(
            p2Ready,
            Action.CoverPoolUpdated(pool(profileId = "p2", entries = slots(4)), nowMs = 10_000L)
        ).next
        assertEquals("e1", p2Pooled.coverRotation.cursorFor("p2", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertEquals("e2", p2Pooled.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        // Switch back to p1: cursor remains at e2 (does not reset or advance to e3).
        val layoutP1 = p2Pooled.activeLayout.copy(activeProfile = "p1")
        val backP1 = reducer.reduce(p2Pooled, Action.Saved(p2Pooled.nextRequestId, layoutP1)).next
        val backP1Ready = reducer.reduce(backP1, Action.HeroReady(backP1.heroRevision, netflixId.raw)).next
        assertEquals("e2", backP1Ready.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
    }

    @Test
    fun localeRegionAndCacheEpochInvalidateOldStateAndDropStaleResponses() {
        val base = settleOnNetflixWithPool(count = 3).let {
            reducer.reduce(it, Action.CoverFrameVisible(it.coverRotation.generation, "e1", "v1", nowMs = 300L)).next
        }
        val oldGen = base.coverRotation.generation

        // Stale tick & stale frame ignored.
        val staleTick = reducer.reduce(base, Action.CoverRotationTick(oldGen - 1L, nowMs = 10_000L)).next
        assertEquals("e1", staleTick.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        val staleFrame = reducer.reduce(base, Action.CoverFrameVisible(oldGen - 1L, "e1", "v1", nowMs = 1_000L))
        assertTrue(staleFrame.effects.isEmpty())

        // Wrong contentVersion ignored.
        val wrongVer = reducer.reduce(base, Action.CoverFrameVisible(oldGen, "e1", "wrong", nowMs = 1_000L))
        assertTrue(wrongVer.effects.isEmpty())

        // Cache epoch bump drops older pools and cancels timer.
        val cleared = reducer.reduce(base, Action.CoverStatusUpdated(revision = 2L, cacheEpoch = 5L))
        assertEquals(5L, cleared.next.coverRotation.activeCacheEpoch)
        assertTrue(cleared.next.coverRotation.pools.isEmpty())
        assertTrue(cleared.effects.any { it is Effect.CancelCoverRotation })

        // Pool from older epoch 4 is ignored.
        val stalePool = reducer.reduce(
            cleared.next,
            Action.CoverPoolUpdated(pool(cacheEpoch = 4L, entries = slots(3)), nowMs = 2_000L)
        ).next
        assertTrue(stalePool.coverRotation.pools.isEmpty())

        // Region change bumps generation and clears shown state.
        val regionA = reducer.reduce(
            stalePool,
            Action.CoverPoolUpdated(pool(cacheEpoch = 5L, region = "DE", entries = slots(3)), nowMs = 3_000L)
        ).next
        val regionAShown = reducer.reduce(
            regionA,
            Action.CoverFrameVisible(regionA.coverRotation.generation, "e1", "v1", nowMs = 3_100L)
        ).next
        val regionB = reducer.reduce(
            regionAShown,
            Action.CoverPoolUpdated(pool(cacheEpoch = 5L, region = "US", entries = slots(3)), nowMs = 4_000L)
        )
        assertNotEquals(regionAShown.coverRotation.generation, regionB.next.coverRotation.generation)
        assertNull(regionB.next.coverRotation.shownAtMs)
        assertTrue(regionB.effects.any { it is Effect.CancelCoverRotation })

        // Locale change drops other-locale pools and bumps generation.
        val deLayout = regionB.next.activeLayout.copy(locale = "de")
        val inDe = reducer.reduce(regionB.next, Action.Saved(regionB.next.nextRequestId, deLayout)).next
        assertTrue(inDe.coverRotation.pools.isEmpty())
    }

    @Test
    fun delayedSecondFrameArmsRemainingOrAdvancesImmediately() {
        // Pool has 2 entries, only 1 ready.
        val s1 = settleOnNetflixWithPool(count = 2, readyCount = 1)
        val gen = s1.coverRotation.generation
        val visTr = reducer.reduce(s1, Action.CoverFrameVisible(gen, "e1", "v1", nowMs = 1_000L))
        assertTrue(visTr.effects.none { it is Effect.ScheduleCoverRotation })
        assertEquals(1_000L, visTr.next.coverRotation.shownAtMs)

        // Branch A: 2nd frame ready at 4s elapsed -> arm remaining 5,000ms.
        val early = reducer.reduce(
            visTr.next,
            Action.CoverPoolUpdated(pool(entries = slots(2, readyCount = 2)), nowMs = 5_000L)
        )
        assertEquals(listOf(Effect.ScheduleCoverRotation(gen, 5_000L)), early.effects)
        assertEquals("e1", early.next.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        // Branch B: 2nd frame ready at 11s elapsed -> advance immediately to e2.
        val late = reducer.reduce(
            visTr.next,
            Action.CoverPoolUpdated(pool(entries = slots(2, readyCount = 2)), nowMs = 12_000L)
        )
        assertEquals("e2", late.next.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertNull(late.next.coverRotation.shownAtMs)
        assertTrue(late.effects.none { it is Effect.ScheduleCoverRotation })
    }

    @Test
    fun singleItemFeedNeverArmsTimerAndMissingSecondFrameSetsStepDue() {
        val one = settleOnNetflixWithPool(count = 1, readyCount = 1)
        val visOne = reducer.reduce(one, Action.CoverFrameVisible(one.coverRotation.generation, "e1", "v1", nowMs = 300L))
        assertTrue(visOne.effects.none { it is Effect.ScheduleCoverRotation })
        assertFalse(visOne.next.coverRotation.stepDue)

        // 2-item pool with only 1 ready: confirmed re-entry sets stepDue, then advances when 2nd arrives.
        val twoOnlyOne = settleOnNetflixWithPool(count = 2, readyCount = 1)
        val toSettings = reducer.reduce(twoOnlyOne, Action.Move(Direction.RIGHT)).next
            .let { reducer.reduce(it, Action.Move(Direction.RIGHT)).next }
            .let { reducer.reduce(it, Action.HeroReady(it.heroRevision, settingsId.raw)).next }
        val backNetflix = reducer.reduce(toSettings, Action.Move(Direction.LEFT)).next
            .let { reducer.reduce(it, Action.Move(Direction.LEFT)).next }
            .let { reducer.reduce(it, Action.HeroReady(it.heroRevision, netflixId.raw)).next }
        assertTrue(backNetflix.coverRotation.stepDue)
        assertEquals("e1", backNetflix.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        val secondReady = reducer.reduce(
            backNetflix,
            Action.CoverPoolUpdated(pool(entries = slots(2, readyCount = 2)), nowMs = 4_000L)
        ).next
        assertFalse(secondReady.coverRotation.stepDue)
        assertEquals("e2", secondReady.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
    }

    @Test
    fun feedRefreshPreservesIdOrFallsBackToNearestAndDetectsReplacedBytes() {
        val s1 = settleOnNetflixWithPool(count = 4)
        val vis = reducer.reduce(s1, Action.CoverFrameVisible(s1.coverRotation.generation, "e1", "v1", nowMs = 300L)).next
        val atE3 = reducer.reduce(vis, Action.CoverRotationTick(vis.coverRotation.generation, nowMs = 9_300L)).next
            .let { reducer.reduce(it, Action.CoverFrameVisible(it.coverRotation.generation, "e2", "v2", nowMs = 9_500L)).next }
            .let { reducer.reduce(it, Action.CoverRotationTick(it.coverRotation.generation, nowMs = 18_500L)).next }
        assertEquals("e3", atE3.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        // Refresh reorders list but keeps e3 -> stays on e3.
        val reordered = listOf(
            CoverPoolSlot("e9", true, "v9"),
            CoverPoolSlot("e3", true, "v3"),
            CoverPoolSlot("e1", true, "v1")
        )
        val kept = reducer.reduce(atE3, Action.CoverPoolUpdated(pool(entries = reordered), nowMs = 19_000L)).next
        assertEquals("e3", kept.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertEquals(1, kept.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.lastIndex)

        val shownE3 = reducer.reduce(kept, Action.CoverFrameVisible(kept.coverRotation.generation, "e3", "v3", nowMs = 19_100L)).next

        // Replaced bytes under same ID "e3" ("v3" -> "v3-new") clears shownAtMs and bumps generation.
        val replacedBytes = listOf(
            CoverPoolSlot("e9", true, "v9"),
            CoverPoolSlot("e3", true, "v3-new"),
            CoverPoolSlot("e1", true, "v1")
        )
        val updated = reducer.reduce(shownE3, Action.CoverPoolUpdated(pool(entries = replacedBytes), nowMs = 20_000L))
        assertNotEquals(shownE3.coverRotation.generation, updated.next.coverRotation.generation)
        assertNull(updated.next.coverRotation.shownAtMs)
        assertTrue(updated.effects.any { it is Effect.CancelCoverRotation })

        // Missing selected ID "e3" picks nearest ready entry to lastIndex=1 (tie -> index 0 "e9").
        val removed = listOf(
            CoverPoolSlot("e9", true, "v9"),
            CoverPoolSlot("e4", false, "v4"),
            CoverPoolSlot("e1", true, "v1")
        )
        val fallback = reducer.reduce(updated.next, Action.CoverPoolUpdated(pool(entries = removed), nowMs = 21_000L)).next
        assertEquals("e9", fallback.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
    }

    @Test
    fun coverRotationNeverPostponesIdleTimeoutOrEmitsStartIdleTimer() {
        val base = settleOnNetflixWithPool(count = 3)
        val gen = base.coverRotation.generation
        val visTr = reducer.reduce(base, Action.CoverFrameVisible(gen, "e1", "v1", nowMs = 300L))
        assertTrue(visTr.effects.none { it is Effect.StartIdleTimer })

        val tickTr = reducer.reduce(visTr.next, Action.CoverRotationTick(gen, nowMs = 9_300L))
        assertTrue(tickTr.effects.none { it is Effect.StartIdleTimer })
        assertEquals("e2", tickTr.next.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)

        val poolTr = reducer.reduce(tickTr.next, Action.CoverPoolUpdated(pool(entries = slots(3)), nowMs = 9_400L))
        assertTrue(poolTr.effects.none { it is Effect.StartIdleTimer })

        // Original IdleTimeout still enters S19 screensaver and cancels cover rotation.
        val idleTr = reducer.reduce(poolTr.next, Action.IdleTimeout)
        assertEquals(RouteId.S19, idleTr.next.top.id)
        assertTrue(idleTr.effects.any { it is Effect.StartWallpaperCycle })
    }

    @Test
    fun capsuleUpDownPausesAndResumesFreshWithoutAdvancing() {
        val base = settleOnNetflixWithPool(count = 3).let {
            reducer.reduce(it, Action.CoverFrameVisible(it.coverRotation.generation, "e1", "v1", nowMs = 300L)).next
        }
        val upTr = reducer.reduce(base, Action.Move(Direction.UP))
        assertEquals(0L, upTr.next.coverRotation.timerArmedGeneration)
        assertTrue(upTr.effects.any { it is Effect.CancelCoverRotation })
        assertEquals("e1", upTr.next.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertNull(upTr.next.coverRotation.shownAtMs)

        val downTr = reducer.reduce(upTr.next, Action.Move(Direction.DOWN)).next
        assertEquals("e1", downTr.coverRotation.cursorFor("p1", CoverProviderKind.NETFLIX_TMDB)?.selectedId)
        assertNull(downTr.coverRotation.shownEntryId)
        assertNull(downTr.coverRotation.shownContentVersion)
        assertNull(downTr.coverRotation.shownAtMs)

        val reShown = reducer.reduce(
            downTr,
            Action.CoverFrameVisible(downTr.coverRotation.generation, "e1", "v1", nowMs = 15_000L)
        )
        assertEquals(listOf(Effect.ScheduleCoverRotation(downTr.coverRotation.generation, 9_000L)), reShown.effects)
    }

    @Test
    fun pauseWhileHeroSettlingClearsSettlingSoResumeIsNotWedged() {
        val base = settleOnNetflixWithPool(count = 3)
        val moving = reducer.reduce(base, Action.Move(Direction.RIGHT)).next
        assertTrue(moving.heroSettling)

        val paused = reducer.reduce(moving, Action.Pause(1_000L)).next
        assertFalse(paused.heroSettling)

        val resumed = reducer.reduce(paused, Action.Resume(5_000L)).next
        assertFalse(resumed.heroSettling)
        val backOnNetflix = reducer.reduce(
            resumed.copy(heroKey = netflixId.raw, stack = listOf(Frame(RouteId.S02, FocusId(RouteId.S02, "pin0", netflixId)))),
            Action.Visibility(true)
        ).next
        assertEquals(netflixId.raw, backOnNetflix.heroKey)
        val visTr = reducer.reduce(
            backOnNetflix,
            Action.CoverFrameVisible(backOnNetflix.coverRotation.generation, "e1", "v1", nowMs = 5_100L)
        )
        assertEquals(listOf(Effect.ScheduleCoverRotation(backOnNetflix.coverRotation.generation, 9_000L)), visTr.effects)
    }
}
