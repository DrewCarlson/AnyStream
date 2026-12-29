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
package anystream.acquisition.decision

import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseName
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import kotlin.time.Duration
import kotlin.time.Instant

/** One result of a provider, as the rules see it. */
data class ReleaseCandidate(
    val providerId: String,
    /** Known to the provider only. */
    val releaseId: String,
    val protocol: DownloadProtocol,
    /** Null when the name wasn't understood. */
    val name: ReleaseName?,
    val identity: ReleaseIdentity?,
    val sizeBytes: Long? = null,
    val publishedAt: Instant? = null,
    val grabs: Int? = null,
    /** Null for Usenet, like the two below. */
    val seeders: Int? = null,
    val infoHash: String? = null,
    /** 0.0 for freeleech. */
    val downloadFactor: Double? = null,
    val provider: ProviderRules = ProviderRules(),
    val isBlocked: Boolean = false,
    /** The same release was imported before, and its file still exists. */
    val isImported: Boolean = false,
    /** This very release was downloaded for the version before, and nothing says that it should come again. */
    val wasDownloaded: Boolean = false,
    /** The episodes whose present files are from this release, instead of [isImported] for shows. */
    val importedItems: Set<MetadataId> = emptySet(),
    /** The episodes that this release was used for before, instead of [wasDownloaded] for shows. */
    val downloadedItems: Set<MetadataId> = emptySet(),
    /** Known to contain a program or script, from its list of files. */
    val hasDangerousFile: Boolean = false,
)

/** What is set for the provider of a release. */
data class ProviderRules(
    /** The lowest is asked for first. */
    val priority: Int = 25,
    val minimumSeeders: Int = 1,
    /** What a release that only says MULTI has there, as ISO 639-2/T codes. */
    val multiLanguages: Set<String> = emptySet(),
    /** Doesn't get requests at the moment, after errors or because its limit is reached. */
    val isPaused: Boolean = false,
)

/** What is searched: a movie, or episodes of one show, for one version of it. */
data class WantedRelease(
    /** The movie, or every known episode of the seasons that the release or the search is about. */
    val items: List<WantedItemState>,
    /** Those that were searched. The others only count for packs. */
    val searchedItems: Set<MetadataId>,
    val isShow: Boolean,
    /** An ISO 639-2/T code, null when unknown. */
    val originalLanguage: String?,
    /** Whether another program still takes care of the version. */
    val isManagedElsewhere: Boolean = false,
    /** Those that the server isn't allowed to download now. Nothing may bring them. */
    val excludedItems: Set<MetadataId> = emptySet(),
)

/** A movie or an episode. */
data class WantedItemState(
    val id: MetadataId,
    /** Null for movies. */
    val seasonId: MetadataId? = null,
    /** In its season. Null for movies. */
    val number: Int? = null,
    val isMonitored: Boolean,
    /** Whether the movie is published, or the episode has aired. */
    val isAvailable: Boolean,
    val availableAt: Instant? = null,
    val runtime: Duration? = null,
    /** The file of this version. */
    val file: PresentFile? = null,
    /** Whether the library has another one next to it that belongs to no version. */
    val hasUnboundFile: Boolean = false,
    val downloads: List<ActiveDownload> = emptyList(),
    /** Whether there was a file that is gone. Only a person gets it back. */
    val isFileGone: Boolean = false,
    /** Whether there is one that the library doesn't know yet. */
    val hasUnknownFile: Boolean = false,
    /** Whether a person has restored or chosen the present file. */
    val keepsFile: Boolean = false,
    /** Whether so many releases were bad lately that the next one most likely is as well. */
    val hasTooManyAttempts: Boolean = false,
    /** Whether there are several files, and nobody has said which one belongs to the version. */
    val isFileUnclear: Boolean = false,
    /** Whether the server only suggests releases for it, although it may start others. */
    val isOnlySuggested: Boolean = false,
    /** Whether the metadata has got or lost an episode before it, so that its file can be another one than its number says. */
    val isRenumbered: Boolean = false,
)

