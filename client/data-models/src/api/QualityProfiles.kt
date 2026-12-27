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

import anystream.models.QualityProfileId
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** A quality that a version of a title can have. */
@Poko
@Serializable
class QualityProfileInfo(
    val id: QualityProfileId,
    val name: String,
    /** Whether new versions get it. */
    val isDefault: Boolean = false,
    /** What is accepted, the best first. Those in one list are equally good. Like `1080p WEB-DL`, empty for older servers. */
    val qualities: List<List<String>> = emptyList(),
)

@Poko
@Serializable
class QualityProfilesResponse(
    val profiles: List<QualityProfileInfo> = emptyList(),
)
