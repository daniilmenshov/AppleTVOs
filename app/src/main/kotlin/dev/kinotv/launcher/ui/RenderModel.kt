package dev.kinotv.launcher.ui

import dev.kinotv.core.model.Appearance
import dev.kinotv.core.model.Folder
import dev.kinotv.core.model.Item
import dev.kinotv.core.model.ItemCategory
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.RouteId
import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.KinoReducer
import dev.kinotv.launcher.storage.CoverAspect
import java.io.File

data class HeroShowcasePresentation(
    val wallpaperId: String,
    val titleKey: String?,
    val fallbackTitle: String? = null,
    val visualKind: HeroVisualKind = HeroVisualKind.WALLPAPER,
    val showcaseKey: String = wallpaperId,
    val emblemItemId: ItemId? = null,
    val requestKey: HeroRequestKey? = null,
    val localCoverFile: File? = null,
    val localCoverAspect: CoverAspect? = null,
    val coverEntryId: String? = null,
    val coverContentVersion: String = "",
    val rotationGeneration: Long = 0L,
    val selectedCoverEntryId: String? = null,
    val downloadPreloadEntryId: String? = null,
    val nextCover: ResolvedDiskCover? = null
)

data class RenderModel(
    val state: UiState,
    val itemsById: Map<ItemId, Item>,
    val libraryItems: List<Item>,
    val searchResults: List<Item>,
    val s05Options: List<KinoReducer.S05Option>,
    val effectiveAppearance: Appearance,
    val wallpaperId: String,
    val heroTitleKey: String?,
    val heroTitleFallback: String?,
    val timeText: String,
    val dateText: String,
    val disableBlur: Boolean = false,
    val heroShowcase: HeroShowcasePresentation = HeroShowcasePresentation(wallpaperId, heroTitleKey, heroTitleFallback)
)

object RenderModelMapper {
    /**
     * The launcher re-renders its model for every remote key event. Catalog and profile projections
     * only change when their immutable source lists change, so cache exactly those projections.
     * This cache deliberately keeps only the most recent source snapshot for each projection.
     */
    internal val projectionCache = RenderProjectionCache()

    fun wallpaperTitleKey(wpId: String): String = when (wpId) {
        Layout.BUILTIN_WALLPAPERS[1] -> "hero_ocean"
        Layout.BUILTIN_WALLPAPERS[2] -> "hero_dusk"
        Layout.BUILTIN_WALLPAPERS[3] -> "hero_midnight"
        else -> "hero_mountain"
    }

    private val overlayRoutes = setOf(
        RouteId.S05,
        RouteId.S05b,
        RouteId.S05c,
        RouteId.S06b,
        RouteId.S07,
        RouteId.S09,
        RouteId.S13,
        RouteId.S15,
        RouteId.S17,
        RouteId.S25,
        RouteId.S25b
    )

