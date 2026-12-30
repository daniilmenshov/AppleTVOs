package dev.kinotv.launcher.ui.widgets

import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import dev.kinotv.launcher.storage.AerialClip

/**
 * Minimal abstraction over [MediaPlayer] so unit/Robolectric tests can strictly enforce
 * state-machine rules (e.g. never calling `stop()` while `PREPARING` or `IDLE`).
 */
interface MediaPlayerBackend {
    fun setDisplay(holder: SurfaceHolder?)
    fun setDataSource(path: String)
    fun setVolume(left: Float, right: Float)
    fun setLooping(looping: Boolean)
    fun setVideoScalingMode(mode: Int)
    fun setOnPreparedListener(listener: (() -> Unit)?)
    fun setOnInfoListener(listener: ((what: Int, extra: Int) -> Boolean)?)
    fun setOnCompletionListener(listener: (() -> Unit)?)
    fun setOnErrorListener(listener: ((what: Int, extra: Int) -> Boolean)?)
    fun prepareAsync()
    fun start()
    fun stop()
    fun reset()
    fun release()
}

class AndroidMediaPlayerBackend : MediaPlayerBackend {
    private val mp = MediaPlayer()

    override fun setDisplay(holder: SurfaceHolder?) {
        mp.setDisplay(holder)
    }

    override fun setDataSource(path: String) {
        mp.setDataSource(path)
    }

    override fun setVolume(left: Float, right: Float) {
        mp.setVolume(left, right)
    }

    override fun setLooping(looping: Boolean) {
        mp.isLooping = looping
    }

    override fun setVideoScalingMode(mode: Int) {
        mp.setVideoScalingMode(mode)
    }

    override fun setOnPreparedListener(listener: (() -> Unit)?) {
        if (listener == null) mp.setOnPreparedListener(null)
        else mp.setOnPreparedListener { listener() }
    }

    override fun setOnInfoListener(listener: ((what: Int, extra: Int) -> Boolean)?) {
        if (listener == null) mp.setOnInfoListener(null)
        else mp.setOnInfoListener { _, what, extra -> listener(what, extra) }
    }

    override fun setOnCompletionListener(listener: (() -> Unit)?) {
        if (listener == null) mp.setOnCompletionListener(null)
        else mp.setOnCompletionListener { listener() }
    }

    override fun setOnErrorListener(listener: ((what: Int, extra: Int) -> Boolean)?) {
        if (listener == null) mp.setOnErrorListener(null)
        else mp.setOnErrorListener { _, what, extra -> listener(what, extra) }
    }

    override fun prepareAsync() {
        mp.prepareAsync()
    }

    override fun start() {
        mp.start()
    }

    override fun stop() {
        mp.stop()
    }

    override fun reset() {
        mp.reset()
    }

    override fun release() {
        mp.release()
    }
}

data class AerialPlaybackState(
    val isVideoActive: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val currentClip: AerialClip? = null,
    val isStaticFallback: Boolean = true
)

/**
 * Single-MediaPlayer silent H.264 Aerial controller for S19 (M6.11c).
 *
 * Guarantees:
 * - Zero audio focus usage (always muted `setVolume(0f, 0f)`).
 * - Never calls `setScreenOnWhilePlaying(true)` (respects Fire TV sleep).
 * - Never calls `stop()` while `IDLE` or `PREPARING`.
 * - Single idempotent `releaseAll()` path shared by wake, onPause, error, surface destruction,
 *   and incoming AirPlay preemption (`PAIRING`/`CONNECTING`/`STREAMING`).
 * - Strict generation + identity + surface + AirPlay guards on every late callback.
 */
