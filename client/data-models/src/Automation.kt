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

/** What the server does with releases of monitored titles. */
enum class AutomationMode {
    /** Only people download something. */
    OFF,

    /** Finds releases, a person decides. */
    SUGGEST,
    ON,
}

internal object AutomationModeSerializer : TolerantEnumSerializer<AutomationMode>(AutomationMode.entries)

/** Who picked a release. */
enum class ChosenBy {
    /** This very release. */
    PERSON,

    /** A person started the search, the server picked the release. */
    SEARCH_NOW,

    /** Nobody asked for it. */
    SERVER,
}

internal object ChosenBySerializer : TolerantEnumSerializer<ChosenBy>(ChosenBy.entries)

/** Why the server doesn't start anything for a title by itself. */
enum class StartObstacle {
    OFF,
    SUGGESTS_ONLY,
    PAUSED,

    /** Too many downloads have failed, a person has to continue. */
    STOPPED,
    CLOCK_WRONG,
    NOT_MONITORED,

    /** Another program still takes care of it. */
    MANAGED_ELSEWHERE,
}

internal object StartObstacleSerializer : TolerantEnumSerializer<StartObstacle>(StartObstacle.entries)

/** How the server knows since when a title can be found. */
enum class AvailabilityBasis {
    /** It can be bought, rented or streamed. */
    HOME_RELEASE,
    CINEMA,

    /** Calculated from another date. */
    ESTIMATED,

    /** Whoever added it doesn't want to wait for a date. */
    ANY_TIME,
    NO_DATE,

    /** The day that an episode airs. */
    AIR_DATE,
}

internal object AvailabilityBasisSerializer : TolerantEnumSerializer<AvailabilityBasis>(AvailabilityBasis.entries)

enum class ReleaseDateType {
    PREMIERE,
    CINEMA,
    DIGITAL,
    DISC,
    TV,
    OTHER,
}

internal object ReleaseDateTypeSerializer : TolerantEnumSerializer<ReleaseDateType>(ReleaseDateType.entries)

/** What the library has of a wanted version. */
enum class WantedFileState {
    /** There never was a file. */
    NONE,
    BELOW_TARGET,
    COMPLETE,

    /** Nobody knows how good the file is, so it isn't replaced. */
    UNKNOWN_SOURCE,

    /** There are several files, and a person has to choose the one of the version. */
    UNCLEAR,

    /** There was a file. It doesn't come back by itself. */
    GONE,
}

/** What people see of a wanted version. */
enum class WantedState {
    NOT_MONITORED,

    /** Another program still takes care of it. */
    MANAGED_ELSEWHERE,
    DOWNLOADING,
    NEEDS_ATTENTION,
    FILE_GONE,
    FILE_UNCLEAR,

    /** A release was found, a person decides. */
    SUGGESTED,

    /** A release was found that isn't downloaded yet, for example because a better one can still appear. */
    WAITING,
    COMPLETE,
    UPGRADE_POSSIBLE,
    NO_DATE,
    NOT_RELEASED,
    MISSING,
}

internal object WantedStateSerializer : TolerantEnumSerializer<WantedState>(WantedState.entries)

/** Why releases of a title are only suggested although automatic downloads are on. */
enum class SuggestReason {
    /** It was missing before automatic downloads were turned on. */
    EXISTING,

    /** A person has removed the download that the server started. */
    CANCELLED,
    TOO_MANY_ATTEMPTS,

    /** The metadata got an episode later that had aired long ago. */
    ADDED_LATER,

    /** The metadata has other numbers since, so the episode can be another one than before. */
    RENUMBERED,

    /** It was deleted, and came back for a request that has ended before its download was finished. */
    DELETED,
}

internal object SuggestReasonSerializer : TolerantEnumSerializer<SuggestReason>(SuggestReason.entries)

/** What the results of a search are kept for. */
enum class StoredSearchPurpose {
    /** One of them is downloaded, the others can take its place. */
    USED,
    WAITING,
    SUGGESTED,
}

/** Why a site is asked. */
enum class RequestPurpose {
    PERSON,

    /** For its newest releases. */
    FEED,
    PLANNED,
}

/** What the last search for a title has found. */
@Poko
@Serializable
class WantedSearchResult(
    val seenCount: Int = 0,
    /** The most common one against the releases. */
    @Serializable(RefusalReasonSerializer::class)
    val topReason: RefusalReason? = null,
    /** Whether no site has answered since. The others are of the search before. */
    val isUnanswered: Boolean = false,
    /** Whether a whole season was searched at once. */
    val isSeason: Boolean = false,
)

/** Another program that movies or sites are taken over from. */
enum class ImportProgram(
    val label: String,
) {
    RADARR("Radarr"),
    PROWLARR("Prowlarr"),
    SONARR("Sonarr"),
}

internal object ImportProgramSerializer : TolerantEnumSerializer<ImportProgram>(ImportProgram.entries)

enum class ImportRecordKind {
    MOVIE,
    FILE,
    PROFILE,
    SITE,
    BLOCKED_RELEASE,
    SHOW,
}

internal object ImportRecordKindSerializer : TolerantEnumSerializer<ImportRecordKind>(ImportRecordKind.entries)

/** A file that the library had when a download was started, exactly as it was. */
@Poko
@Serializable
class PresentFileVersion(
    val id: MediaLinkId,
    /** Null like the others for downloads of older servers, which only knew the id. */
    val path: String? = null,
    val sizeBytes: Long? = null,
    /** In milliseconds since 1970. */
    val modifiedAt: Long? = null,
    /** Whether the download may replace it. Never true when a person had to be asked and wasn't. */
    val isAgreed: Boolean = false,
    /** Whether a person had chosen to keep it before that. */
    val wasKept: Boolean = false,
)

/** Where a folder of another program is for the server. */
@Poko
@Serializable
class ImportFolder(
    /** As the other program calls it. */
    val path: String,
    /** Null when it isn't taken over. */
    val serverPath: String? = null,
)