    /**
     * Maps settled S02 focus (state.heroKey) to a synchronized wallpaper/showcase/emblem/dynamic-cover presentation.
     * When overlays (S05/S05b/S05c/S06b/S09/S13/S15/S17/S25/S25b) open above S02 or S03, preserves
     * the underlying showcase instead of snapping back to the profile default (REVIEW-M31, M6.11a/b/g).
     */
    fun resolveHeroShowcase(
        state: UiState,
        itemsById: Map<ItemId, Item>,
        coverLookup: ((profileId: String, appKey: String, locale: String, region: String) -> ResolvedDiskCover?)? = null,
        coverEntryLookup: ((profileId: String, appKey: String, locale: String, region: String, entryId: String?) -> ResolvedDiskCover?)? = null
    ): HeroShowcasePresentation {
        val profile = state.activeLayout.currentProfile()
        val profileWp = profile.wallpaper
        val baseRoute = state.stack.lastOrNull { it.id !in overlayRoutes }?.id ?: state.top.id
        return when (baseRoute) {
            RouteId.S03 -> {
                val wp = Layout.BUILTIN_WALLPAPERS[state.shelfIndex % Layout.BUILTIN_WALLPAPERS.size]
                HeroShowcasePresentation(wp, wallpaperTitleKey(wp), visualKind = HeroVisualKind.WALLPAPER, showcaseKey = wp)
            }
            RouteId.S19 -> {
                val wp = Layout.BUILTIN_WALLPAPERS[state.activeWallpaperIndex % Layout.BUILTIN_WALLPAPERS.size]
                HeroShowcasePresentation(wp, wallpaperTitleKey(wp), visualKind = HeroVisualKind.WALLPAPER, showcaseKey = wp)
            }
            RouteId.S02, RouteId.S04, RouteId.S06a -> {
                val key = state.heroKey
                if (key.isNullOrBlank() || key == "default") {
                    HeroShowcasePresentation(profileWp, null, null, HeroVisualKind.WALLPAPER, profileWp)
                } else {
                    val reqKey = HeroRequestKey(
                        profileId = profile.id,
                        appKey = key,
                        locale = state.activeLayout.locale,
                        region = LocalHeroShowcase.DEFAULT_REGION,
                        revision = state.heroRevision
                    )
                    val provider = dev.kinotv.core.model.CoverProviderKind.forAppKey(key)
                    val rot = state.coverRotation
                    val pool = provider?.let {
                        rot.poolFor(profile.id, it)?.takeIf { p ->
                            p.locale == state.activeLayout.locale && p.cacheEpoch == rot.activeCacheEpoch
                        }
                    }
                    val cursor = provider?.let { rot.cursorFor(profile.id, it) }
                    val selectedEntryId = cursor?.selectedId ?: pool?.entries?.firstOrNull { it.ready }?.id
                    val curIdx = if (pool != null && selectedEntryId != null) {
                        pool.entries.indexOfFirst { it.id == selectedEntryId }.takeIf { it >= 0 }
                            ?: cursor?.lastIndex?.coerceIn(0, (pool.entries.size - 1).coerceAtLeast(0))
                            ?: 0
                    } else 0
                    val downloadPreloadEntryId = if (pool != null && pool.entries.size >= 2) {
                        pool.entries[(curIdx + 1) % pool.entries.size].id
                    } else null
                    val nextReadyEntryId = if (pool != null && pool.entries.size >= 2) {
                        val sz = pool.entries.size
                        (1 until sz).map { pool.entries[(curIdx + it) % sz] }
                            .firstOrNull { it.ready && it.id != selectedEntryId }?.id
                    } else null

                    val diskCover = if (coverEntryLookup != null) {
                        coverEntryLookup(profile.id, key, state.activeLayout.locale, LocalHeroShowcase.DEFAULT_REGION, selectedEntryId)
                    } else {
                        coverLookup?.invoke(profile.id, key, state.activeLayout.locale, LocalHeroShowcase.DEFAULT_REGION)
                    }
                    val nextCover = if (coverEntryLookup != null && nextReadyEntryId != null) {
                        coverEntryLookup(profile.id, key, state.activeLayout.locale, LocalHeroShowcase.DEFAULT_REGION, nextReadyEntryId)
                    } else null

                    if (diskCover != null) {
                        val baseWp = LocalHeroShowcase.resolveLocalWallpaper(key)
                            ?: LocalHeroShowcase.fallbackWallpaperForEmblem(key, profileWp)
                        val versionedKey = if (diskCover.contentVersion.isNotEmpty()) {
                            "cover:$key:${diskCover.entryId}:${diskCover.contentVersion}"
                        } else {
                            "cover:$key:${diskCover.entryId}"
                        }
                        return HeroShowcasePresentation(
                            wallpaperId = baseWp,
                            titleKey = null,
                            fallbackTitle = null,
                            visualKind = HeroVisualKind.DYNAMIC_COVER,
                            showcaseKey = versionedKey,
                            emblemItemId = ItemId(key),
                            requestKey = reqKey,
                            localCoverFile = diskCover.file,
                            localCoverAspect = diskCover.aspect,
                            coverEntryId = diskCover.entryId,
                            coverContentVersion = diskCover.contentVersion,
                            rotationGeneration = rot.generation,
                            selectedCoverEntryId = selectedEntryId ?: diskCover.entryId,
                            downloadPreloadEntryId = downloadPreloadEntryId,
                            nextCover = nextCover
                        )
                    }
                    when {
                        LocalHeroShowcase.hasLocalShowcase(key) -> {
                            val wp = LocalHeroShowcase.resolveLocalWallpaper(key) ?: profileWp
                            HeroShowcasePresentation(
                                wallpaperId = wp,
                                titleKey = null,
                                fallbackTitle = null,
                                visualKind = HeroVisualKind.LOCAL_SHOWCASE,
                                showcaseKey = "showcase:$key:$wp",
                                emblemItemId = ItemId(key),
                                requestKey = reqKey,
                                rotationGeneration = rot.generation,
                                selectedCoverEntryId = selectedEntryId,
                                downloadPreloadEntryId = downloadPreloadEntryId
                            )
                        }
                        LocalHeroShowcase.isKnownEmblemKey(key) || itemsById.containsKey(ItemId(key)) -> {
                            val baseWp = LocalHeroShowcase.fallbackWallpaperForEmblem(key, profileWp)
                            HeroShowcasePresentation(
                                wallpaperId = baseWp,
                                titleKey = null,
                                fallbackTitle = null,
                                visualKind = HeroVisualKind.APP_EMBLEM,
                                showcaseKey = "emblem:$key",
                                emblemItemId = ItemId(key),
                                requestKey = reqKey,
                                rotationGeneration = rot.generation,
                                selectedCoverEntryId = selectedEntryId,
                                downloadPreloadEntryId = downloadPreloadEntryId
                            )
                        }
                        else -> HeroShowcasePresentation(
                            profileWp, null, null, HeroVisualKind.WALLPAPER, profileWp,
                            requestKey = reqKey,
                            rotationGeneration = rot.generation,
                            selectedCoverEntryId = selectedEntryId,
                            downloadPreloadEntryId = downloadPreloadEntryId
                        )
                    }
                }
            }
            else -> HeroShowcasePresentation(profileWp, wallpaperTitleKey(profileWp), visualKind = HeroVisualKind.WALLPAPER, showcaseKey = profileWp)
        }
    }

