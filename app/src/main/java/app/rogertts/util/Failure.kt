package app.rogertts.util

/** What went wrong, as the reader will be told it: the user only ever sees a sentence built from [ErrorCode]. */
enum class ErrorCode {
    /** The model files are not on the phone yet. */
    MODEL_MISSING,
    /** The CPU lacks the instructions the native libraries are built for. */
    ENGINE_UNSUPPORTED,
    TTS_FAILED,
}

/** Carries [detail] for the log and nothing else for the screen. */
class AppException(
    val code: ErrorCode,
    val detail: String? = null,
    cause: Throwable? = null,
) : Exception(if (detail == null) code.name else "${code.name}: $detail", cause)
