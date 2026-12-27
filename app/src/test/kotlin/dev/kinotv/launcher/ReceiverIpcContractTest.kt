package dev.kinotv.launcher

import android.content.ComponentName
import android.os.IBinder
import android.os.Parcel
import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverErrorCode
import dev.kinotv.core.model.ReceiverMediaType
import dev.kinotv.core.model.ReceiverMode
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.ipc.IReceiverCallbackV1
import dev.kinotv.ipc.IReceiverV1
import dev.kinotv.ipc.ReceiverSnapshotParcel
import dev.kinotv.launcher.integration.PartnerVerifier
import dev.kinotv.launcher.integration.ReceiverIpcClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies the real IReceiverV1 AIDL Stub/Parcel contract, signature & version checks,
 * callback lifecycle, and zero-PIN IPC boundary (V02, V03).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReceiverIpcContractTest {

    private class FakeBridgeStub(
        private val protocolVersion: Int = 1,
        private var current: ReceiverSnapshotParcel = ReceiverSnapshotParcel(
            protocolVersion = 1,
            supportedModesMask = ReceiverSnapshotParcel.MODE_BIT_OFF or ReceiverSnapshotParcel.MODE_BIT_VISIBLE or ReceiverSnapshotParcel.MODE_BIT_ALWAYS,
            instanceId = "epoch-1",
            sequence = 1L,
            mode = ReceiverSnapshotParcel.MODE_OFF,
            state = ReceiverSnapshotParcel.STATE_OFF,
            registered = false,
            advertisedName = "Kino TV",
            installed = true
        )
    ) : IReceiverV1.Stub() {
        var registeredCb: IReceiverCallbackV1? = null
        var unregisterCalled = false
        var lastSetMode: Int = -1
        var lastRejectedId: String? = null
        var lastStoppedId: String? = null
        var lastLocale: String? = null

        override fun getVersion(): Int = protocolVersion
        override fun getSnapshot(): ReceiverSnapshotParcel = current
        override fun setMode(mode: Int, requestId: Long) {
            lastSetMode = mode
            current = current.copy(
                sequence = current.sequence + 1L,
                mode = mode,
                state = if (mode == ReceiverSnapshotParcel.MODE_OFF) ReceiverSnapshotParcel.STATE_OFF else ReceiverSnapshotParcel.STATE_ADVERTISED,
                registered = mode != ReceiverSnapshotParcel.MODE_OFF
            )
            registeredCb?.onSnapshotChanged(current)
        }
        override fun reject(sessionId: String?, requestId: Long) {
            lastRejectedId = sessionId
        }
        override fun stop(sessionId: String?, requestId: Long) {
            lastStoppedId = sessionId
        }
        override fun registerCallback(callback: IReceiverCallbackV1?) {
            registeredCb = callback
        }
        override fun unregisterCallback(callback: IReceiverCallbackV1?) {
            unregisterCalled = true
            registeredCb = null
        }
        override fun setLocale(locale: String?) {
            lastLocale = locale
        }

        fun push(snapshot: ReceiverSnapshotParcel) {
            current = snapshot
            registeredCb?.onSnapshotChanged(snapshot)
        }
    }

    @Test
    fun parcelRoundTripCarriesNoPinOrPiiFields() {
        val src = ReceiverSnapshotParcel(
            protocolVersion = 1,
            supportedModesMask = ReceiverSnapshotParcel.MODE_BIT_OFF or ReceiverSnapshotParcel.MODE_BIT_VISIBLE,
            instanceId = "inst-42",
            sequence = 7L,
            mode = ReceiverSnapshotParcel.MODE_VISIBLE,
            state = ReceiverSnapshotParcel.STATE_PAIRING,
            registered = true,
            sessionId = "sess-a",
            mediaType = ReceiverSnapshotParcel.MEDIA_MIRROR,
            errorCode = ReceiverSnapshotParcel.ERROR_NONE,
            errorStage = null,
            advertisedName = "Kino TV",
            pinRequired = true,
            installed = true
        )
        val p = Parcel.obtain()
        try {
            src.writeToParcel(p, 0)
            p.setDataPosition(0)
            val copy = ReceiverSnapshotParcel.CREATOR.createFromParcel(p)
            assertEquals(src, copy)
            val mapped = ReceiverIpcClient.mapParcel(copy)
            assertEquals(ReceiverConnectionState.PAIRING, mapped.state)
            assertEquals("inst-42", mapped.instanceId)
            assertEquals(7L, mapped.sequence)
            assertNull("PIN must never traverse IPC", mapped.pinDisplay)
            assertNull("Sender name/IP must never traverse IPC", mapped.senderName)
        } finally {
            p.recycle()
        }
        val fields = ReceiverSnapshotParcel::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name.lowercase() }
        assertFalse("Parcel must not contain a PIN field", fields.any { it.contains("pin") && it != "pinrequired" })
        assertFalse("Parcel must not contain IP/MAC/URI/buffer fields", fields.any { it.contains("ip") || it.contains("mac") || it.contains("uri") || it.contains("buffer") })
    }

    @Test
    fun v02_signatureAndVersionVerificationRejectUnauthorizedOrIncompatiblePartner() {
        val ctx = RuntimeEnvironment.getApplication()
        val cn = ComponentName(ReceiverIpcClient.RECEIVER_LAB_PACKAGE, ReceiverIpcClient.BRIDGE_SERVICE_CLASS)

        // Wrong package name rejected
        val pkgRes = PartnerVerifier.verifyPartner(ctx, ReceiverIpcClient.RECEIVER_LAB_PACKAGE, "com.evil.fake")
        assertFalse(pkgRes.allowed)

        // Mismatched signing cert rejected -> UNAUTHORIZED_SIGNATURE
        val badSigSnapshots = mutableListOf<ReceiverSnapshot>()
        val badSigClient = ReceiverIpcClient(
            context = ctx,
            partnerCheckOverride = { PartnerVerifier.VerificationResult(false, "signature_mismatch") }
        )
        badSigClient.startObserving({ badSigSnapshots.add(it) }, {})
        badSigClient.connectBinderForTest(cn, FakeBridgeStub())
        assertTrue(badSigSnapshots.any { it.state == ReceiverConnectionState.ERROR && it.lastErrorCode == ReceiverErrorCode.UNAUTHORIZED_SIGNATURE })

        // Protocol major version mismatch (v2 != v1) -> INCOMPATIBLE_VERSION
        val badVerSnapshots = mutableListOf<ReceiverSnapshot>()
        val badVerClient = ReceiverIpcClient(
            context = ctx,
            partnerCheckOverride = { PartnerVerifier.VerificationResult(true) }
        )
        badVerClient.startObserving({ badVerSnapshots.add(it) }, {})
        badVerClient.connectBinderForTest(cn, FakeBridgeStub(protocolVersion = 2))
        assertTrue(badVerSnapshots.any { it.state == ReceiverConnectionState.ERROR && it.lastErrorCode == ReceiverErrorCode.INCOMPATIBLE_VERSION })
    }

    @Test
    fun v03_validBridgeDeliversCallbacksCommandsDisconnectAndCleanUnregister() {
        val ctx = RuntimeEnvironment.getApplication()
        val cn = ComponentName(ReceiverIpcClient.RECEIVER_LAB_PACKAGE, ReceiverIpcClient.BRIDGE_SERVICE_CLASS)
        val stub = FakeBridgeStub(protocolVersion = 1)
        val snapshots = mutableListOf<ReceiverSnapshot>()
        val disconnects = mutableListOf<String>()
        val client = ReceiverIpcClient(
            context = ctx,
            partnerCheckOverride = { PartnerVerifier.VerificationResult(true) }
        )
        client.startObserving({ snapshots.add(it) }, { disconnects.add(it) })
        client.connectBinderForTest(cn, stub)

        assertTrue("Expected initial snapshot delivery", snapshots.any { it.instanceId == "epoch-1" && it.state == ReceiverConnectionState.OFF })
        assertTrue(client.setMode(ReceiverMode.VISIBLE, 11L).isSuccess)
        assertEquals(ReceiverSnapshotParcel.MODE_VISIBLE, stub.lastSetMode)
        assertEquals(ReceiverConnectionState.ADVERTISED, snapshots.last().state)
        assertTrue(snapshots.last().registered)

        stub.push(
            ReceiverSnapshotParcel(
                protocolVersion = 1,
                supportedModesMask = ReceiverSnapshotParcel.MODE_BIT_OFF or ReceiverSnapshotParcel.MODE_BIT_VISIBLE or ReceiverSnapshotParcel.MODE_BIT_ALWAYS,
                instanceId = "epoch-1",
                sequence = 3L,
                mode = ReceiverSnapshotParcel.MODE_VISIBLE,
                state = ReceiverSnapshotParcel.STATE_STREAMING,
                registered = true,
                sessionId = "sess-stream",
                mediaType = ReceiverSnapshotParcel.MEDIA_AUDIO,
                installed = true
            )
        )
        assertEquals(ReceiverConnectionState.STREAMING, snapshots.last().state)
        assertEquals(ReceiverMediaType.AUDIO, snapshots.last().mediaType)

        assertTrue(client.reject("sess-stream", 12L).isSuccess)
        assertEquals("sess-stream", stub.lastRejectedId)
        assertTrue(client.stop("sess-stream", 13L).isSuccess)
        assertEquals("sess-stream", stub.lastStoppedId)

        // Simulate Binder disconnect
        client.disconnectForTest(cn)
        assertEquals(listOf("epoch-1"), disconnects)

        // Clean teardown unregisters callback so service retains no leaked listener
        client.connectBinderForTest(cn, stub)
        client.stopObserving()
        assertTrue("stopObserving must call unregisterCallback", stub.unregisterCalled)
        assertNull(stub.registeredCb)
    }
}