    fun map(
        state: UiState,
        reducer: KinoReducer,
        timeText: String,
        dateText: String,
        disableBlur: Boolean = false,
        coverLookup: ((profileId: String, appKey: String, locale: String, region: String) -> ResolvedDiskCover?)? = null,
        coverEntryLookup: ((profileId: String, appKey: String, locale: String, region: String, entryId: String?) -> ResolvedDiskCover?)? = null
    ): RenderModel {
        val itemsById = projectionCache.itemsById(state)
        val baseApp = state.activeLayout.appearance
        val effectiveApp = baseApp.copy(fontScale = state.effectiveFontScale())
        val hero = resolveHeroShowcase(state, itemsById, coverLookup, coverEntryLookup)
        return RenderModel(
            state = state,
            itemsById = itemsById,
            libraryItems = projectionCache.libraryItems(state, reducer),
            searchResults = projectionCache.searchResults(state, reducer),
            s05Options = projectionCache.s05Options(state, reducer),
            effectiveAppearance = effectiveApp,
            wallpaperId = hero.wallpaperId,
            heroTitleKey = hero.titleKey,
            heroTitleFallback = hero.fallbackTitle,
            timeText = timeText,
            dateText = dateText,
            disableBlur = disableBlur,
            heroShowcase = hero
        )
    }
}

/** Immutable-input memoization for the expensive catalogue projections used during Home focus. */
internal class RenderProjectionCache {
    internal data class Stats(
        val itemIndexBuilds: Long,
        val libraryBuilds: Long,
        val searchBuilds: Long,
        val menuOptionBuilds: Long,
        val cacheHits: Long
    )

    private var indexedProfileId: String? = null
    private var indexedItems: List<Item>? = null
    private var indexedFolders: List<Folder>? = null
    private var indexedItemsById: Map<ItemId, Item>? = null

