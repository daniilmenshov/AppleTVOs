package dev.kinotv.launcher.ui

import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.FocusId
import dev.kinotv.core.model.Frame
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.Profile
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.ui.widgets.DockContentKey
import dev.kinotv.launcher.ui.widgets.WallpaperRequestState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderProjectionCacheTest {
    @Test
    fun menuCacheMatchesReducerWhenTargetChanges() {
        val cache = RenderProjectionCache()
        val reducer = KinoReducer()
        val initial = UiState.initial(Layout.safeDefault(onboarded = true))
        val arguments = listOf("", ItemId.LOCAL_SETTINGS.raw, ItemId.LOCAL_YT_MUSIC.raw,
            ItemId.app("com.example.app").raw, ItemId.LOCAL_SETTINGS.raw)
        for (argument in arguments) {
            val state = initial.copy(stack = listOf(Frame(RouteId.S05, FocusId(RouteId.S05, "row0"), argument = argument)))
            assertEquals(reducer.menuOptionsForS05(state), cache.s05Options(state, reducer))
        }
    }
    @Test
    fun returningToDisplayedWallpaperInvalidatesOlderDecodeAndResumeCanRetry() {
        val requests = WallpaperRequestState()
        val loadA = requests.request("A", currentKey = "", hasCurrentBitmap = false, forceImmediate = false)
        assertTrue(loadA != null)
        assertTrue(requests.isCurrent(loadA!!))
        requests.complete(loadA)

        // A is visible; B starts a slow background decode.
        val loadB = requests.request("B", currentKey = "A", hasCurrentBitmap = true, forceImmediate = false)
        assertTrue(loadB != null)
        assertTrue(requests.isCurrent(loadB!!))

        // The user returns to A before B completes. B must not cache/apply after this epoch changes.
        assertEquals(null, requests.request("A", currentKey = "A", hasCurrentBitmap = true, forceImmediate = false))
        assertFalse(requests.isCurrent(loadB))
        assertEquals("", requests.pendingKeyForTest())

        // Backgrounding cancels outstanding work; the same wallpaper can be requested again on resume.
        val nextB = requests.request("B", currentKey = "A", hasCurrentBitmap = true, forceImmediate = false)
        assertTrue(nextB != null)
        requests.cancelPending()
        assertFalse(requests.isCurrent(nextB!!))
        val resumedB = requests.request("B", currentKey = "A", hasCurrentBitmap = true, forceImmediate = false)
        assertTrue("a cancelled request must not suppress the resume retry", resumedB != null)
        assertTrue(requests.isCurrent(resumedB!!))
    }

    @Test
    fun focusOnlyRendersReuseCatalogProjections() {
        val netflix = Item(
            id = ItemId.app("com.netflix.ninja"),
            name = "Netflix",
            packageName = "com.netflix.ninja",
            available = true,
            iconKey = "netflix"
        )
        val youtube = Item(
            id = ItemId.app("com.amazon.firetv.youtube"),
            name = "YouTube",
            packageName = "com.amazon.firetv.youtube",
            available = true,
            iconKey = "youtube"
        )
        val folder = Folder("media", "Медиа", listOf(netflix.id, youtube.id))
        val profile = Profile(
            id = "home",
            title = "Дом",
            pins = listOf(netflix.id, youtube.id, null, null, null, null),
            folders = listOf(folder),
            appOrder = listOf(youtube.id, netflix.id, folder.itemId)
        )
        val layout = Layout.safeDefault(onboarded = true).copy(profiles = listOf(profile))
        val items = listOf(netflix, youtube)
        val state = UiState.initial(layout).copy(items = items, catalogLoaded = true)
        val reducer = KinoReducer()
        val cache = RenderProjectionCache()

        val firstItemsById = cache.itemsById(state)
        val firstLibrary = cache.libraryItems(state, reducer)
        val firstSearch = cache.searchResults(state, reducer)
        val firstOptions = cache.s05Options(state, reducer)

        // Simulate 300 focus-only state copies (five complete six-slot dock traversals).
        repeat(300) { index ->
            val focused = state.copy(
                stack = listOf(state.top.copy(focus = state.top.focus.copy(node = "pin${index % 6}")))
            )
            assertSame(firstItemsById, cache.itemsById(focused))
            assertSame(firstLibrary, cache.libraryItems(focused, reducer))
            assertSame(firstSearch, cache.searchResults(focused, reducer))
            assertSame(firstOptions, cache.s05Options(focused, reducer))
        }

        val stats = cache.stats()
        assertEquals("focus must not rebuild the app index", 1L, stats.itemIndexBuilds)
        assertEquals("focus must not filter/order the library", 1L, stats.libraryBuilds)
        assertEquals("unchanged query must reuse search results", 1L, stats.searchBuilds)
        assertEquals("unchanged menu route must reuse options", 1L, stats.menuOptionBuilds)
        assertEquals("four projections hit on each focus render", 1_200L, stats.cacheHits)

        // Explicitly report operation counts instead of claiming device frame time from a JVM test.
        val uncachedProjectionBuilds = 301L * 4L
        val cachedProjectionBuilds = stats.itemIndexBuilds + stats.libraryBuilds +
            stats.searchBuilds + stats.menuOptionBuilds
        assertEquals(1_204L, uncachedProjectionBuilds)
        assertEquals(4L, cachedProjectionBuilds)
    }

    @Test
    fun catalogAndProfileEditsInvalidateOnlyAffectedProjections() {
        val app = Item(
            id = ItemId.app("com.example.video"),
            name = "Video",
            packageName = "com.example.video",
            available = true,
            iconKey = "video"
        )
        val profile = Profile(
            id = "home",
            title = "Дом",
            pins = listOf(app.id, null, null, null, null, null),
            folders = listOf(Folder("media", "Медиа")),
            appOrder = listOf(app.id)
        )
        val layout = Layout.safeDefault(onboarded = true).copy(profiles = listOf(profile))
        val base = UiState.initial(layout).copy(items = listOf(app), catalogLoaded = true)
        val reducer = KinoReducer()
        val cache = RenderProjectionCache()

        val initialIndex = cache.itemsById(base)
        val initialLibrary = cache.libraryItems(base, reducer)
        val initialSearch = cache.searchResults(base, reducer)

        val changedOrder = base.copy(
            layout = base.layout.updateCurrentProfile { it.copy(appOrder = listOf(it.folders.single().itemId, app.id)) }
        )
        assertSame(initialIndex, cache.itemsById(changedOrder))
        assertTrue(initialLibrary !== cache.libraryItems(changedOrder, reducer))
        assertSame(initialSearch, cache.searchResults(changedOrder, reducer))

        val changedFolder = changedOrder.copy(
            layout = changedOrder.layout.updateCurrentProfile { it.copy(folders = listOf(it.folders.single().copy(title = "Коллекция"))) }
        )
        assertTrue(initialIndex !== cache.itemsById(changedFolder))
        assertTrue(initialLibrary !== cache.libraryItems(changedFolder, reducer))
        assertEquals("Коллекция", cache.itemsById(changedFolder)[Folder("media", "Коллекция").itemId]?.name)
    }

    @Test
    fun dockContentKeyIgnoresFocusButDetectsContentChanges() {
        val item = Item(
            id = ItemId.app("com.example.video"),
            name = "Video",
            packageName = "com.example.video",
            available = true,
            iconKey = "video"
        )
        val pins = listOf<ItemId?>(item.id, null, null, null, null, null)
        val itemsById = mapOf(item.id to item)
        val library = listOf(item)
        val appearance = Appearance()
        fun key(
            profileId: String = "home",
            items: Map<ItemId, Item> = itemsById,
            libraryItems: List<Item> = library,
            scale: Float = 1f,
            replacingPackages: Set<String> = emptySet()
        ) = DockContentKey(
            profileId = profileId,
            pins = pins,
            itemsById = items,
            libraryItems = libraryItems,
            appearance = appearance,
            scale = scale,
            reorderMode = false,
            replacingPackages = replacingPackages,
            catalogLoaded = true,
            catalogQueryFailed = false,
            emptyLabel = "Добавить"
        )

        assertTrue("focus position is not part of this key", key().sameContent(key()))
        assertFalse("profile change must rebind dock", key().sameContent(key(profileId = "guest")))
        assertFalse("new item map must rebind the affected tile", key().sameContent(key(items = itemsById.toMap())))
        assertFalse("new library contents must rebind peeks", key().sameContent(key(libraryItems = library.toList() + item)))
        assertFalse("a scale change must update tile geometry", key().sameContent(key(scale = 0.9f)))
        assertFalse(
            "package replacement must refresh the visible icon/status",
            key().sameContent(key(replacingPackages = setOf("com.example.video")))
        )
    }

    @Test
    fun profileSwitchInvalidatesProjectionCacheWithIdenticalEmptyLists() {
        val cache = RenderProjectionCache()
        val reducer = KinoReducer()
        val item = Item(
            id = ItemId.app("com.example.video"),
            name = "Video",
            packageName = "com.example.video",
            available = true,
            iconKey = "video"
        )
        val p1 = dev.kinotv.core.model.Profile("p1", "One", Layout.defaultPins())
        val p2 = dev.kinotv.core.model.Profile("p2", "Two", Layout.defaultPins())
        val layout1 = Layout(activeProfile = "p1", profiles = listOf(p1, p2))
        val state1 = UiState.initial(layout1).copy(items = listOf(item))
        val state2 = state1.copy(layout = layout1.copy(activeProfile = "p2"))

        cache.itemsById(state1)
        cache.libraryItems(state1, reducer)
        cache.searchResults(state1, reducer)
        assertEquals(1L, cache.stats().itemIndexBuilds)
        assertEquals(1L, cache.stats().libraryBuilds)
        assertEquals(1L, cache.stats().searchBuilds)

        // Switching to p2 (which also has emptyList() folders/hidden/appOrder) must rebuild projections
        cache.itemsById(state2)
        cache.libraryItems(state2, reducer)
        cache.searchResults(state2, reducer)
        assertEquals(2L, cache.stats().itemIndexBuilds)
        assertEquals(2L, cache.stats().libraryBuilds)
        assertEquals(2L, cache.stats().searchBuilds)
    }
}
