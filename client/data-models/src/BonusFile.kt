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
package anystream.models

import kotlinx.serialization.Serializable
import kotlin.time.Duration

/** What a file is that belongs to a movie or show without being the movie or an episode. */
enum class ExtraType(
    val label: String,
) {
    TRAILER("Trailer"),
    FEATURETTE("Featurette"),
    BEHIND_THE_SCENES("Behind the scenes"),
    DELETED_SCENE("Deleted scene"),
    INTERVIEW("Interview"),
    SCENE("Scene"),
    SHORT("Short"),
    SAMPLE("Sample"),
    OTHER("Extra"),
}

/** Playing one leaves no position and isn't part of the history. */
@Serializable
data class BonusFile(
    val mediaLinkId: MediaLinkId,
    val title: String,
    /** Null for a type that only other versions know. */
    @Serializable(with = ExtraTypeSerializer::class)
    val type: ExtraType? = null,
    /** Null until the file is analyzed. */
    val runtime: Duration? = null,
)

internal object ExtraTypeSerializer : TolerantEnumSerializer<ExtraType>(ExtraType.entries)
