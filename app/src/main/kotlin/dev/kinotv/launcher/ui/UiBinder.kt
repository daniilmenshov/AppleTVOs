package dev.kinotv.launcher.ui

import dev.kinotv.core.model.UiState
import dev.kinotv.core.state.KinoReducer

class UiBinder(
    private val sceneHost: SceneHost,
    private val reducer: KinoReducer,
    internal var timeProvider: () -> String,
    internal var dateProvider: () -> String,
    private val blurDisabledProvider: () -> Boolean = { false },
    private val coverLookup: ((profileId: String, appKey: String, locale: String, region: String) -> ResolvedDiskCover?)? = null,
    private val coverEntryLookup: ((profileId: String, appKey: String, locale: String, region: String, entryId: String?) -> ResolvedDiskCover?)? = null
) {
    private var lastRoute: String? = null

    fun bind(state: UiState, snapAnimations: Boolean = false) {
        val model = RenderModelMapper.map(
            state = state,
            reducer = reducer,
            timeText = timeProvider(),
            dateText = dateProvider(),
            disableBlur = blurDisabledProvider(),
            coverLookup = coverLookup,
            coverEntryLookup = coverEntryLookup
        )
        val routeChanged = lastRoute != state.top.id
        lastRoute = state.top.id
        sceneHost.render(model, routeChanged = routeChanged, snapAnimations = snapAnimations)
    }

    /**
     * Fast minute-tick update path: updates only visible clock/date labels without rebinding catalog or tiles.
     */
    fun updateClockOnly() {
        sceneHost.updateClockOnly(timeProvider(), dateProvider())
    }
}
