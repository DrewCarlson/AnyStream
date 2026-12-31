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
import anystream.acquisition.release.Resolution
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
    /** For people. */
    val providerName: String? = null,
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
    /** Only gives its files to those who post thanks, which nobody has allowed. */
    val needsThanks: Boolean = false,
    /** The same when it's allowed. The server only loads a release once then, as each try can post them. */
    val postsThanks: Boolean = false,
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
    /** From when on a movie is published for home, so that older releases can only be copies from a cinema. Null when nobody knows. */
    val homeAt: Instant? = null,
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
    /** Whose releases its season has until now, null when that doesn't matter. */
    val followedGroup: String? = null,
    /** The best resolution that an earlier version of the title is there for, null when this one doesn't look for a better one. */
    val otherResolution: Resolution? = null,
)

data class PresentFile(
    val id: MediaLinkId,
    /** Everything that it has. It may only be replaced when all of them get another file. */
    val items: Set<MetadataId>,
    /** Whether the server may replace it: it has put it there for the version, or [ownSince] is set. All others need a person. */
    val isBound: Boolean,
    /** What was stored at the import, never what its present name says. */
    val release: ReleaseName?,
    /** Those of the present profile, null when the source of the file isn't known. */
    override val tier: Int?,
    /** Null when too little is known about the file, then only the tiers are compared. */
    override val points: Int?,
    val importedAt: Instant? = null,
    /** Of the file itself, for people. */
    val name: String = "",
    val path: String? = null,
    val sizeBytes: Long? = null,
    /** In milliseconds since 1970. */
    val modifiedAt: Long? = null,
    override val score: PolicyScore? = null,
    /** When a person has asked for one of the [followedGroup] instead. */
    val replaceRequestedAt: Instant? = null,
    /** See [WantedItemState.followedGroup]. */
    val followedGroup: String? = null,
    /** Since when the title allows that this file is replaced, although the server hasn't downloaded it. Null for all others. */
    val ownSince: Instant? = null,
    /** Who has picked its release, null when nobody knows. */
    val chosenBy: ChosenBy? = null,
) : Graded {
    /** Since when better ones take its place. */
    val comparedSince: Instant? get() = findComparedSince(importedAt, replaceRequestedAt, ownSince)

    /**
     * Whether it's still the one that a person wanted to have replaced by one of another group, and nobody has asked for anything
     * better since.
     *
     * @param policyReplacedAt see [QualityProfile.policyReplacedAt].
     */
    fun isOnlyForGroup(policyReplacedAt: Instant?): Boolean {
        val requestedAt = replaceRequestedAt ?: return false
        return followedGroup != null &&
            !followedGroup.equals(release?.group, ignoreCase = true) &&
            (importedAt == null || importedAt < requestedAt) &&
            listOfNotNull(policyReplacedAt, ownSince).none { it > requestedAt }
    }
}

/** The import of a file, or when a person has asked for another one or allowed that. */
internal fun findComparedSince(vararg times: Instant?): Instant? = times.filterNotNull().maxOrNull()

data class ActiveDownload(
    override val tier: Int?,
    override val points: Int,
    val release: ReleaseName?,
    /** Has no sources anymore, so another release may be downloaded. */
    val isStalled: Boolean = false,
    override val score: PolicyScore? = null,
) : Graded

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
    override val tier: Int?,
    override val points: Int,
    /** What it would bring. */
    val items: Set<MetadataId>,
    /** Those that aren't needed or not allowed. They're left out if the client can do that, and never imported. */
    val skippedItems: Set<MetadataId> = emptySet(),
    val replacedFiles: Set<MediaLinkId> = emptySet(),
    /** When it may be downloaded, if it only waits for a better one. */
    val waitsUntil: Instant? = null,
    /** Has a file for each episode, so some of them can be left out. */
    val isPack: Boolean = false,
    override val score: PolicyScore? = null,
) : Graded {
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
    RefusalReason.UNKNOWN_FOR_POLICY,
    RefusalReason.THANKS_NEEDED,
)

/** Neither time nor another try solves them. */
internal val REASONS_FOR_PEOPLE = setOf(RefusalReason.UNKNOWN_FOR_POLICY, RefusalReason.THANKS_NEEDED)

/** Whether only a person can take it, as its name doesn't tell enough or its site needs a permission. */
internal fun Collection<Refusal>.isUpToPerson(): Boolean = any { it.reason in REASONS_FOR_PEOPLE }

/** Whether nothing speaks against the release itself. */
internal fun Collection<Refusal>.areAllPassing(): Boolean = all { it.reason in PASSING_REASONS }
