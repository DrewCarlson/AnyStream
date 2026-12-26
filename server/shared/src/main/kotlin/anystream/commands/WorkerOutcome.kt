/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.commands

import anystream.models.ProblemCode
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
    data class Success<T>(
        val value: T,
    ) : WorkerOutcome<T>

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

        /**
         * Nothing is wrong with the title: the provider is still loading it, or can't be reached for a while.
         *
         * @property retryAt when to ask again, in milliseconds since the epoch. Earlier requests aren't sent.
         */
        @Serializable
        data class NotReady(
            val providerId: String,
            val retryAt: Long,
            val message: String,
        ) : Failure

        @Serializable
        data class ParserFailure(
            val reason: String,
        ) : Failure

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

        /** A failure the user can act on, reported with its problem code. */
        @Serializable
        data class Problem(
            val code: ProblemCode,
            val message: String? = null,
        ) : Failure

        @Serializable
        data class Cancelled(
            val byJobId: JobId? = null,
        ) : Failure
    }
}

/**
 * Whether the failure is worth retrying. Deterministic failures (parse
 * mismatches, unsupported media kinds, missing targets) produce the same
 * outcome on every attempt and should be marked FAILED immediately;
 * transient failures (network / IO / DB / provider) keep retrying.
 */
val WorkerOutcome.Failure.isRetriable: Boolean
    get() =
        when (this) {
            WorkerOutcome.Failure.NoLibraryForTarget,
            WorkerOutcome.Failure.NoProcessorForMediaKind,
            WorkerOutcome.Failure.UnsupportedMediaKind,
            is WorkerOutcome.Failure.ParserFailure,
            -> false

            is WorkerOutcome.Failure.Cancelled,
            is WorkerOutcome.Failure.ProviderFailure,
            is WorkerOutcome.Failure.NotReady,
            is WorkerOutcome.Failure.IoFailure,
            is WorkerOutcome.Failure.DatabaseFailure,
            -> true

            is WorkerOutcome.Failure.Problem -> code.retriable
        }

/**
 * Inline branching helper. Mirrors `Result.fold`.
 */
inline fun <T, R> WorkerOutcome<T>.fold(
    onSuccess: (T) -> R,
    onFailure: (WorkerOutcome.Failure) -> R,
): R =
    when (this) {
        is WorkerOutcome.Success -> onSuccess(value)
        is WorkerOutcome.Failure -> onFailure(this)
    }

/**
 * Map the success value, leaving failures untouched.
 */
inline fun <T, R> WorkerOutcome<T>.map(transform: (T) -> R): WorkerOutcome<R> =
    when (this) {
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