data class PresentFile(
    val id: MediaLinkId,
    /** Everything that it has. It may only be replaced when all of them get another file. */
    val items: Set<MetadataId>,
    /** Whether the server has put it there for the version. Others are never replaced without a person. */
    val isBound: Boolean,
    /** What was stored at the import, never what its present name says. */
    val release: ReleaseName?,
    /** Those of the present profile, null when the source of the file isn't known. */
    val tier: Int?,
    /** Null when too little is known about the file, then only the tiers are compared. */
    val points: Int?,
    val importedAt: Instant? = null,
    /** Of the file itself, for people. */
    val name: String = "",
    val path: String? = null,
    val sizeBytes: Long? = null,
    /** In milliseconds since 1970. */
    val modifiedAt: Long? = null,
)

data class ActiveDownload(
    val tier: Int?,
    val points: Int,
    val release: ReleaseName?,
    /** Has no sources anymore, so another release may be downloaded. */
    val isStalled: Boolean = false,
)

/** Whether files can be imported into a library. */
enum class LibraryState { READY, DISCONNECTED, NOT_SET_UP }

/** Everything else that decides about a release. */
data class DecisionState(
    val now: Instant,
    /** Rules about time and monitoring only apply to the server. Whoever picks a release decides about most of the others. */
    val chosenBy: ChosenBy = ChosenBy.SERVER,
    /** Those with a client. */
    val protocols: Set<DownloadProtocol>,
    val library: LibraryState = LibraryState.READY,
    /**
     * On the disk of the download folder and that of the library, without what others still need of it. Null when unknown, then
     * only a person can download something.
     */
    val freeDownloadBytes: Long? = null,
    val freeLibraryBytes: Long? = null,
    /** What has to stay free. */
    val reservedBytes: Long = 0,
    /** When the first acceptable release was found, for waiting times. */
    val firstFoundAt: Instant? = null,
    /** The files that a person wants to have replaced by the release, whatever the server would do. */
    val agreedFiles: Set<MediaLinkId> = emptySet(),
)

/** The result for one release. It's accepted when nothing speaks against it. */
data class ReleaseDecision(
    val candidate: ReleaseCandidate,
    /** All reasons, not only the first one. */
    val refusals: List<Refusal>,
    /** The place in the tiers of the profile, null when the quality isn't in it. */
    val tier: Int?,
    val points: Int,
    /** What it would bring. */
    val items: Set<MetadataId>,
    /** Those that aren't needed or not allowed. They're left out if the client can do that, and never imported. */
    val skippedItems: Set<MetadataId> = emptySet(),
    val replacedFiles: Set<MediaLinkId> = emptySet(),
    /** When it may be downloaded, if it only waits for a better one. */
    val waitsUntil: Instant? = null,
    /** Has a file for each episode, so some of them can be left out. */
    val isPack: Boolean = false,
) {
    val isAccepted: Boolean get() = refusals.isEmpty()

    /** For a person who picks it. */
    val isSuitable: Boolean get() = refusals.all { it.isNotice }
}

/** What can be solved without another release, so one with only these is kept for later. */
val PASSING_REASONS: Set<RefusalReason> = setOf(
    RefusalReason.WAITING_FOR_BETTER,
    RefusalReason.WAITING_FOR_PROTOCOL,
    RefusalReason.NOT_ENOUGH_SPACE,
    RefusalReason.SPACE_UNKNOWN,
    RefusalReason.LIBRARY_DISCONNECTED,
    RefusalReason.LIBRARY_NOT_SET_UP,
    RefusalReason.NO_CLIENT,
    RefusalReason.ALREADY_DOWNLOADING,
    RefusalReason.MANAGED_ELSEWHERE,
    RefusalReason.TOO_MANY_ATTEMPTS,
    RefusalReason.UNKNOWN_FILE,
)

/** Whether nothing speaks against the release itself. */
internal fun Collection<Refusal>.areAllPassing(): Boolean = all { it.reason in PASSING_REASONS }
