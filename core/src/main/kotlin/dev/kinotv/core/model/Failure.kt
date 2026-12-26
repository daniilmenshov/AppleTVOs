package dev.kinotv.core.model

/**
 * Typed domain failures matching SPEC §2. Never stores or exposes stack traces to UI.
 */
sealed interface Failure {
    val userMessageKey: String

    data class MissingApp(val packageName: String? = null) : Failure {
        override val userMessageKey: String = "error_missing_app"
    }

    data class NotExported(val packageName: String? = null) : Failure {
        override val userMessageKey: String = "error_not_exported"
    }

    data class Denied(val packageName: String? = null) : Failure {
        override val userMessageKey: String = "error_denied"
    }

    data class BadLayout(val reason: String, val isFutureSchema: Boolean = false) : Failure {
        override val userMessageKey: String = if (isFutureSchema) "error_future_schema" else "error_bad_layout"
    }

    data class OutOfSpace(val requiredBytes: Long = 0L) : Failure {
        override val userMessageKey: String = "error_out_of_space"
    }

    data class DecodeFailed(val key: String? = null) : Failure {
        override val userMessageKey: String = "error_decode_failed"
    }

    data class Offline(val context: String? = null) : Failure {
        override val userMessageKey: String = "error_offline"
    }

    data class ReceiverFailed(val code: ReceiverErrorCode = ReceiverErrorCode.NOT_FOUND) : Failure {
        override val userMessageKey: String = when (code) {
            ReceiverErrorCode.OFFLINE -> "receiver_err_offline"
            ReceiverErrorCode.NOT_FOUND -> "receiver_err_not_found"
            ReceiverErrorCode.REJECTED -> "receiver_err_rejected"
            ReceiverErrorCode.TIMEOUT -> "receiver_err_timeout"
            ReceiverErrorCode.CRASH -> "receiver_err_crash"
            ReceiverErrorCode.VIDEO_UNAVAILABLE -> "receiver_err_video_unavailable"
            ReceiverErrorCode.AUDIO_FOCUS_DENIED -> "receiver_err_audio_focus"
            ReceiverErrorCode.BUSY -> "receiver_err_busy"
            ReceiverErrorCode.INCOMPATIBLE_VERSION -> "receiver_err_version"
            ReceiverErrorCode.UNAUTHORIZED_SIGNATURE -> "receiver_err_signature"
            ReceiverErrorCode.REGISTER_FAILED -> "receiver_err_register"
            ReceiverErrorCode.DECODER_FAILED -> "receiver_err_decoder"
        }
    }
}
