package anystream.commands

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

/**
 * Identifier for a row in the SQLite-backed job queue.
 *
 * Wraps the underlying SQLite rowid as a `Long` so it round-trips cleanly
 * through JOOQ without an extra adapter.
 */
@JvmInline
@Serializable
value class JobId(val value: Long) {
    override fun toString(): String = value.toString()
}