    private var libraryProfileId: String? = null
    private var libraryItemsSource: List<Item>? = null
    private var libraryFoldersSource: List<Folder>? = null
    private var libraryHiddenSource: List<ItemId>? = null
    private var libraryOrderSource: List<ItemId>? = null
    private var cachedLibraryItems: List<Item>? = null

    private var searchProfileId: String? = null
    private var searchReducer: KinoReducer? = null
    private var searchItemsSource: List<Item>? = null
    private var searchHiddenSource: List<ItemId>? = null
    private var searchQuery: String? = null
    private var searchLocale: String? = null
    private var cachedSearchResults: List<Item>? = null

    private var menuProfileId: String? = null
    private var menuArgument: String? = null
    private var cachedMenuOptions: List<KinoReducer.S05Option>? = null

    private var itemIndexBuilds = 0L
    private var libraryBuilds = 0L
    private var searchBuilds = 0L
    private var menuOptionBuilds = 0L
    private var cacheHits = 0L

    fun itemsById(state: UiState): Map<ItemId, Item> {
        val profile = state.activeLayout.currentProfile()
        val items = state.items
        val folders = profile.folders
        val cached = indexedItemsById
        if (cached != null && indexedProfileId == profile.id && indexedItems === items && indexedFolders === folders) {
            cacheHits++
            return cached
        }

        val out = LinkedHashMap<ItemId, Item>(items.size + folders.size)
        for (item in items) out[item.id] = item
        for (folder in folders) {
            out[folder.itemId] = Item(
                id = folder.itemId,
                name = folder.title,
                packageName = null,
                available = true,
                iconKey = "folder",
                category = ItemCategory.FOLDER,
                styleKey = "purple"
            )
        }
        indexedProfileId = profile.id
        indexedItems = items
        indexedFolders = folders
        indexedItemsById = out
        itemIndexBuilds++
        return out
    }

    fun libraryItems(state: UiState, reducer: KinoReducer): List<Item> {
        val profile = state.activeLayout.currentProfile()
        val cached = cachedLibraryItems
        if (cached != null && libraryProfileId == profile.id && libraryItemsSource === state.items &&
            libraryFoldersSource === profile.folders && libraryHiddenSource === profile.hidden &&
            libraryOrderSource === profile.appOrder
        ) {
            cacheHits++
            return cached
        }
        val result = reducer.libraryItems(state)
        libraryProfileId = profile.id
        libraryItemsSource = state.items
        libraryFoldersSource = profile.folders
        libraryHiddenSource = profile.hidden
        libraryOrderSource = profile.appOrder
        cachedLibraryItems = result
        libraryBuilds++
        return result
    }

    fun searchResults(state: UiState, reducer: KinoReducer): List<Item> {
        val profile = state.activeLayout.currentProfile()
        val cached = cachedSearchResults
        if (cached != null && searchProfileId == profile.id && searchReducer === reducer && searchItemsSource === state.items &&
            searchHiddenSource === profile.hidden && searchQuery == state.searchQuery &&
            searchLocale == state.activeLayout.locale
        ) {
            cacheHits++
            return cached
        }
        val result = reducer.searchResults(state)
        searchProfileId = profile.id
        searchReducer = reducer
        searchItemsSource = state.items
        searchHiddenSource = profile.hidden
        searchQuery = state.searchQuery
        searchLocale = state.activeLayout.locale
        cachedSearchResults = result
        searchBuilds++
        return result
    }

    fun s05Options(state: UiState, reducer: KinoReducer): List<KinoReducer.S05Option> {
        val profileId = state.activeLayout.currentProfile().id
        val argument = state.top.argument
        val cached = cachedMenuOptions
        if (cached != null && menuProfileId == profileId && menuArgument == argument) {
            cacheHits++
            return cached
        }
        val result = reducer.menuOptionsForS05(state)
        menuProfileId = profileId
        menuArgument = argument
        cachedMenuOptions = result
        menuOptionBuilds++
        return result
    }

    fun stats(): Stats = Stats(itemIndexBuilds, libraryBuilds, searchBuilds, menuOptionBuilds, cacheHits)
}
