package dev.kinotv.launcher.integration

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.ports.ReceiverPort
import dev.kinotv.ipc.IReceiverCallbackV1
import dev.kinotv.ipc.IReceiverV1
import dev.kinotv.ipc.ReceiverSnapshotParcel
import dev.kinotv.launcher.system.PrivacyLog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Callback-driven async client for the isolated IReceiverV1 Binder bridge (M4.2 / M4.5 / M4.6).
 * - Verifies exact partner package + signing certificate SHA-256 before trusting the Binder.
 * - Verifies protocol major version == 1 before registering callbacks.
 * - Separates monotonic intentVersion from remote snapshot sequence.
 * - Uses per-bind BindingConnection with bindToken + per-connect cbToken so cancelled binds,
 *   stale callbacks, and stale DeathRecipients are dropped before mutating state.
 * - Never holds local locks across remote Binder calls, bindService/unbindService, or listeners.
 * - Supports passive probeLocalStatus() via PackageManager without bindService in cold OFF.
 * - Never receives or persists PINs, sender IP/MAC, media URIs, or frame buffers.
 */
class ReceiverIpcClient(
    private val context: Context,
    private val partnerPackage: String = RECEIVER_LAB_PACKAGE,
    private val bridgeClassName: String = BRIDGE_SERVICE_CLASS,
    private val sessionActivityClassName: String = SESSION_ACTIVITY_CLASS,
    private val partnerCheckOverride: ((String) -> PartnerVerifier.VerificationResult)? = null
) : ReceiverPort {

    private val appContext = context.applicationContext ?: context
    private val lock = Any()
    private val tokenSeq = AtomicLong(0L)

    private inner class BindingConnection(val bindToken: Long) : ServiceConnection {
        val unbound = AtomicBoolean(false)

        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            handleServiceConnected(this, name, binder)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            handleServiceDisconnected(this)
        }
    }

    @Volatile private var service: IReceiverV1? = null
    @Volatile private var binderRef: IBinder? = null
    @Volatile private var bound = false
    private var activeConnection: BindingConnection? = null
    @Volatile private var activeBindToken = 0L
    @Volatile private var activeCallbackToken = 0L
    private var initialConnectToken = 0L
    private var activeCallback: IReceiverCallbackV1? = null
    private var activeDeathRecipient: IBinder.DeathRecipient? = null
    private var confirmedEpoch: String = ""
    private var confirmedSequence: Long = -1L
    private val retiredEpochs = LinkedHashSet<String>()
    @Volatile private var preferredLocale: String = "ru"

    // Intent versioning (separate from remote snapshot sequence) & async command dispatch state (M4.6 §2)
    private var intentVersion: Long = 0L
    private var desiredMode: ReceiverMode = ReceiverMode.OFF
    private var desiredRequestId: Long = 0L
    private var pendingDelivery: Boolean = false
    private var dispatchingCommands: Boolean = false
    private var remoteMayBeActive: Boolean = false
    private var awaitingRemoteStopConfirm: Boolean = false
    private var stopBaselineEpoch: String = ""
    private var stopBaselineSequence: Long = -1L

    @Volatile private var lastSnapshot: ReceiverSnapshot = ReceiverSnapshot(
        state = ReceiverConnectionState.UNKNOWN,
        installed = false
    )
    @Volatile private var snapshotListener: ((ReceiverSnapshot) -> Unit)? = null
    @Volatile private var disconnectListener: ((String) -> Unit)? = null

    /** Test-only hook invoked outside lock immediately after extracting a command and before remote.setMode. */
    @Volatile internal var beforeRemoteSetModeForTest: ((ReceiverMode, Long) -> Unit)? = null

    private fun createDeathRecipient(cbToken: Long): IBinder.DeathRecipient = IBinder.DeathRecipient {
        val lostEpoch: String
        val listener: ((String) -> Unit)?
        val installed = isPartnerInstalled()
        synchronized(lock) {
            if (cbToken != activeCallbackToken) return@DeathRecipient
            lostEpoch = confirmedEpoch
            retireEpochLocked(lostEpoch)
            activeCallbackToken = tokenSeq.incrementAndGet()
            initialConnectToken = 0L
            service = null
            binderRef = null
            activeCallback = null
            activeDeathRecipient = null
            confirmedEpoch = ""
            confirmedSequence = -1L
            remoteMayBeActive = false
            awaitingRemoteStopConfirm = false
            lastSnapshot = ReceiverSnapshot(
                state = ReceiverConnectionState.UNKNOWN,
                installed = installed,
                instanceId = lostEpoch
            )
            listener = disconnectListener
        }
        PrivacyLog.w(TAG, "Receiver bridge binder died")
        listener?.invoke(lostEpoch)
    }

    private fun createCallback(cbToken: Long): IReceiverCallbackV1.Stub = object : IReceiverCallbackV1.Stub() {
        override fun onSnapshotChanged(snapshot: ReceiverSnapshotParcel?) {
            if (snapshot == null) return
            val mapped = mapParcel(snapshot)
            val accepted: ReceiverSnapshot?
            val listener: ((ReceiverSnapshot) -> Unit)?
            synchronized(lock) {
                accepted = acceptRemoteSnapshotLocked(cbToken, mapped)
                listener = if (accepted != null) snapshotListener else null
            }
            if (accepted != null) {
                listener?.invoke(accepted)
            }
        }
    }

    private fun acceptRemoteSnapshotLocked(cbToken: Long, mapped: ReceiverSnapshot): ReceiverSnapshot? {
        if (cbToken != activeCallbackToken) return null
        if (mapped.instanceId.isEmpty()) return null
        if (mapped.instanceId in retiredEpochs) return null
        val tagged = if (initialConnectToken == cbToken) mapped.copy(isInitialSnapshot = true) else mapped
        if (confirmedEpoch.isEmpty()) {
            // New confirmed binding allows initial sequence >= 0 (including 0)
            if (tagged.sequence < 0L) return null
            confirmedEpoch = tagged.instanceId
            confirmedSequence = tagged.sequence
            lastSnapshot = tagged
            if (tagged.state in NON_IDLE_STATES) {
                remoteMayBeActive = true
            } else if (tagged.state == ReceiverConnectionState.OFF && !tagged.isInitialSnapshot) {
                remoteMayBeActive = false
                awaitingRemoteStopConfirm = false
            }
            return tagged
        }
        // Never treat a silent instanceId string flip on the same binding as a new binding
        if (tagged.instanceId != confirmedEpoch) return null
        // Strictly increasing sequence within the same confirmed binding/epoch
        if (tagged.sequence <= confirmedSequence) return null
        confirmedSequence = tagged.sequence
        lastSnapshot = tagged
        if (tagged.state in NON_IDLE_STATES) {
            remoteMayBeActive = true
        } else if (tagged.state == ReceiverConnectionState.OFF && !tagged.isInitialSnapshot) {
            remoteMayBeActive = false
            awaitingRemoteStopConfirm = false
        }
        return tagged
    }

    private fun retireEpochLocked(epoch: String) {
        if (epoch.isEmpty()) return
        retiredEpochs.remove(epoch)
        retiredEpochs.add(epoch)
        while (retiredEpochs.size > MAX_RETIRED_EPOCHS) {
            val it = retiredEpochs.iterator()
            if (it.hasNext()) { it.next(); it.remove() }
        }
    }

    private fun handleServiceConnected(conn: BindingConnection, name: ComponentName?, binder: IBinder?) {
        val cancelledBeforeVerify = synchronized(lock) { conn.bindToken != activeBindToken }
        if (cancelledBeforeVerify) {
            safeUnbindConnection(conn)
            return
        }
        if (binder == null) {
            synchronized(lock) {
                if (conn.bindToken != activeBindToken) return
            }
            emitError(ReceiverErrorCode.CRASH, "ipc_binder")
            unbindIfCurrent(conn)
            return
        }
        val partnerPkg = name?.packageName
        val check = PartnerVerifier.verifyPartner(
            context = appContext,
            expectedPackage = partnerPackage,
            callingPackage = partnerPkg,
            overrideCheck = partnerCheckOverride
        )
        if (!check.allowed) {
            val isCurrent = synchronized(lock) { conn.bindToken == activeBindToken }
            if (isCurrent) {
                PrivacyLog.w(TAG, "Rejected receiver partner: ${check.reason}")
                emitError(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, "ipc_signature")
                unbindIfCurrent(conn)
            } else {
                safeUnbindConnection(conn)
            }
            return
        }

        val remote = IReceiverV1.Stub.asInterface(binder)
        val version = try {
            remote.version
        } catch (_: RemoteException) {
            val isCurrent = synchronized(lock) { conn.bindToken == activeBindToken }
            if (isCurrent) {
                emitError(ReceiverErrorCode.CRASH, "ipc_binder")
                unbindIfCurrent(conn)
            } else {
                safeUnbindConnection(conn)
            }
            return
        } catch (_: SecurityException) {
            val isCurrent = synchronized(lock) { conn.bindToken == activeBindToken }
            if (isCurrent) {
                emitError(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, "ipc_signature")
                unbindIfCurrent(conn)
            } else {
                safeUnbindConnection(conn)
            }
            return
        }
        if (version != ReceiverSnapshotParcel.PROTOCOL_VERSION_MAJOR) {
            val isCurrent = synchronized(lock) { conn.bindToken == activeBindToken }
            if (isCurrent) {
                PrivacyLog.w(TAG, "Incompatible receiver protocol version: $version")
                emitError(ReceiverErrorCode.INCOMPATIBLE_VERSION, "ipc_version")
                unbindIfCurrent(conn)
            } else {
                safeUnbindConnection(conn)
            }
            return
        }

        val cbToken = tokenSeq.incrementAndGet()
        val dr = createDeathRecipient(cbToken)
        val cb = createCallback(cbToken)

        try {
            binder.linkToDeath(dr, 0)
        } catch (_: RemoteException) {
            val isCurrent = synchronized(lock) { conn.bindToken == activeBindToken }
            if (isCurrent) {
                emitError(ReceiverErrorCode.CRASH, "ipc_binder")
                unbindIfCurrent(conn)
            } else {
                safeUnbindConnection(conn)
            }
            return
        }

        val oldBinder: IBinder?
        val oldDr: IBinder.DeathRecipient?
        val localeSnapshot: String
        val cancelledBeforeActivate: Boolean
        synchronized(lock) {
            if (conn.bindToken != activeBindToken) {
                cancelledBeforeActivate = true
                oldBinder = null
                oldDr = null
                localeSnapshot = preferredLocale
            } else {
                cancelledBeforeActivate = false
                if (confirmedEpoch.isNotEmpty()) {
                    retireEpochLocked(confirmedEpoch)
                }
                oldBinder = binderRef
                oldDr = activeDeathRecipient
                activeCallbackToken = cbToken
                initialConnectToken = cbToken
                service = remote
                binderRef = binder
                activeCallback = cb
                activeDeathRecipient = dr
                confirmedEpoch = ""
                confirmedSequence = -1L
                localeSnapshot = preferredLocale
            }
        }
        if (cancelledBeforeActivate) {
            safeUnlink(binder, dr)
            safeUnbindConnection(conn)
            return
        }
        safeUnlink(oldBinder, oldDr)

        // All remote Binder calls execute WITHOUT holding lock
        var regError: Pair<ReceiverErrorCode, String>? = null
        val rawInitial: ReceiverSnapshot? = try {
            try {
                remote.setLocale(localeSnapshot)
            } catch (_: RemoteException) {
                // Locale sync is best-effort
            }
            remote.registerCallback(cb)
            remote.snapshot?.let(::mapParcel)
        } catch (_: SecurityException) {
            regError = ReceiverErrorCode.UNAUTHORIZED_SIGNATURE to "ipc_signature"
            null
        } catch (_: RemoteException) {
            regError = ReceiverErrorCode.CRASH to "ipc_binder"
            null
        }

        if (regError != null) {
            val stillCurrent = synchronized(lock) {
                if (conn.bindToken == activeBindToken && activeCallbackToken == cbToken) {
                    initialConnectToken = 0L
                    true
                } else false
            }
            if (stillCurrent) {
                emitError(regError.first, regError.second)
            }
            return
        }

        val cancelledAfterReg: Boolean
        val initialAccepted: ReceiverSnapshot?
        val listener: ((ReceiverSnapshot) -> Unit)?
        synchronized(lock) {
            if (conn.bindToken != activeBindToken || activeCallbackToken != cbToken) {
                cancelledAfterReg = true
                initialAccepted = null
                listener = null
            } else {
                cancelledAfterReg = false
                initialAccepted = rawInitial?.let { acceptRemoteSnapshotLocked(cbToken, it) }
                initialConnectToken = 0L
                if (initialAccepted != null && initialAccepted.state in NON_IDLE_STATES) {
                    remoteMayBeActive = true
                }
                listener = snapshotListener
            }
        }
        if (cancelledAfterReg) {
            try {
                remote.unregisterCallback(cb)
            } catch (_: Exception) {
                // Service may already be gone
            }
            safeUnlink(binder, dr)
            safeUnbindConnection(conn)
            return
        }

        if (initialAccepted != null) {
            listener?.invoke(initialAccepted)
        }
        drainPendingCommands()
    }

    private fun handleServiceDisconnected(conn: BindingConnection) {
        val lostEpoch: String
        val oldBinder: IBinder?
        val oldDr: IBinder.DeathRecipient?
        val listener: ((String) -> Unit)?
        val installed = isPartnerInstalled()
        synchronized(lock) {
            if (conn !== activeConnection && conn.bindToken != activeBindToken) return
            if (service == null && !bound) return
            lostEpoch = confirmedEpoch
            retireEpochLocked(lostEpoch)
            activeCallbackToken = tokenSeq.incrementAndGet()
            initialConnectToken = 0L
            oldBinder = binderRef
            oldDr = activeDeathRecipient
            service = null
            binderRef = null
            activeCallback = null
            activeDeathRecipient = null
            confirmedEpoch = ""
            confirmedSequence = -1L
            remoteMayBeActive = false
            awaitingRemoteStopConfirm = false
            lastSnapshot = ReceiverSnapshot(
                state = ReceiverConnectionState.UNKNOWN,
                installed = installed,
                instanceId = lostEpoch
            )
            listener = disconnectListener
        }
        safeUnlink(oldBinder, oldDr)
        listener?.invoke(lostEpoch)
    }

    private fun drainPendingCommands(): Result<Unit> {
        var lastResult: Result<Unit> = Result.success(Unit)
        while (true) {
            val cmdMode: ReceiverMode
            val cmdReqId: Long
            val cmdVersion: Long
            val cmdBindToken: Long
            val cmdCbToken: Long
            val remote: IReceiverV1
            var unsupportedSkipped = false

            synchronized(lock) {
                if (dispatchingCommands || !pendingDelivery) return lastResult
                val curService = service ?: return lastResult
                if (confirmedEpoch.isNotEmpty() && desiredMode != ReceiverMode.OFF && desiredMode !in lastSnapshot.supportedModes) {
                    pendingDelivery = false
                    unsupportedSkipped = true
                    cmdMode = desiredMode
                    cmdReqId = desiredRequestId
                    cmdVersion = intentVersion
                    cmdBindToken = activeBindToken
                    cmdCbToken = activeCallbackToken
                    remote = curService
                } else {
                    cmdMode = desiredMode
                    cmdReqId = desiredRequestId
                    cmdVersion = intentVersion
                    cmdBindToken = activeBindToken
                    cmdCbToken = activeCallbackToken
                    remote = curService
                    pendingDelivery = false
                    dispatchingCommands = true
                    if (cmdMode != ReceiverMode.OFF) {
                        remoteMayBeActive = true
                    } else {
                        awaitingRemoteStopConfirm = true
                        stopBaselineEpoch = confirmedEpoch
                        stopBaselineSequence = confirmedSequence
                    }
                }
            }
            if (unsupportedSkipped) {
                PrivacyLog.w(TAG, "Skipped unsupported mode on connect")
                continue
            }

            // Test synchronization hook executed outside lock between extraction and remote.setMode
            beforeRemoteSetModeForTest?.invoke(cmdMode, cmdReqId)

            val abortedBeforeSend = synchronized(lock) {
                if (cmdVersion != intentVersion || cmdBindToken != activeBindToken || service !== remote) {
                    dispatchingCommands = false
                    true
                } else {
                    false
                }
            }
            if (abortedBeforeSend) {
                continue
            }

            var callError: Exception? = null
            try {
                remote.setMode(toParcelMode(cmdMode), cmdReqId)
            } catch (e: SecurityException) {
                callError = e
            } catch (e: RemoteException) {
                callError = e
            }

            var compensatingStopReqId: Long? = null
            synchronized(lock) {
                dispatchingCommands = false
                if (callError == null && cmdMode == ReceiverMode.OFF) {
                    remoteMayBeActive = false
                } else if (callError == null && cmdMode != ReceiverMode.OFF &&
                    intentVersion != cmdVersion && desiredMode == ReceiverMode.OFF
                ) {
                    if (service === remote && activeBindToken == cmdBindToken && activeCallbackToken == cmdCbToken) {
                        pendingDelivery = true
                        awaitingRemoteStopConfirm = true
                    } else {
                        compensatingStopReqId = desiredRequestId
                    }
                }
            }

            if (callError is SecurityException) {
                emitError(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, "ipc_signature")
                return Result.failure(callError)
            }
            if (callError is RemoteException) {
                handleRemoteFailure("ipc_binder")
                return Result.failure(callError)
            }

            val compReq = compensatingStopReqId
            if (compReq != null) {
                try {
                    remote.setMode(ReceiverSnapshotParcel.MODE_OFF, compReq)
                } catch (_: Exception) {
                    // Best-effort compensating stop when binding was invalidated mid-call
                }
            }
            lastResult = Result.success(Unit)
        }
    }

    override fun updateIntent(mode: ReceiverMode, requestId: Long) {
        synchronized(lock) {
            intentVersion++
            desiredMode = mode
            desiredRequestId = requestId
            if (mode == ReceiverMode.OFF && service == null && !remoteMayBeActive && !dispatchingCommands) {
                pendingDelivery = false
                awaitingRemoteStopConfirm = false
                // Immediately invalidate any pending ServiceConnection before it connects
                activeBindToken = tokenSeq.incrementAndGet()
            } else {
                pendingDelivery = true
                if (mode == ReceiverMode.OFF) {
                    awaitingRemoteStopConfirm = true
                    stopBaselineEpoch = confirmedEpoch
                    stopBaselineSequence = confirmedSequence
                } else {
                    awaitingRemoteStopConfirm = false
                }
            }
        }
    }

    override fun probeLocalStatus(): ReceiverSnapshot {
        if (!isPartnerInstalled()) {
            val missing = ReceiverSnapshot(
                state = ReceiverConnectionState.MISSING,
                installed = false,
                supportedModes = setOf(ReceiverMode.OFF)
            )
            synchronized(lock) {
                if (service == null) lastSnapshot = missing
            }
            return missing
        }
        val check = PartnerVerifier.verifyPartner(
            context = appContext,
            expectedPackage = partnerPackage,
            callingPackage = partnerPackage,
            overrideCheck = partnerCheckOverride
        )
        if (!check.allowed) {
            val err = ReceiverSnapshot(
                state = ReceiverConnectionState.ERROR,
                lastErrorCode = ReceiverErrorCode.UNAUTHORIZED_SIGNATURE,
                errorStage = "ipc_signature",
                installed = true,
                supportedModes = setOf(ReceiverMode.OFF)
            )
            synchronized(lock) {
                if (service == null) lastSnapshot = err
            }
            return err
        }
        val passive = ReceiverSnapshot(
            state = ReceiverConnectionState.OFF,
            installed = true,
            supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS)
        )
        synchronized(lock) {
            if (service != null) return lastSnapshot
            if (lastSnapshot.state in setOf(
                    ReceiverConnectionState.UNKNOWN,
                    ReceiverConnectionState.MISSING,
                    ReceiverConnectionState.ERROR
                )
            ) {
                lastSnapshot = passive
            }
        }
        // Passive pre-bind snapshot: allows first ALWAYS selection without bindService in cold OFF
        return passive
    }

    override fun setLocale(locale: String) {
        val normalized = if (locale == "de") "de" else "ru"
        preferredLocale = normalized
        val remote = service ?: return
        try {
            remote.setLocale(normalized)
        } catch (_: RemoteException) {
            // Best-effort while bound
        } catch (_: SecurityException) {
            // Ignored
        }
    }

    override fun snapshot(): ReceiverSnapshot {
        val remote: IReceiverV1?
        val cbToken: Long
        synchronized(lock) {
            remote = service
            cbToken = activeCallbackToken
        }
        if (remote != null) {
            try {
                val parcel = remote.snapshot
                if (parcel != null) {
                    val mapped = mapParcel(parcel)
                    synchronized(lock) {
                        val accepted = acceptRemoteSnapshotLocked(cbToken, mapped)
                        return accepted ?: lastSnapshot
                    }
                }
            } catch (_: RemoteException) {
                handleRemoteFailure("ipc_binder")
            } catch (_: SecurityException) {
                emitError(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, "ipc_signature")
            }
        }
        val installed = isPartnerInstalled()
        if (!installed) {
            return ReceiverSnapshot(
                state = ReceiverConnectionState.MISSING,
                installed = false,
                supportedModes = setOf(ReceiverMode.OFF)
            )
        }
        ensureBound()
        return lastSnapshot.copy(installed = true)
    }

    override fun setMode(mode: ReceiverMode, requestId: Long): Result<Unit> {
        val installed = isPartnerInstalled()
        val connToUnbind: BindingConnection?
        val localOffSnapshot: ReceiverSnapshot?
        val listener: ((ReceiverSnapshot) -> Unit)?
        val shouldEnsureBound: Boolean
        val shouldDrain: Boolean

        synchronized(lock) {
            val isNewIntent = (desiredMode != mode || desiredRequestId != requestId)
            if (isNewIntent) {
                intentVersion++
                desiredMode = mode
                desiredRequestId = requestId
            }
            if (mode == ReceiverMode.OFF) {
                if (service == null && !remoteMayBeActive && !dispatchingCommands) {
                    connToUnbind = activeConnection
                    activeConnection = null
                    bound = false
                    activeBindToken = tokenSeq.incrementAndGet()
                    activeCallbackToken = tokenSeq.incrementAndGet()
                    initialConnectToken = 0L
                    pendingDelivery = false
                    awaitingRemoteStopConfirm = false
                    confirmedEpoch = ""
                    confirmedSequence = -1L
                    localOffSnapshot = ReceiverSnapshot(
                        state = ReceiverConnectionState.OFF,
                        mode = ReceiverMode.OFF,
                        installed = installed,
                        supportedModes = setOf(ReceiverMode.OFF, ReceiverMode.VISIBLE, ReceiverMode.ALWAYS),
                        localStopConfirmed = true
                    )
                    lastSnapshot = localOffSnapshot
                    listener = snapshotListener
                    shouldEnsureBound = false
                    shouldDrain = false
                } else {
                    connToUnbind = null
                    localOffSnapshot = null
                    listener = null
                    if (isNewIntent) {
                        pendingDelivery = true
                        awaitingRemoteStopConfirm = true
                        stopBaselineEpoch = confirmedEpoch
                        stopBaselineSequence = confirmedSequence
                    }
                    shouldEnsureBound = (service == null)
                    shouldDrain = (service != null && pendingDelivery)
                }
            } else {
                if (!installed && service == null) {
                    pendingDelivery = false
                    return Result.failure(IllegalStateException("receiver_missing"))
                }
                connToUnbind = null
                localOffSnapshot = null
                listener = null
                if (isNewIntent) {
                    pendingDelivery = true
                    awaitingRemoteStopConfirm = false
                }
                shouldEnsureBound = (service == null)
                shouldDrain = (service != null && pendingDelivery)
            }
        }

        if (connToUnbind != null) {
            safeUnbindConnection(connToUnbind)
        }
        if (localOffSnapshot != null) {
            listener?.invoke(localOffSnapshot)
            return Result.success(Unit)
        }
        if (shouldEnsureBound) {
            ensureBound()
            return Result.success(Unit)
        }
        if (shouldDrain) {
            return drainPendingCommands()
        }
        return Result.success(Unit)
    }

    override fun reject(sessionId: String, requestId: Long, reason: String): Result<Unit> {
        val remote = service ?: return Result.success(Unit)
        return try {
            remote.reject(sessionId, requestId)
            Result.success(Unit)
        } catch (e: RemoteException) {
            handleRemoteFailure("ipc_binder")
            Result.failure(e)
        }
    }

    override fun stop(sessionId: String, requestId: Long): Result<Unit> {
        val remote = service ?: return Result.success(Unit)
        return try {
            remote.stop(sessionId, requestId)
            Result.success(Unit)
        } catch (e: RemoteException) {
            handleRemoteFailure("ipc_binder")
            Result.failure(e)
        }
    }

    override fun startObserving(
        onSnapshot: (ReceiverSnapshot) -> Unit,
        onDisconnected: (String) -> Unit
    ) {
        snapshotListener = onSnapshot
        disconnectListener = onDisconnected
        if (isPartnerInstalled()) {
            ensureBound()
        } else {
            val missing = ReceiverSnapshot(
                state = ReceiverConnectionState.MISSING,
                installed = false,
                supportedModes = setOf(ReceiverMode.OFF)
            )
            synchronized(lock) {
                lastSnapshot = missing
            }
            onSnapshot(missing)
        }
    }

    override fun stopObserving() {
        val cbToUnregister: IReceiverCallbackV1?
        val serviceToUnregister: IReceiverV1?
        val connToUnbind: BindingConnection?
        val oldBinder: IBinder?
        val oldDr: IBinder.DeathRecipient?
        synchronized(lock) {
            snapshotListener = null
            disconnectListener = null
            pendingDelivery = false
            awaitingRemoteStopConfirm = false
            remoteMayBeActive = false
            // Clean intentional unbind must NOT retire the epoch, because Android may keep the
            // receiver process cached with the same instanceId until the next enable cycle.
            // Callbacks/deaths and delayed binds are still blocked by the bumped tokens.
            activeBindToken = tokenSeq.incrementAndGet()
            activeCallbackToken = tokenSeq.incrementAndGet()
            initialConnectToken = 0L
            connToUnbind = activeConnection
            activeConnection = null
            bound = false
            cbToUnregister = activeCallback
            serviceToUnregister = service
            oldBinder = binderRef
            oldDr = activeDeathRecipient
            service = null
            binderRef = null
            activeCallback = null
            activeDeathRecipient = null
            confirmedEpoch = ""
            confirmedSequence = -1L
        }
        safeUnlink(oldBinder, oldDr)
        if (serviceToUnregister != null && cbToUnregister != null) {
            try {
                serviceToUnregister.unregisterCallback(cbToUnregister)
            } catch (_: Exception) {
                // Service may already be gone
            }
        }
        safeUnbindConnection(connToUnbind)
    }

    override fun openSettings(): Result<Unit> = openSessionUi()

    override fun openSessionUi(): Result<Unit> {
        val check = PartnerVerifier.verifyPartner(
            context = appContext,
            expectedPackage = partnerPackage,
            callingPackage = partnerPackage,
            overrideCheck = partnerCheckOverride
        )
        if (!check.allowed) {
            return Result.failure(SecurityException(check.reason ?: "unauthorized"))
        }
        return try {
            val intent = Intent().apply {
                component = ComponentName(partnerPackage, sessionActivityClassName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_LOCALE, preferredLocale)
            }
            appContext.startActivity(intent)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun isPartnerInstalled(): Boolean = try {
        val info = appContext.packageManager.getApplicationInfo(partnerPackage, 0)
        info.enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        false
    }

    /**
     * Test-only hooks for exercising real Binder/Stub, stale binding callbacks, and DeathRecipient under Robolectric.
     */
    internal fun connectBinderForTest(name: ComponentName, binder: IBinder) {
        val conn = synchronized(lock) {
            activeConnection ?: run {
                val t = tokenSeq.incrementAndGet()
                activeBindToken = t
                BindingConnection(t).also { activeConnection = it }
            }
        }
        conn.onServiceConnected(name, binder)
    }

    internal fun disconnectForTest(name: ComponentName) {
        val conn = synchronized(lock) { activeConnection }
        conn?.onServiceDisconnected(name)
    }

    internal fun lastCallbackForTest(): IReceiverCallbackV1? = synchronized(lock) { activeCallback }

    internal fun lastDeathRecipientForTest(): IBinder.DeathRecipient? = synchronized(lock) { activeDeathRecipient }

    internal fun lastSnapshotForTest(): ReceiverSnapshot = lastSnapshot

    private fun ensureBound() {
        val staleConn: BindingConnection?
        val newConn: BindingConnection
        val newToken: Long
        synchronized(lock) {
            val existing = activeConnection
            if (bound && existing != null && existing.bindToken == activeBindToken) return
            staleConn = existing
            newToken = tokenSeq.incrementAndGet()
            activeBindToken = newToken
            newConn = BindingConnection(newToken)
            activeConnection = newConn
            bound = true
        }
        if (staleConn != null) {
            safeUnbindConnection(staleConn)
        }

        val check = PartnerVerifier.verifyPartner(
            context = appContext,
            expectedPackage = partnerPackage,
            callingPackage = partnerPackage,
            overrideCheck = partnerCheckOverride
        )
        if (!check.allowed) {
            val shouldEmit = synchronized(lock) {
                if (activeBindToken == newToken) {
                    activeConnection = null
                    bound = false
                    true
                } else false
            }
            if (shouldEmit) {
                emitError(ReceiverErrorCode.UNAUTHORIZED_SIGNATURE, "ipc_signature")
            }
            return
        }

        val intent = Intent().apply {
            component = ComponentName(partnerPackage, bridgeClassName)
            action = ACTION_BIND_RECEIVER_V1
        }
        val ok = try {
            appContext.bindService(intent, newConn, Context.BIND_AUTO_CREATE)
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            val shouldEmit = synchronized(lock) {
                if (activeBindToken == newToken) {
                    activeConnection = null
                    bound = false
                    true
                } else false
            }
            if (shouldEmit) {
                emitError(ReceiverErrorCode.NOT_FOUND, "ipc_binder")
            }
            return
        }
        // If cancelled while bindService() was in flight outside lock, unbind immediately
        val cancelledDuringBind = synchronized(lock) { activeBindToken != newToken }
        if (cancelledDuringBind) {
            safeUnbindConnection(newConn)
        }
    }

    private fun unbindIfCurrent(conn: BindingConnection) {
        synchronized(lock) {
            if (activeConnection === conn) {
                activeConnection = null
                bound = false
            }
        }
        safeUnbindConnection(conn)
    }

    private fun safeUnbindConnection(conn: BindingConnection?) {
        if (conn == null) return
        if (!conn.unbound.compareAndSet(false, true)) return
        try {
            appContext.unbindService(conn)
        } catch (_: Exception) {
            // Already unbound
        }
    }

    private fun safeUnlink(binder: IBinder?, dr: IBinder.DeathRecipient?) {
        if (binder != null && dr != null) {
            try {
                binder.unlinkToDeath(dr, 0)
            } catch (_: Exception) {
                // Ignore if already dead
            }
        }
    }

    private fun handleRemoteFailure(stage: String) {
        val lostEpoch: String
        val oldBinder: IBinder?
        val oldDr: IBinder.DeathRecipient?
        val listener: ((String) -> Unit)?
        synchronized(lock) {
            lostEpoch = confirmedEpoch
            retireEpochLocked(lostEpoch)
            activeCallbackToken = tokenSeq.incrementAndGet()
            initialConnectToken = 0L
            oldBinder = binderRef
            oldDr = activeDeathRecipient
            service = null
            binderRef = null
            activeCallback = null
            activeDeathRecipient = null
            confirmedEpoch = ""
            confirmedSequence = -1L
            remoteMayBeActive = false
            awaitingRemoteStopConfirm = false
            listener = disconnectListener
        }
        safeUnlink(oldBinder, oldDr)
        emitError(ReceiverErrorCode.CRASH, stage)
        listener?.invoke(lostEpoch)
    }

    private fun emitError(code: ReceiverErrorCode, stage: String) {
        val installed = isPartnerInstalled()
        val err: ReceiverSnapshot
        val listener: ((ReceiverSnapshot) -> Unit)?
        synchronized(lock) {
            val nextSeq = lastSnapshot.sequence + 1L
            err = lastSnapshot.copy(
                sequence = nextSeq,
                state = ReceiverConnectionState.ERROR,
                lastErrorCode = code,
                errorStage = stage,
                registered = false,
                sessionId = null,
                pinDisplay = null,
                senderName = null,
                mediaType = ReceiverMediaType.NONE,
                installed = installed
            )
            lastSnapshot = err
            listener = snapshotListener
        }
        listener?.invoke(err)
    }

    companion object {
        private const val TAG = "ReceiverIpcClient"
        private const val MAX_RETIRED_EPOCHS = 16
        private val NON_IDLE_STATES = setOf(
            ReceiverConnectionState.STARTING,
            ReceiverConnectionState.ADVERTISED,
            ReceiverConnectionState.PAIRING,
            ReceiverConnectionState.CONNECTING,
            ReceiverConnectionState.STREAMING,
            ReceiverConnectionState.STOPPING
        )
        const val RECEIVER_LAB_PACKAGE = "dev.kinotv.receiver.lab"
        const val BRIDGE_SERVICE_CLASS = "dev.kinotv.receiver.lab.ipc.ReceiverBridgeService"
        const val SESSION_ACTIVITY_CLASS = "dev.kinotv.receiver.lab.ui.ReceiverSessionActivity"
        const val ACTION_BIND_RECEIVER_V1 = "dev.kinotv.ipc.BIND_RECEIVER_V1"
        const val EXTRA_LOCALE = "dev.kinotv.ipc.EXTRA_LOCALE"

        fun toParcelMode(mode: ReceiverMode): Int = when (mode) {
            ReceiverMode.OFF -> ReceiverSnapshotParcel.MODE_OFF
            ReceiverMode.VISIBLE -> ReceiverSnapshotParcel.MODE_VISIBLE
            ReceiverMode.ALWAYS -> ReceiverSnapshotParcel.MODE_ALWAYS
        }

        fun mapParcel(p: ReceiverSnapshotParcel): ReceiverSnapshot {
            val supported = buildSet {
                if ((p.supportedModesMask and ReceiverSnapshotParcel.MODE_BIT_OFF) != 0) add(ReceiverMode.OFF)
                if ((p.supportedModesMask and ReceiverSnapshotParcel.MODE_BIT_VISIBLE) != 0) add(ReceiverMode.VISIBLE)
                if ((p.supportedModesMask and ReceiverSnapshotParcel.MODE_BIT_ALWAYS) != 0) add(ReceiverMode.ALWAYS)
                if (isEmpty()) add(ReceiverMode.OFF)
            }
            val mode = when (p.mode) {
                ReceiverSnapshotParcel.MODE_VISIBLE -> ReceiverMode.VISIBLE
                ReceiverSnapshotParcel.MODE_ALWAYS -> ReceiverMode.ALWAYS
                else -> ReceiverMode.OFF
            }
            val state = when (p.state) {
                ReceiverSnapshotParcel.STATE_OFF -> ReceiverConnectionState.OFF
                ReceiverSnapshotParcel.STATE_MISSING -> ReceiverConnectionState.MISSING
                ReceiverSnapshotParcel.STATE_STARTING -> ReceiverConnectionState.STARTING
                ReceiverSnapshotParcel.STATE_ADVERTISED -> ReceiverConnectionState.ADVERTISED
                ReceiverSnapshotParcel.STATE_PAIRING -> ReceiverConnectionState.PAIRING
                ReceiverSnapshotParcel.STATE_CONNECTING -> ReceiverConnectionState.CONNECTING
                ReceiverSnapshotParcel.STATE_STREAMING -> ReceiverConnectionState.STREAMING
                ReceiverSnapshotParcel.STATE_STOPPING -> ReceiverConnectionState.STOPPING
                ReceiverSnapshotParcel.STATE_ERROR -> ReceiverConnectionState.ERROR
                else -> ReceiverConnectionState.UNKNOWN
            }
            val media = when (p.mediaType) {
                ReceiverSnapshotParcel.MEDIA_MIRROR -> ReceiverMediaType.MIRROR
                ReceiverSnapshotParcel.MEDIA_VIDEO -> ReceiverMediaType.VIDEO
                ReceiverSnapshotParcel.MEDIA_AUDIO -> ReceiverMediaType.AUDIO
                ReceiverSnapshotParcel.MEDIA_PHOTO -> ReceiverMediaType.PHOTO
                else -> ReceiverMediaType.NONE
            }
            val errCode = when (p.errorCode) {
                ReceiverSnapshotParcel.ERROR_OFFLINE -> ReceiverErrorCode.OFFLINE
                ReceiverSnapshotParcel.ERROR_NOT_FOUND -> ReceiverErrorCode.NOT_FOUND
                ReceiverSnapshotParcel.ERROR_REJECTED -> ReceiverErrorCode.REJECTED
                ReceiverSnapshotParcel.ERROR_TIMEOUT -> ReceiverErrorCode.TIMEOUT
                ReceiverSnapshotParcel.ERROR_CRASH -> ReceiverErrorCode.CRASH
                ReceiverSnapshotParcel.ERROR_VIDEO_UNAVAILABLE -> ReceiverErrorCode.VIDEO_UNAVAILABLE
                ReceiverSnapshotParcel.ERROR_AUDIO_FOCUS_DENIED -> ReceiverErrorCode.AUDIO_FOCUS_DENIED
                ReceiverSnapshotParcel.ERROR_BUSY -> ReceiverErrorCode.BUSY
                ReceiverSnapshotParcel.ERROR_INCOMPATIBLE_VERSION -> ReceiverErrorCode.INCOMPATIBLE_VERSION
                ReceiverSnapshotParcel.ERROR_UNAUTHORIZED_SIGNATURE -> ReceiverErrorCode.UNAUTHORIZED_SIGNATURE
                ReceiverSnapshotParcel.ERROR_REGISTER_FAILED -> ReceiverErrorCode.REGISTER_FAILED
                ReceiverSnapshotParcel.ERROR_DECODER_FAILED -> ReceiverErrorCode.DECODER_FAILED
                else -> null
            }
            return ReceiverSnapshot(
                version = p.protocolVersion,
                sequence = p.sequence,
                state = state,
                sessionId = p.sessionId,
                lastErrorCode = errCode,
                advertisedName = p.advertisedName,
                pinRequired = p.pinRequired,
                pinDisplay = null, // Never transported over IPC
                senderName = null, // Never transported over IPC
                installed = p.installed,
                instanceId = p.instanceId,
                mode = mode,
                supportedModes = supported,
                registered = p.registered,
                mediaType = media,
                errorStage = p.errorStage
            )
        }
    }
}
