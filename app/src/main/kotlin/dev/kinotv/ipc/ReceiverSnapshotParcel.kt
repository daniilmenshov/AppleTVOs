package dev.kinotv.ipc

import android.os.Parcel
import android.os.Parcelable

/**
 * Non-secret IPC snapshot transferred over IReceiverV1 (M4.2).
 * Strictly excludes PIN codes, sender IP/MAC, media URIs, and decoded buffers.
 */
data class ReceiverSnapshotParcel(
    val protocolVersion: Int = PROTOCOL_VERSION_MAJOR,
    val supportedModesMask: Int = MODE_BIT_OFF,
    val instanceId: String = "",
    val sequence: Long = 0L,
    val mode: Int = MODE_OFF,
    val state: Int = STATE_UNKNOWN,
    val registered: Boolean = false,
    val sessionId: String? = null,
    val mediaType: Int = MEDIA_NONE,
    val errorCode: Int = ERROR_NONE,
    val errorStage: String? = null,
    val advertisedName: String? = null,
    val pinRequired: Boolean = true,
    val installed: Boolean = true
) : Parcelable {

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeInt(protocolVersion)
        parcel.writeInt(supportedModesMask)
        parcel.writeString(instanceId)
        parcel.writeLong(sequence)
        parcel.writeInt(mode)
        parcel.writeInt(state)
        parcel.writeInt(if (registered) 1 else 0)
        parcel.writeString(sessionId)
        parcel.writeInt(mediaType)
        parcel.writeInt(errorCode)
        parcel.writeString(errorStage)
        parcel.writeString(advertisedName)
        parcel.writeInt(if (pinRequired) 1 else 0)
        parcel.writeInt(if (installed) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object {
        const val PROTOCOL_VERSION_MAJOR = 1

        const val MODE_OFF = 0
        const val MODE_VISIBLE = 1
        const val MODE_ALWAYS = 2

        const val MODE_BIT_OFF = 1 shl 0
        const val MODE_BIT_VISIBLE = 1 shl 1
        const val MODE_BIT_ALWAYS = 1 shl 2

        const val STATE_OFF = 0
        const val STATE_MISSING = 1
        const val STATE_UNKNOWN = 2
        const val STATE_STARTING = 3
        const val STATE_ADVERTISED = 4
        const val STATE_PAIRING = 5
        const val STATE_CONNECTING = 6
        const val STATE_STREAMING = 7
        const val STATE_STOPPING = 8
        const val STATE_ERROR = 9

        const val MEDIA_NONE = 0
        const val MEDIA_MIRROR = 1
        const val MEDIA_VIDEO = 2
        const val MEDIA_AUDIO = 3
        const val MEDIA_PHOTO = 4

        const val ERROR_NONE = -1
        const val ERROR_OFFLINE = 0
        const val ERROR_NOT_FOUND = 1
        const val ERROR_REJECTED = 2
        const val ERROR_TIMEOUT = 3
        const val ERROR_CRASH = 4
        const val ERROR_VIDEO_UNAVAILABLE = 5
        const val ERROR_AUDIO_FOCUS_DENIED = 6
        const val ERROR_BUSY = 7
        const val ERROR_INCOMPATIBLE_VERSION = 8
        const val ERROR_UNAUTHORIZED_SIGNATURE = 9
        const val ERROR_REGISTER_FAILED = 10
        const val ERROR_DECODER_FAILED = 11

        @JvmField
        val CREATOR: Parcelable.Creator<ReceiverSnapshotParcel> = object : Parcelable.Creator<ReceiverSnapshotParcel> {
            override fun createFromParcel(parcel: Parcel): ReceiverSnapshotParcel = ReceiverSnapshotParcel(
                protocolVersion = parcel.readInt(),
                supportedModesMask = parcel.readInt(),
                instanceId = parcel.readString().orEmpty(),
                sequence = parcel.readLong(),
                mode = parcel.readInt(),
                state = parcel.readInt(),
                registered = parcel.readInt() != 0,
                sessionId = parcel.readString(),
                mediaType = parcel.readInt(),
                errorCode = parcel.readInt(),
                errorStage = parcel.readString(),
                advertisedName = parcel.readString(),
                pinRequired = parcel.readInt() != 0,
                installed = parcel.readInt() != 0
            )

            override fun newArray(size: Int): Array<ReceiverSnapshotParcel?> = arrayOfNulls(size)
        }
    }
}
