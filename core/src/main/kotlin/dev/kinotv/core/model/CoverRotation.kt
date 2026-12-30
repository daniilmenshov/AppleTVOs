package dev.kinotv.core.model

enum class CoverProviderKind(val key: String) {
    NETFLIX_TMDB("tmdb"),
    YOUTUBE("youtube"),
    YOUTUBE_MUSIC("music");

    companion object {
        fun forAppKey(appKey: String): CoverProviderKind? = when (appKey) {
            "app:com.netflix.ninja" -> NETFLIX_TMDB
            "app:com.amazon.firetv.youtube" -> YOUTUBE
            "local:yt_music",
            "app:com.google.android.apps.youtube.music",
            "app:com.amazon.firetv.youtube.music" -> YOUTUBE_MUSIC
            else -> null
        }

        fun forItemId(itemId: ItemId?): CoverProviderKind? = itemId?.let { forAppKey(it.raw) }
    }
}

data class CoverPoolSlot(
    val id: String,
    val ready: Boolean,
    val contentVersion: String = ""
)

data class CoverCursorKey(
    val profileId: String,
    val provider: CoverProviderKind
)

data class CoverCursor(
    val selectedId: String? = null,
    val lastIndex: Int = 0
)

data class CoverPoolSnapshot(
    val profileId: String,
    val provider: CoverProviderKind,
    val locale: String,
    val region: String,
    val cacheEpoch: Long,
    val entries: List<CoverPoolSlot>
)

/**
 * Strictly in-memory cover rotation state owned by [UiState] (never persisted in [Layout]).
 */
data class CoverRotationState(
    val cursors: Map<CoverCursorKey, CoverCursor> = emptyMap(),
    val pools: Map<CoverCursorKey, CoverPoolSnapshot> = emptyMap(),
    val lastSettledProfileId: String? = null,
    val lastSettledItemId: ItemId? = null,
    val activeProfileId: String? = null,
    val activeItemId: ItemId? = null,
    val activeProvider: CoverProviderKind? = null,
    val activeLocale: String = Layout.DEFAULT_LOCALE,
    val activeRegion: String = "DE",
    val activeCacheEpoch: Long = 0L,
    val shownEntryId: String? = null,
    val shownContentVersion: String? = null,
    val shownAtMs: Long? = null,
    val stepDue: Boolean = false,
    val pausedOnSameTile: Boolean = false,
    val generation: Long = 0L,
    val timerArmedGeneration: Long = 0L,
    val timerArmedEntryId: String? = null,
    val timerArmedDueAtMs: Long? = null
) {
    fun cursorFor(profileId: String, provider: CoverProviderKind): CoverCursor? =
        cursors[CoverCursorKey(profileId, provider)]

    fun poolFor(profileId: String, provider: CoverProviderKind): CoverPoolSnapshot? =
        pools[CoverCursorKey(profileId, provider)]
}
