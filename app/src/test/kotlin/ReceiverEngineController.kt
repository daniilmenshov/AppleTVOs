package dev.kinotv.receiver.lab.engine

import dev.kinotv.ipc.ReceiverSnapshotParcel
import java.util.UUID

/**
 * Pure JVM-testable state machine governing the isolated KinoTV AirPlay receiver (M4.2 / M4.3).
 *
 * Guarantees:
 * - Zero PIN codes, sender IPs, MAC addresses, or media URIs in snapshots or diagnostic ring buffer.
 * - OFF always wins over delayed start/advertisement callbacks.
 * - ADVERTISED requires explicit NSD registration confirmation (10s timeout).
 * - PAIRING holds PIN in memory only; second sender receives BUSY without replacing active session.
 * - CONNECTING waits up to 10s for real decoded first frame (or audio-only playout).
 * - Reject/stop/timeout/network loss revoke registrations, rotate PIN, disconnect clients,
 *   abandon audio focus, and release wake locks/codecs immediately.
 */
class ReceiverEngineController(
    private val driver: EngineDriver,
    private val clock: Clock,
    private val scheduler: Scheduler,
    private val audioFocus: AudioFocusPort,
    private val network: NetworkPort,
    private val instanceId: String = UUID.randomUUID().toString(),
    private val advertisedName: String = "Кино ТВ"
) {
    enum class FocusEvent { GAIN, LOSS, LOSS_TRANSIENT, LOSS_TRANSIENT_CAN_DUCK }

    data class DiagnosticEntry(
        val relativeMs: Long,
        val stage: String,
        val code: String
    )

    interface EngineDriver {
        fun start()
        fun stop()
        fun stop(onStopped: () -> Unit) {
            stop()
            onStopped()
        }
        fun rejectAndRotatePin()
        fun stopSessionAndRotatePin()
        fun acquireSessionWakeLock()
        fun releaseSessionWakeLock()
        fun setAudioMuted(muted: Boolean)
        fun setAudioDucking(ducking: Boolean)
    }

    interface Clock {
        fun elapsedMs(): Long
    }

    interface Scheduler {
        fun schedule(key: String, delayMs: Long, task: () -> Unit)
        fun cancel(key: String)
        fun cancelAll()
    }

    interface AudioFocusPort {
        fun requestFocus(listener: (FocusEvent) -> Unit): Boolean
        fun abandonFocus()
    }

    interface NetworkPort {
        fun isNetworkAvailable(): Boolean
        fun registerCallback() {}
        fun unregisterCallback() {}
    }

    private val lock = Any()
    private val originMs = clock.elapsedMs()
    private val listeners = linkedSetOf<(ReceiverSnapshotParcel) -> Unit>()
    private val diagnostics = ArrayDeque<DiagnosticEntry>(MAX_DIAGNOSTICS)

    private var sequence = 1L
    private var sessionCounter = 0L
    private var stopGeneration = 0L
    private var pendingStopUserNotification = false
    private var mode = ReceiverSnapshotParcel.MODE_OFF
    private var state = ReceiverSnapshotParcel.STATE_OFF
    private var registered = false
    private var networkRegistered = false
    private var wakeLockHeld = false
    private var sessionId: String? = null
    private var mediaType = ReceiverSnapshotParcel.MEDIA_NONE
    private var errorCode = ReceiverSnapshotParcel.ERROR_NONE
    private var errorStage: String? = null
    private var currentPin: String? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var retryCount = 0
    private var rejectedBusyCount = 0

    @Volatile var onSessionUiRequested: (() -> Unit)? = null

    fun snapshot(): ReceiverSnapshotParcel = synchronized(lock) { buildSnapshotLocked() }

    fun isServerDesired(): Boolean = synchronized(lock) { mode != ReceiverSnapshotParcel.MODE_OFF }

    /** In-memory only for local ReceiverSessionActivity. Never sent over IPC or logged. */
    fun localPin(): String? = synchronized(lock) {
        if (state == ReceiverSnapshotParcel.STATE_PAIRING) currentPin else null
    }

    fun localVideoSize(): Pair<Int, Int> = synchronized(lock) { videoWidth to videoHeight }

    fun diagnosticLog(): List<DiagnosticEntry> = synchronized(lock) { diagnostics.toList() }

    fun busyRejections(): Int = synchronized(lock) { rejectedBusyCount }

    fun currentSessionToken(): Long = synchronized(lock) {
        if (state in SESSION_STATES) sessionCounter else 0L
    }

    fun addListener(listener: (ReceiverSnapshotParcel) -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun removeListener(listener: (ReceiverSnapshotParcel) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    fun setMode(newMode: Int, @Suppress("UNUSED_PARAMETER") requestId: Long) {
        val snap: ReceiverSnapshotParcel
        val shouldStart: Boolean
        val shouldStopGen: Long?
        val shouldRegisterNetwork: Boolean
        val shouldUnregisterNetwork: Boolean
        synchronized(lock) {
            if (newMode == ReceiverSnapshotParcel.MODE_OFF) {
                val alreadyOff = (state == ReceiverSnapshotParcel.STATE_OFF && mode == ReceiverSnapshotParcel.MODE_OFF)
                mode = ReceiverSnapshotParcel.MODE_OFF
                pendingStopUserNotification = false
                clearSessionLocked(releaseDriver = true, stopServer = true)
                registered = false
                errorCode = ReceiverSnapshotParcel.ERROR_NONE
                errorStage = null
                retryCount = 0
                shouldUnregisterNetwork = networkRegistered
                networkRegistered = false
                shouldRegisterNetwork = false
                if (alreadyOff) {
                    stopGeneration++
                    state = ReceiverSnapshotParcel.STATE_OFF
                    recordLocked("mode", "off")
                    snap = bumpAndBuildLocked()
                    shouldStopGen = null
                } else {
                    val stopGen = ++stopGeneration
                    state = ReceiverSnapshotParcel.STATE_STOPPING
                    scheduler.schedule(TIMER_STOP, STOP_TIMEOUT_MS) { onStopTimeout(stopGen) }
                    recordLocked("mode", "stopping")
                    snap = bumpAndBuildLocked()
                    shouldStopGen = stopGen
                }
                shouldStart = false
            } else {
                val validMode = if (newMode == ReceiverSnapshotParcel.MODE_ALWAYS) {
                    ReceiverSnapshotParcel.MODE_ALWAYS
                } else {
                    ReceiverSnapshotParcel.MODE_VISIBLE
                }
                if (mode == validMode && state in ACTIVE_OR_STARTING_STATES) {
                    return
                }
                stopGeneration++
                pendingStopUserNotification = false
                scheduler.cancel(TIMER_STOP)
                shouldUnregisterNetwork = false
                shouldRegisterNetwork = !networkRegistered
                networkRegistered = true
                if (state in RUNNING_STATES) {
                    mode = validMode
                    recordLocked("mode", if (validMode == ReceiverSnapshotParcel.MODE_ALWAYS) "always" else "visible")
                    snap = bumpAndBuildLocked()
                    shouldStart = false
                    shouldStopGen = null
                } else {
                    mode = validMode
                    retryCount = 0
                    if (!network.isNetworkAvailable()) {
                        registered = false
                        state = ReceiverSnapshotParcel.STATE_ERROR
                        errorCode = ReceiverSnapshotParcel.ERROR_OFFLINE
                        errorStage = "network"
                        recordLocked("network", "offline")
                        snap = bumpAndBuildLocked()
                        shouldStart = false
                        shouldStopGen = null
                    } else {
                        registered = false
                        errorCode = ReceiverSnapshotParcel.ERROR_NONE
                        errorStage = null
                        state = ReceiverSnapshotParcel.STATE_STARTING
                        recordLocked("start", "starting")
                        scheduler.schedule(TIMER_START, START_TIMEOUT_MS) { onStartTimeout() }
                        snap = bumpAndBuildLocked()
                        shouldStart = true
                        shouldStopGen = null
                    }
                }
            }
        }
        if (shouldUnregisterNetwork) {
            network.unregisterCallback()
        } else if (shouldRegisterNetwork) {
            network.registerCallback()
        }
        notifyListeners(snap)
        if (shouldStopGen != null) {
            driver.stop { onStopCompleted(shouldStopGen) }
        } else if (shouldStart) {
            driver.start()
        }
    }

    /**
     * Explicit user-initiated stop from the foreground service notification.
     * Emits ERROR_STAGE_USER_STOPPED once teardown completes so KinoTV persists OFF instead of auto-restarting.
     */
    fun stopFromNotification() {
        val snap: ReceiverSnapshotParcel
        val shouldUnregisterNetwork: Boolean
        val stopGen: Long?
        synchronized(lock) {
            val alreadyOff = (state == ReceiverSnapshotParcel.STATE_OFF && mode == ReceiverSnapshotParcel.MODE_OFF)
            mode = ReceiverSnapshotParcel.MODE_OFF
            clearSessionLocked(releaseDriver = true, stopServer = true)
            registered = false
            errorCode = ReceiverSnapshotParcel.ERROR_NONE
            retryCount = 0
            shouldUnregisterNetwork = networkRegistered
            networkRegistered = false
            if (alreadyOff) {
                stopGeneration++
                pendingStopUserNotification = false
                errorStage = ERROR_STAGE_USER_STOPPED
                state = ReceiverSnapshotParcel.STATE_OFF
                recordLocked("mode", "user_stopped_notification")
                snap = bumpAndBuildLocked()
                stopGen = null
            } else {
                val g = ++stopGeneration
                pendingStopUserNotification = true
                errorStage = null
                state = ReceiverSnapshotParcel.STATE_STOPPING
                scheduler.schedule(TIMER_STOP, STOP_TIMEOUT_MS) { onStopTimeout(g) }
                recordLocked("mode", "stopping_notification")
                snap = bumpAndBuildLocked()
                stopGen = g
            }
        }
        if (shouldUnregisterNetwork) {
            network.unregisterCallback()
        }
        notifyListeners(snap)
        if (stopGen != null) {
            driver.stop { onStopCompleted(stopGen) }
        }
    }

    private fun onStopCompleted(stopGen: Long) {
        val snap = synchronized(lock) {
            if (stopGen != stopGeneration || mode != ReceiverSnapshotParcel.MODE_OFF || state != ReceiverSnapshotParcel.STATE_STOPPING) {
                return
            }
            scheduler.cancel(TIMER_STOP)
            val fromNotification = pendingStopUserNotification
            pendingStopUserNotification = false
            errorCode = ReceiverSnapshotParcel.ERROR_NONE
            errorStage = if (fromNotification) ERROR_STAGE_USER_STOPPED else null
            state = ReceiverSnapshotParcel.STATE_OFF
            recordLocked("mode", if (fromNotification) "user_stopped_notification" else "off")
            bumpAndBuildLocked()
        }
        notifyListeners(snap)
    }

    private fun onStopTimeout(stopGen: Long) {
        val snap = synchronized(lock) {
            if (stopGen != stopGeneration || mode != ReceiverSnapshotParcel.MODE_OFF || state != ReceiverSnapshotParcel.STATE_STOPPING) {
                return
            }
            pendingStopUserNotification = false
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_TIMEOUT
            errorStage = "stop"
            recordLocked("mode", "stop_timeout")
            bumpAndBuildLocked()
        }
        notifyListeners(snap)
    }

    fun onEngineAdvertised(@Suppress("UNUSED_PARAMETER") port: Int) {
        val snap = synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF || state != ReceiverSnapshotParcel.STATE_STARTING) {
                return
            }
            scheduler.cancel(TIMER_START)
            registered = true
            state = ReceiverSnapshotParcel.STATE_ADVERTISED
            errorCode = ReceiverSnapshotParcel.ERROR_NONE
            errorStage = null
            retryCount = 0
            recordLocked("register", "advertised")
            bumpAndBuildLocked()
        }
        notifyListeners(snap)
    }

    fun onEngineRegisterFailed(code: Int) {
        val snap = synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF) return
            scheduler.cancel(TIMER_START)
            registered = false
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_REGISTER_FAILED
            errorStage = "register"
            recordLocked("register", "failed_$code")
            bumpAndBuildLocked()
        }
        driver.stop()
        notifyListeners(snap)
    }

    fun onEngineStartFailed(stage: String, detail: String) {
        val snap = synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF) return
            scheduler.cancel(TIMER_START)
            registered = false
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_REGISTER_FAILED
            errorStage = stage
            recordLocked(stage, detail)
            bumpAndBuildLocked()
        }
        driver.stop()
        notifyListeners(snap)
    }

    fun onEngineConnectionInit() {
        synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF || !registered) return
            recordLocked("conn", "init")
        }
    }

    fun onEngineDisplayPin(pin: String) {
        val snap: ReceiverSnapshotParcel
        var requestUi = false
        synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF || !registered) return
            if (state == ReceiverSnapshotParcel.STATE_PAIRING) {
                if (currentPin != pin) {
                    rejectedBusyCount++
                    recordLocked("pairing", "busy")
                }
                return
            }
            if (state == ReceiverSnapshotParcel.STATE_CONNECTING || state == ReceiverSnapshotParcel.STATE_STREAMING) {
                rejectedBusyCount++
                recordLocked("session", "busy")
                return
            }
            if (state != ReceiverSnapshotParcel.STATE_ADVERTISED) return
            sessionCounter++
            sessionId = "s-$sessionCounter"
            currentPin = pin
            mediaType = ReceiverSnapshotParcel.MEDIA_NONE
            videoWidth = 0
            videoHeight = 0
            errorCode = ReceiverSnapshotParcel.ERROR_NONE
            errorStage = null
            state = ReceiverSnapshotParcel.STATE_PAIRING
            wakeLockHeld = true
            driver.acquireSessionWakeLock()
            scheduler.schedule(TIMER_PAIRING, PAIRING_TIMEOUT_MS) { onPairingTimeout() }
            recordLocked("pairing", "pin_prompt")
            snap = bumpAndBuildLocked()
            requestUi = true
        }
        notifyListeners(snap)
        if (requestUi) onSessionUiRequested?.invoke()
    }

    fun onEnginePairingVerified() {
        val snap: ReceiverSnapshotParcel
        var requestUi = false
        var focusDenied = false
        synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_PAIRING || sessionId == null) {
                return
            }
            currentPin = null
            scheduler.cancel(TIMER_PAIRING)
            val granted = audioFocus.requestFocus { event -> onAudioFocusEvent(event) }
            if (!granted) {
                focusDenied = true
                clearSessionLocked(releaseDriver = true, stopServer = false)
                state = ReceiverSnapshotParcel.STATE_ERROR
                errorCode = ReceiverSnapshotParcel.ERROR_AUDIO_FOCUS_DENIED
                errorStage = "audio_focus"
                recordLocked("audio_focus", "denied")
                snap = bumpAndBuildLocked()
            } else {
                state = ReceiverSnapshotParcel.STATE_CONNECTING
                scheduler.schedule(TIMER_FIRST_FRAME, FIRST_FRAME_TIMEOUT_MS) { onFirstFrameTimeout() }
                recordLocked("pairing", "verified")
                snap = bumpAndBuildLocked()
                requestUi = true
            }
        }
        if (focusDenied) {
            driver.stopSessionAndRotatePin()
        }
        notifyListeners(snap)
        if (requestUi) onSessionUiRequested?.invoke()
    }

    fun onEngineVideoSize(width: Int, height: Int) {
        synchronized(lock) {
            if (state !in SESSION_STATES) return
            videoWidth = width
            videoHeight = height
            recordLocked("video_format", "${width}x${height}")
        }
    }

    fun onEngineVideoPlayStarted() {
        val snap = synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_CONNECTING) return
            mediaType = ReceiverSnapshotParcel.MEDIA_VIDEO
            recordLocked("video", "hls_prepare")
            bumpAndBuildLocked()
        }
        notifyListeners(snap)
    }

    /**
     * Format announcement alone MUST NOT transition CONNECTING -> STREAMING (M4.5 §4).
     * Playout is confirmed strictly by onEngineAudioSamplesRendered with renderedFrames > 0.
     */
    fun onEngineAudioFormat(sessionToken: Long, usingScreen: Boolean) {
        if (usingScreen) return
        synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_CONNECTING) return
            if (sessionToken != sessionCounter) return
            recordLocked("audio_format", "configured")
        }
    }

    fun onEngineAudioSamplesRendered(sessionToken: Long, renderedFrames: Long, usingScreen: Boolean) {
        if (usingScreen || renderedFrames <= 0L) return
        val snap = synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_CONNECTING) return
            if (sessionToken == 0L || sessionToken != sessionCounter) return
            scheduler.cancel(TIMER_FIRST_FRAME)
            mediaType = ReceiverSnapshotParcel.MEDIA_AUDIO
            state = ReceiverSnapshotParcel.STATE_STREAMING
            recordLocked("audio", "first_samples")
            bumpAndBuildLocked()
        }
        notifyListeners(snap)
    }

    fun onEngineAudioOutputError(sessionToken: Long, detail: String) {
        val snap = synchronized(lock) {
            if (state !in SESSION_STATES) return
            if (sessionToken != 0L && sessionToken != sessionCounter) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_DECODER_FAILED
            errorStage = "audio_output"
            recordLocked("audio_output", detail)
            bumpAndBuildLocked()
        }
        driver.stopSessionAndRotatePin()
        notifyListeners(snap)
    }

    fun onEngineFirstFrameRendered(isHlsVideo: Boolean, sessionToken: Long = currentSessionToken()) {
        val snap = synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_CONNECTING && state != ReceiverSnapshotParcel.STATE_STREAMING) {
                return
            }
            if (sessionToken == 0L || sessionToken != sessionCounter) return
            scheduler.cancel(TIMER_FIRST_FRAME)
            val nextMedia = if (isHlsVideo) ReceiverSnapshotParcel.MEDIA_VIDEO else ReceiverSnapshotParcel.MEDIA_MIRROR
            val changed = state != ReceiverSnapshotParcel.STATE_STREAMING || mediaType != nextMedia
            if (!changed) return
            mediaType = nextMedia
            state = ReceiverSnapshotParcel.STATE_STREAMING
            recordLocked("first_frame", if (isHlsVideo) "video" else "mirror")
            bumpAndBuildLocked()
        }
        notifyListeners(snap)
    }

    fun reject(targetSessionId: String?, @Suppress("UNUSED_PARAMETER") requestId: Long) {
        val snap: ReceiverSnapshotParcel
        synchronized(lock) {
            if (targetSessionId != null && targetSessionId != sessionId) return
            if (state != ReceiverSnapshotParcel.STATE_PAIRING) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = if (mode != ReceiverSnapshotParcel.MODE_OFF && registered && network.isNetworkAvailable()) {
                ReceiverSnapshotParcel.STATE_ADVERTISED
            } else {
                ReceiverSnapshotParcel.STATE_OFF
            }
            recordLocked("pairing", "rejected")
            snap = bumpAndBuildLocked()
        }
        driver.rejectAndRotatePin()
        notifyListeners(snap)
    }

    fun stop(targetSessionId: String?, @Suppress("UNUSED_PARAMETER") requestId: Long) {
        val snap: ReceiverSnapshotParcel
        synchronized(lock) {
            if (targetSessionId != null && targetSessionId != sessionId) return
            if (state !in SESSION_STATES) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = if (mode != ReceiverSnapshotParcel.MODE_OFF && registered && network.isNetworkAvailable()) {
                ReceiverSnapshotParcel.STATE_ADVERTISED
            } else if (mode == ReceiverSnapshotParcel.MODE_OFF) {
                ReceiverSnapshotParcel.STATE_OFF
            } else {
                errorCode = ReceiverSnapshotParcel.ERROR_OFFLINE
                errorStage = "network"
                ReceiverSnapshotParcel.STATE_ERROR
            }
            recordLocked("session", "stopped")
            snap = bumpAndBuildLocked()
        }
        driver.stopSessionAndRotatePin()
        notifyListeners(snap)
    }

    fun retryFromError() {
        val snap: ReceiverSnapshotParcel
        val shouldStart: Boolean
        val shouldRegisterNetwork: Boolean
        synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_ERROR || mode == ReceiverSnapshotParcel.MODE_OFF) return
            if (retryCount >= 1) return
            retryCount++
            shouldRegisterNetwork = !networkRegistered
            networkRegistered = true
            if (!network.isNetworkAvailable()) {
                errorCode = ReceiverSnapshotParcel.ERROR_OFFLINE
                errorStage = "network"
                recordLocked("retry", "offline")
                snap = bumpAndBuildLocked()
                shouldStart = false
            } else {
                registered = false
                errorCode = ReceiverSnapshotParcel.ERROR_NONE
                errorStage = null
                state = ReceiverSnapshotParcel.STATE_STARTING
                scheduler.schedule(TIMER_START, START_TIMEOUT_MS) { onStartTimeout() }
                recordLocked("retry", "attempt_$retryCount")
                snap = bumpAndBuildLocked()
                shouldStart = true
            }
        }
        if (shouldRegisterNetwork) network.registerCallback()
        if (shouldStart) driver.start()
        notifyListeners(snap)
    }

    fun onEngineConnectionDestroy() {
        val snap = synchronized(lock) {
            // macOS closes the PIN request socket while the password sheet is open.
            // Keep the existing challenge and deadline until verification or cancellation.
            if (state == ReceiverSnapshotParcel.STATE_PAIRING) return
            if (state !in SESSION_STATES) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = if (mode != ReceiverSnapshotParcel.MODE_OFF && registered && network.isNetworkAvailable()) {
                ReceiverSnapshotParcel.STATE_ADVERTISED
            } else if (mode == ReceiverSnapshotParcel.MODE_OFF) {
                ReceiverSnapshotParcel.STATE_OFF
            } else {
                errorCode = ReceiverSnapshotParcel.ERROR_OFFLINE
                errorStage = "network"
                ReceiverSnapshotParcel.STATE_ERROR
            }
            recordLocked("conn", "destroy")
            bumpAndBuildLocked()
        }
        driver.stopSessionAndRotatePin()
        notifyListeners(snap)
    }

    fun onEngineConnectionReset(reason: Int) {
        synchronized(lock) {
            recordLocked("conn", "reset_$reason")
        }
    }

    fun onEngineVideoStopped() {
        onEngineConnectionDestroy()
    }

    fun onEngineError(stage: String, detail: String, sessionToken: Long = 0L) {
        val snap = synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF) return
            if (sessionToken != 0L && sessionToken != sessionCounter) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = if (stage == "decoder" || stage == "audio_output") {
                ReceiverSnapshotParcel.ERROR_DECODER_FAILED
            } else {
                ReceiverSnapshotParcel.ERROR_VIDEO_UNAVAILABLE
            }
            errorStage = stage
            recordLocked(stage, detail)
            bumpAndBuildLocked()
        }
        driver.stopSessionAndRotatePin()
        notifyListeners(snap)
    }

    fun onNetworkLost() {
        val snap = synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF) return
            scheduler.cancelAll()
            clearSessionLocked(releaseDriver = true, stopServer = false)
            registered = false
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_OFFLINE
            errorStage = "network"
            recordLocked("network", "lost")
            bumpAndBuildLocked()
        }
        driver.stop()
        notifyListeners(snap)
    }

    fun onNetworkAvailable() {
        val snap: ReceiverSnapshotParcel
        synchronized(lock) {
            if (mode == ReceiverSnapshotParcel.MODE_OFF) return
            if (state != ReceiverSnapshotParcel.STATE_ERROR || errorCode != ReceiverSnapshotParcel.ERROR_OFFLINE) {
                return
            }
            registered = false
            errorCode = ReceiverSnapshotParcel.ERROR_NONE
            errorStage = null
            state = ReceiverSnapshotParcel.STATE_STARTING
            scheduler.schedule(TIMER_START, START_TIMEOUT_MS) { onStartTimeout() }
            recordLocked("network", "restored")
            snap = bumpAndBuildLocked()
        }
        driver.start()
        notifyListeners(snap)
    }

    private fun onAudioFocusEvent(event: FocusEvent) {
        when (event) {
            FocusEvent.GAIN -> {
                driver.setAudioMuted(false)
                driver.setAudioDucking(false)
            }
            FocusEvent.LOSS_TRANSIENT -> {
                driver.setAudioMuted(true)
            }
            FocusEvent.LOSS_TRANSIENT_CAN_DUCK -> {
                driver.setAudioDucking(true)
            }
            FocusEvent.LOSS -> {
                val snap = synchronized(lock) {
                    if (state !in SESSION_STATES) return
                    clearSessionLocked(releaseDriver = true, stopServer = false)
                    state = ReceiverSnapshotParcel.STATE_ERROR
                    errorCode = ReceiverSnapshotParcel.ERROR_AUDIO_FOCUS_DENIED
                    errorStage = "audio_focus"
                    recordLocked("audio_focus", "loss")
                    bumpAndBuildLocked()
                }
                driver.stopSessionAndRotatePin()
                notifyListeners(snap)
            }
        }
    }

    private fun onStartTimeout() {
        val snap = synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_STARTING) return
            registered = false
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_TIMEOUT
            errorStage = "register"
            recordLocked("register", "timeout")
            bumpAndBuildLocked()
        }
        driver.stop()
        notifyListeners(snap)
    }

    private fun onPairingTimeout() {
        val snap = synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_PAIRING) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = if (mode != ReceiverSnapshotParcel.MODE_OFF && registered && network.isNetworkAvailable()) {
                ReceiverSnapshotParcel.STATE_ADVERTISED
            } else {
                errorCode = ReceiverSnapshotParcel.ERROR_TIMEOUT
                errorStage = "pairing"
                ReceiverSnapshotParcel.STATE_ERROR
            }
            recordLocked("pairing", "timeout")
            bumpAndBuildLocked()
        }
        driver.rejectAndRotatePin()
        notifyListeners(snap)
    }

    private fun onFirstFrameTimeout() {
        val snap = synchronized(lock) {
            if (state != ReceiverSnapshotParcel.STATE_CONNECTING) return
            clearSessionLocked(releaseDriver = true, stopServer = false)
            state = ReceiverSnapshotParcel.STATE_ERROR
            errorCode = ReceiverSnapshotParcel.ERROR_TIMEOUT
            errorStage = "first_frame"
            recordLocked("first_frame", "timeout")
            bumpAndBuildLocked()
        }
        driver.stopSessionAndRotatePin()
        notifyListeners(snap)
    }

    private fun clearSessionLocked(releaseDriver: Boolean, stopServer: Boolean) {
        if (stopServer) {
            scheduler.cancelAll()
        } else {
            scheduler.cancel(TIMER_PAIRING)
            scheduler.cancel(TIMER_FIRST_FRAME)
        }
        currentPin = null
        sessionId = null
        mediaType = ReceiverSnapshotParcel.MEDIA_NONE
        videoWidth = 0
        videoHeight = 0
        if (releaseDriver) {
            if (wakeLockHeld) {
                wakeLockHeld = false
                driver.releaseSessionWakeLock()
            }
            driver.setAudioMuted(false)
            driver.setAudioDucking(false)
            audioFocus.abandonFocus()
        }
    }

    private fun recordLocked(stage: String, code: String) {
        if (diagnostics.size >= MAX_DIAGNOSTICS) {
            diagnostics.removeFirst()
        }
        diagnostics.addLast(DiagnosticEntry(clock.elapsedMs() - originMs, stage, code))
    }

    private fun bumpAndBuildLocked(): ReceiverSnapshotParcel {
        sequence++
        return buildSnapshotLocked()
    }

    private fun buildSnapshotLocked(): ReceiverSnapshotParcel = ReceiverSnapshotParcel(
        protocolVersion = ReceiverSnapshotParcel.PROTOCOL_VERSION_MAJOR,
        supportedModesMask = ReceiverSnapshotParcel.MODE_BIT_OFF or
            ReceiverSnapshotParcel.MODE_BIT_VISIBLE or
            ReceiverSnapshotParcel.MODE_BIT_ALWAYS,
        instanceId = instanceId,
        sequence = sequence,
        mode = mode,
        state = state,
        registered = registered,
        sessionId = sessionId,
        mediaType = mediaType,
        errorCode = errorCode,
        errorStage = errorStage,
        advertisedName = advertisedName,
        pinRequired = true,
        installed = true
    )

    private fun notifyListeners(snapshot: ReceiverSnapshotParcel) {
        val copy = synchronized(lock) { listeners.toList() }
        for (l in copy) {
            l(snapshot)
        }
    }

    companion object {
        const val START_TIMEOUT_MS = 10_000L
        const val STOP_TIMEOUT_MS = 10_000L
        const val PAIRING_TIMEOUT_MS = 60_000L
        const val FIRST_FRAME_TIMEOUT_MS = 10_000L
        const val ERROR_STAGE_USER_STOPPED = "user_stopped_notification"
        private const val MAX_DIAGNOSTICS = 32
        private const val TIMER_START = "start_timeout"
        private const val TIMER_STOP = "stop_timeout"
        private const val TIMER_PAIRING = "pairing_timeout"
        private const val TIMER_FIRST_FRAME = "first_frame_timeout"

        private val SESSION_STATES = setOf(
            ReceiverSnapshotParcel.STATE_PAIRING,
            ReceiverSnapshotParcel.STATE_CONNECTING,
            ReceiverSnapshotParcel.STATE_STREAMING
        )
        private val RUNNING_STATES = setOf(
            ReceiverSnapshotParcel.STATE_ADVERTISED,
            ReceiverSnapshotParcel.STATE_PAIRING,
            ReceiverSnapshotParcel.STATE_CONNECTING,
            ReceiverSnapshotParcel.STATE_STREAMING
        )
        private val ACTIVE_OR_STARTING_STATES = RUNNING_STATES + ReceiverSnapshotParcel.STATE_STARTING
    }
}
