package anystream.commands

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * Typed result of a single worker invocation.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.3.
 *
 * Note on serialization: the [Failure.ProviderFailure], [Failure.IoFailure],
 * and [Failure.DatabaseFailure] variants carry a [Throwable] which is not
 * serializable by kotlinx.serialization. Those throwables are marked
 * `@Transient` and will round-trip as `null` if a value is serialized and
 * then deserialized; a redacted [Failure.SerializableFailure] DTO is
 * provided for emitting failure events over the wire.
 */
sealed interface WorkerOutcome<out T> {

    @Serializable
    data class Success<T>(val value: T) : WorkerOutcome<T>

    sealed interface Failure : WorkerOutcome<Nothing> {

        @Serializable
        data object NoLibraryForTarget : Failure

        @Serializable
        data object NoProcessorForMediaKind : Failure

        @Serializable
        data object UnsupportedMediaKind : Failure

        @Serializable
        data class ProviderFailure(
            val providerId: String,
            @Transient val cause: Throwable? = null,
        ) : Failure

        @Serializable
        data class ParserFailure(val reason: String) : Failure

        @Serializable
        data class IoFailure(
            @Transient val cause: Throwable? = null,
            val message: String? = cause?.message,
        ) : Failure

        @Serializable
        data class DatabaseFailure(
            @Transient val cause: Throwable? = null,
            val message: String? = cause?.message,
        ) : Failure

        @Serializable
        data class Cancelled(val byJobId: JobId? = null) : Failure
    }
}

/**
 * Inline branching helper. Mirrors `Result.fold`.
 */
inline fun <T, R> WorkerOutcome<T>.fold(
    onSuccess: (T) -> R,
    onFailure: (WorkerOutcome.Failure) -> R,
): R = when (this) {
    is WorkerOutcome.Success -> onSuccess(value)
    is WorkerOutcome.Failure -> onFailure(this)
}

/**
 * Map the success value, leaving failures untouched.
 */
inline fun <T, R> WorkerOutcome<T>.map(transform: (T) -> R): WorkerOutcome<R> = when (this) {
    is WorkerOutcome.Success -> WorkerOutcome.Success(transform(value))
    is WorkerOutcome.Failure -> this
}

/**
 * Chain a follow-up worker call. Failures short-circuit.
 */
inline fun <T, R> WorkerOutcome<T>.flatMap(transform: (T) -> WorkerOutcome<R>): WorkerOutcome<R> =
    when (this) {
        is WorkerOutcome.Success -> transform(value)
        is WorkerOutcome.Failure -> this
    }
