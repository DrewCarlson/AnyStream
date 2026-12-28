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
package anystream.acquisition.migration

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseSource
import anystream.models.ReleaseOrigin
import kotlinx.serialization.Serializable

private const val ANY = -1
private const val ORIGINAL = -2

@Serializable
class ArrLanguage(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String = "",
)

/** What the numbers of a program mean. Another program has other qualities and languages for the same ones. */
class ArrValues internal constructor(
    val origin: ReleaseOrigin,
    /** What releases of each quality can state. It doesn't have "Unknown", and those that only a newer version has. */
    internal val qualities: Map<Int, Set<Quality>>,
    private val languages: Map<Int, String>,
    /** The sources that the program can have guessed. Without a name that states them, they aren't known. */
    internal val guessedSources: Set<ReleaseSource>,
    /** Whether names that the program has written itself are told apart from others. */
    internal val checksOwnNames: Boolean,
) {
    /** The code of a language, null for one that isn't known or isn't a single one. */
    fun findLanguage(id: Int): String? = languages[id]

    /** Null when the language isn't known. */
    internal fun findAudioLanguage(id: Int): AudioLanguage? =
        when (id) {
            ANY -> AudioLanguage.Any
            ORIGINAL -> AudioLanguage.Original
            else -> findLanguage(id)?.let(AudioLanguage::Chosen)
        }

    /** The quality of a file. */
    internal fun findQuality(id: Int): Quality? = qualities[id]?.first()

    companion object {
        private val anySource = ReleaseSource.entries.toSet()

        val RADARR = ArrValues(ReleaseOrigin.RADARR, radarrQualities, radarrLanguages, anySource, checksOwnNames = false)

        /** It seems to guess only TV and DVD, and Bluray for some files. Until that is confirmed, nothing is trusted. */
        val SONARR = ArrValues(ReleaseOrigin.SONARR, sonarrQualities, sonarrLanguages, anySource, checksOwnNames = true)
    }
}
