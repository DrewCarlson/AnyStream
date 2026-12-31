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

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** Why the server doesn't download a release by itself. Clients have the texts. */
enum class RefusalReason(
    /** Whether a person can download it anyway. */
    val canBeIgnored: Boolean = true,
    /**
     * Whether it only keeps the server from doing something by itself, mostly from replacing a file. It says nothing against
     * a release that a person picks.
     */
    val isNotice: Boolean = false,
) {
    // What it is
    NAME_NOT_UNDERSTOOD,
    OTHER_TITLE,
    OTHER_YEAR,
    UNCERTAIN_TITLE,
    OTHER_EPISODE,
    UNCERTAIN_EPISODE,

    /** Has more episodes than searched, and too few of them are wanted. */
    TOO_MANY_EPISODES,
    PARTIAL_SEASON,
    SEVERAL_SEASONS,

    /** One movie in several files, like CD1 and CD2. */
    MOVIE_IN_PARTS,

    /** Only trailers, interviews and the like. */
    BONUS_MATERIAL,

    // When
    NOT_AVAILABLE_YET,
    SEASON_NOT_OVER,
    PUBLISHED_TOO_EARLY,

    // Quality
    QUALITY_UNKNOWN,
    QUALITY_NOT_WANTED,
    REQUIRED_PREFERENCE_MISSING,
    UNWANTED_PREFERENCE,

    /** The policy refuses what it has, which is the actual value. The expected one is the name of the item, like "Video codec". */
    REFUSED_BY_POLICY,

    /** The same item could speak against it, but its name doesn't say. A person has to decide. */
    UNKNOWN_FOR_POLICY(isNotice = true),
    TOO_FEW_POINTS,
    OTHER_LANGUAGE,
    BURNED_IN_SUBTITLES,
    TOO_SMALL,
    TOO_LARGE,

    /** Without a size, only one with enough seeders is safe. */
    SIZE_UNKNOWN,

    // The file that is there
    FILE_AS_GOOD(isNotice = true),
    TARGET_REACHED(isNotice = true),
    UPGRADES_OFF(isNotice = true),
    FILE_SOURCE_UNKNOWN(isNotice = true),
    FILE_NOT_BOUND(isNotice = true),
    FILE_HAS_OTHER_EDITION(isNotice = true),

    /** The present file has episodes that would be lost. Keeping both files is possible. */
    FILE_HAS_MORE_EPISODES(canBeIgnored = false),

    /** The file was deleted, so it doesn't come back by itself. */
    FILE_GONE,

    /** There is a file in the folder of the movie that the library doesn't know, like after a backup was restored. */
    UNKNOWN_FILE,

    /** A person restored or chose the present file. */
    FILE_KEPT(isNotice = true),

    /** An earlier version of the title is there for this resolution, and this one waits for a better one. */
    FOR_OTHER_VERSION(isNotice = true),

    // Other downloads
    ALREADY_DOWNLOADING,
    CORRECTION_OF_OTHER_GROUP(isNotice = true),
    ALREADY_IMPORTED,

    /** This very release was downloaded before. */
    ALREADY_DOWNLOADED,

    /** Several others were bad shortly before. */
    TOO_MANY_ATTEMPTS,

    /** The metadata counts the episodes differently since, so the present file can be another one than its number says. */
    EPISODE_RENUMBERED,

    // Whether it can work
    BLOCKED,
    TOO_FEW_SEEDERS,
    PROVIDER_PAUSED,

    /** The site only gives its files to those who post thanks, which nobody has allowed. A person has to decide. */
    THANKS_NEEDED(isNotice = true),

    /** No client is set up for torrents or Usenet. */
    NO_CLIENT(canBeIgnored = false),
    NOT_ENOUGH_SPACE,
    SPACE_UNKNOWN,
    LIBRARY_DISCONNECTED,

    /** Nobody has set how files of the library are named. */
    LIBRARY_NOT_SET_UP,

    /** Known to have a program or script. */
    DANGEROUS_FILE(canBeIgnored = false),

    // What users have set
    NOT_MONITORED,

    /** Another program still takes care of the title. */
    MANAGED_ELSEWHERE(isNotice = true),
    AUTOMATIC_DOWNLOADS_OFF,
    WAITING_FOR_BETTER,
    WAITING_FOR_PROTOCOL,
}

internal object RefusalReasonSerializer : TolerantEnumSerializer<RefusalReason>(RefusalReason.entries)

@Poko
@Serializable
class Refusal(
    /** Null for reasons that only newer servers know. */
    @Serializable(RefusalReasonSerializer::class)
    val reason: RefusalReason?,
    /** What the release has, in a form that needs no translation, like `720p`, `1979` or a number of bytes. */
    val actual: String? = null,
    /** What it should have. */
    val expected: String? = null,
) {
    val isNotice: Boolean get() = reason?.isNotice == true
}
