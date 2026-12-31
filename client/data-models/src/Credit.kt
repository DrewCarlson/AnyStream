/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Serializable
data class Person(
    val id: TagId,
    val name: String,
    val tmdbId: Int?,
    /** Whether there is a picture to load. Null when it isn't known, as from older servers. */
    val hasPicture: Boolean? = null,
)

@Poko
@Serializable
class CastCredit(
    val person: Person,
    val character: String,
    val order: Int,
    /** The ISO 639-1 code of what the person speaks in it. Null when it isn't known, as for most titles. */
    val language: String? = null,
    /** Those with a value in common play the same character, each in another language. */
    val characterIds: List<String> = emptyList(),
)

@Poko
@Serializable
class CrewCredit(
    val person: Person,
    val job: CreditJob,
)

enum class CreditType {
    CAST,
    CREW,
}

enum class CreditJob {
    DIRECTOR,
    PRODUCER,
    WRITER,
    STORY,
    SCREENPLAY,
    CHARACTERS,
    CREATOR,
}
