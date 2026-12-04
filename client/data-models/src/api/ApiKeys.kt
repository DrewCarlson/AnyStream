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
package anystream.models.api

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Sends an API key, like `Authorization: Bearer`. */
const val API_KEY_HEADER = "as-api-key"
const val API_KEY_NAME_LENGTH_MAX = 64

/** What a program of the user signs in with. The key itself is only in [CreateApiKeyResponse]. */
@Poko
@Serializable
class ApiKeyInfo(
    val id: String,
    val name: String,
    val isReadOnly: Boolean = false,
    val createdAt: Instant,
    /** Null when it never expires. */
    val expiresAt: Instant? = null,
    /** Only stored every few minutes, null when it was never used. */
    val lastUsedAt: Instant? = null,
)

@Poko
@Serializable
class CreateApiKeyBody(
    val name: String,
    val isReadOnly: Boolean = false,
    val expiresAt: Instant? = null,
)

@Poko
@Serializable
class CreateApiKeyResponse(
    /** Can't be read again. */
    val key: String,
    val info: ApiKeyInfo,
)
