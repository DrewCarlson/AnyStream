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
package anystream.db

import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import kotlin.time.Duration

/** Reads the values that administrators can change, the default is used for missing and invalid ones. */
@SingleIn(ServerScope::class)
@Inject
class SettingsDao(
    private val db: DSLContext,
) {
    suspend fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean = find(key) ?: default

    suspend fun getInt(
        key: String,
        default: Int,
    ): Int = find(key) ?: default

    suspend fun getString(
        key: String,
        default: String,
    ): String = find(key) ?: default

    /** For text that administrators write without quotes. */
    suspend fun getPlainText(
        key: String,
        default: String,
    ): String = read(key)?.trim()?.trim('"') ?: default

    /** Reads values like `24h`, and `0`. */
    suspend fun getDuration(
        key: String,
        default: Duration,
    ): Duration {
        val value = read(key)?.trim()?.trim('"') ?: return default
        return if (value == "0") Duration.ZERO else Duration.parseOrNull(value) ?: default
    }

    private suspend inline fun <reified T> find(key: String): T? =
        read(key)?.let { runCatching { Json.decodeFromString<T>(it) }.getOrNull() }

    private suspend fun read(key: String): String? =
        db
            .select(SETTING.VALUE)
            .from(SETTING)
            .where(SETTING.KEY.eq(key))
            .awaitFirstOrNull()
            ?.value1()
}
