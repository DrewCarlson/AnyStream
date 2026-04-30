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

import kotlinx.serialization.Serializable

/**
 * Wire form of a row from the V2 `setting` table. Mirrors every column so the
 * UI can render a generated form (title / description / type / constraints).
 */
@Serializable
data class SettingView(
    val key: String,
    val value: String,
    val type: String,
    val tier: String,
    val category: String,
    val title: String,
    val description: String,
    val defaultValue: String,
    val constraints: String?,
    val updatedAt: Long,
)

@Serializable
data class SettingUpdateRequest(
    val value: String,
)