class AerialPlayerController(
    private val surfaceView: SurfaceView,
    private val playerFactory: () -> MediaPlayerBackend = { AndroidMediaPlayerBackend() },
    private val onStateChanged: (AerialPlaybackState) -> Unit = {}
) {
    enum class PlayerPhase {
        IDLE,
        PREPARING,
        PREPARED,
        STARTED
    }

    private var activeGeneration: Long = 0L
    var currentPhase: PlayerPhase = PlayerPhase.IDLE
        private set
    private var player: MediaPlayerBackend? = null
    private var surfaceValid: Boolean = false
    private var sessionRequested: Boolean = false
    private var airPlayBlocked: Boolean = false
    private var playlist: List<AerialClip> = emptyList()
    private var playlistKey: List<String> = emptyList()
    private var exhaustedPlaylistKey: List<String>? = null
    private var clipIndex: Int = 0
    private val failedPaths = HashSet<String>()

    var currentState: AerialPlaybackState = AerialPlaybackState()
        private set

    val isVideoActive: Boolean get() = currentState.isVideoActive
    val isFirstFrameRendered: Boolean get() = currentState.firstFrameRendered
    val currentClip: AerialClip? get() = currentState.currentClip
    val hasActivePlayer: Boolean get() = player != null

    private val holderCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            surfaceValid = true
            if (sessionRequested && !airPlayBlocked && player == null && playlist.isNotEmpty()) {
                beginPrepareCurrentClip()
            }
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            // Surface scaling is handled by VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING.
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceValid = false
            activeGeneration++
            releasePlayerInternal(keepSessionRequested = false)
            emitState(AerialPlaybackState())
        }
    }

    init {
        surfaceView.holder.addCallback(holderCallback)
    }

    fun activate(clips: List<AerialClip>, airPlayBlocked: Boolean) {
        if (airPlayBlocked || clips.isEmpty()) {
            this.airPlayBlocked = airPlayBlocked
            releaseAll(if (airPlayBlocked) "airplay_blocked" else "no_clips")
            return
        }

        val newKey = clips.map { it.file.absolutePath }
        if (exhaustedPlaylistKey == newKey && !airPlayBlocked) {
            // All clips in this exact playlist already failed during this S19 visit; stay in static fallback.
            if (surfaceView.visibility != View.GONE) {
                surfaceView.visibility = View.GONE
            }
            return
        }
        if (sessionRequested && !this.airPlayBlocked && newKey == playlistKey &&
            (player != null || !surfaceValid)
        ) {
            // Already active on the same playlist: keep smooth playback without restarting.
            if (surfaceView.visibility != View.VISIBLE) {
                surfaceView.visibility = View.VISIBLE
            }
            return
        }

        releaseAll("restart")
        this.airPlayBlocked = false
        sessionRequested = true
        playlist = clips
        playlistKey = newKey
        clipIndex = 0
        failedPaths.clear()
        surfaceView.visibility = View.VISIBLE

        if (isSurfaceCurrentlyValid()) {
            surfaceValid = true
            beginPrepareCurrentClip()
        } else {
            // Surface will trigger surfaceCreated(); keep static cover visible until first frame.
            emitState(
                AerialPlaybackState(
                    isVideoActive = true,
                    firstFrameRendered = false,
                    currentClip = clips.firstOrNull(),
                    isStaticFallback = false
                )
            )
        }
    }

    fun deactivate(@Suppress("UNUSED_PARAMETER") reason: String) {
        releaseAll(reason)
    }

    /**
     * Single idempotent cleanup path shared across first-key wake, onPause, errors,
     * surface destruction, and incoming AirPlay (`PAIRING`/`CONNECTING`/`STREAMING`).
     */
    fun releaseAll(reason: String) {
        val preserveExhausted = reason == "all_clips_failed"
        val lastKey = playlistKey
        activeGeneration++
        sessionRequested = false
        playlist = emptyList()
        playlistKey = emptyList()
        exhaustedPlaylistKey = if (preserveExhausted) lastKey else null
        clipIndex = 0
        failedPaths.clear()
        releasePlayerInternal(keepSessionRequested = false)
        if (surfaceView.visibility != View.GONE) {
            surfaceView.visibility = View.GONE
        }
        emitState(AerialPlaybackState())
    }

    internal fun setSurfaceReadyForTest(ready: Boolean) {
        surfaceValid = ready
        if (ready && sessionRequested && !airPlayBlocked && player == null && playlist.isNotEmpty()) {
            beginPrepareCurrentClip()
        }
    }

    internal fun simulateSurfaceDestroyedForTest() {
        surfaceValid = false
        activeGeneration++
        releasePlayerInternal(keepSessionRequested = false)
        emitState(AerialPlaybackState())
    }

    private fun isSurfaceCurrentlyValid(): Boolean {
        if (surfaceValid) return true
        return try {
            surfaceView.holder?.surface?.isValid == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun beginPrepareCurrentClip() {
        if (!sessionRequested || !surfaceValid || airPlayBlocked || playlist.isEmpty()) {
            return
        }
        val clip = nextAvailableClip()
        if (clip == null) {
            releaseAll("all_clips_failed")
            return
        }

        val gen = ++activeGeneration
        val mp = try {
            playerFactory()
        } catch (_: Throwable) {
            handleClipFailure(clip)
            return
        }

        player = mp
        currentPhase = PlayerPhase.PREPARING
        emitState(
            AerialPlaybackState(
                isVideoActive = true,
                firstFrameRendered = false,
                currentClip = clip,
                isStaticFallback = false
            )
        )

        mp.setOnPreparedListener {
            if (gen != activeGeneration || player !== mp || !sessionRequested || !surfaceValid || airPlayBlocked) {
                safeDropOrphan(mp)
                return@setOnPreparedListener
            }
            currentPhase = PlayerPhase.PREPARED
            try {
                mp.setVolume(0f, 0f)
                mp.setLooping(playlist.size <= 1)
                mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                mp.start()
                currentPhase = PlayerPhase.STARTED
            } catch (_: Throwable) {
                handleClipFailure(clip)
            }
        }

        mp.setOnInfoListener { what, _ ->
            if (gen != activeGeneration || player !== mp || !sessionRequested || !surfaceValid || airPlayBlocked) {
                return@setOnInfoListener false
            }
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                emitState(
                    AerialPlaybackState(
                        isVideoActive = true,
                        firstFrameRendered = true,
                        currentClip = clip,
                        isStaticFallback = false
                    )
                )
                true
            } else {
                false
            }
        }

        mp.setOnCompletionListener {
            if (gen != activeGeneration || player !== mp || !sessionRequested || !surfaceValid || airPlayBlocked) {
                return@setOnCompletionListener
            }
            if (playlist.size <= 1) return@setOnCompletionListener
            clipIndex = (clipIndex + 1) % playlist.size
            releasePlayerInternal(keepSessionRequested = true)
            beginPrepareCurrentClip()
        }

        mp.setOnErrorListener { _, _ ->
            if (gen != activeGeneration || player !== mp) {
                return@setOnErrorListener true
            }
            handleClipFailure(clip)
            true
        }

        try {
            mp.setDisplay(surfaceView.holder)
            mp.setDataSource(clip.file.absolutePath)
            mp.prepareAsync()
        } catch (_: Throwable) {
            handleClipFailure(clip)
        }
    }

    private fun nextAvailableClip(): AerialClip? {
        if (playlist.isEmpty()) return null
        val count = playlist.size
        for (offset in 0 until count) {
            val idx = (clipIndex + offset) % count
            val candidate = playlist[idx]
            if (candidate.file.absolutePath !in failedPaths) {
                clipIndex = idx
                return candidate
            }
        }
        return null
    }

    private fun handleClipFailure(failedClip: AerialClip) {
        failedPaths.add(failedClip.file.absolutePath)
        activeGeneration++
        releasePlayerInternal(keepSessionRequested = true)
        if (!sessionRequested || !surfaceValid || airPlayBlocked) {
            emitState(AerialPlaybackState())
            return
        }
        val next = nextAvailableClip()
        if (next != null) {
            beginPrepareCurrentClip()
        } else {
            releaseAll("all_clips_failed")
        }
    }

    private fun releasePlayerInternal(keepSessionRequested: Boolean) {
        val mp = player
        val prevPhase = currentPhase
        player = null
        currentPhase = PlayerPhase.IDLE
        if (!keepSessionRequested) {
            sessionRequested = false
        }
        if (mp != null) {
            try { mp.setOnPreparedListener(null) } catch (_: Throwable) {}
            try { mp.setOnInfoListener(null) } catch (_: Throwable) {}
            try { mp.setOnCompletionListener(null) } catch (_: Throwable) {}
            try { mp.setOnErrorListener(null) } catch (_: Throwable) {}
            try { mp.setDisplay(null) } catch (_: Throwable) {}
            // Strictly enforce MediaPlayer state machine: never stop() in IDLE or PREPARING.
            if (prevPhase == PlayerPhase.PREPARED || prevPhase == PlayerPhase.STARTED) {
                try { mp.stop() } catch (_: Throwable) {}
            }
            try { mp.reset() } catch (_: Throwable) {}
            try { mp.release() } catch (_: Throwable) {}
        }
    }

    private fun safeDropOrphan(mp: MediaPlayerBackend) {
        if (player === mp) {
            releasePlayerInternal(keepSessionRequested = false)
            return
        }
        // Already detached & released by releasePlayerInternal(); never double-release or stop().
    }

    private fun emitState(next: AerialPlaybackState) {
        if (currentState == next) return
        currentState = next
        onStateChanged(next)
    }
}
