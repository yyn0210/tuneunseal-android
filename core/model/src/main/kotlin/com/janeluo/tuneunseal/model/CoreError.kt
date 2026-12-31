package com.janeluo.tuneunseal.model

/**
 * Domain errors shared by the pure logic and the persistence layer.
 *
 * Messages mirror the desktop v0.6.1 core (`CoreError::InvalidInput`,
 * `CoreError::NotFound`) so UI code can present identical Chinese text.
 */
sealed class CoreError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Caller supplied invalid input (empty or too long name, duplicate name, ...). */
    class InvalidInput(message: String) : CoreError(message)

    /** A referenced entity (playlist, track, ...) does not exist. */
    class NotFound(message: String) : CoreError(message)

    /** Filesystem / serialization failure; [cause] keeps the underlying error. */
    class Io(cause: Throwable) : CoreError(cause.message ?: "I/O 错误", cause)

    /** Convenience factory for I/O errors. */
    companion object {
        fun io(cause: Throwable): CoreError = Io(cause)
    }
}
