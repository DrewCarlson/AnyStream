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

import anystream.acquisition.release.EpisodeMatch
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.TitleMatch
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** So many people have a release whose size can't be judged, otherwise it could be anything. */
private const val SAFE_SEEDERS = 10
private const val SAFE_GRABS = 10

/** The day of an episode has no time zone, and some publish it at the start of their day. */
private val AIR_DATE_TOLERANCE = 1.days

/** The day of an episode begins earlier in the east than in UTC. */
private val FIRST_TIME_ZONE = 14.hours

/** An episode without a date has aired as well when a later one of its season has for that long. */
private val SURELY_AIRED_AFTER = 30.days

/** Usenet always loads the whole pack. */
private const val USENET_PARTS_NEEDED = 2
private const val USENET_PARTS = 3

/** The packed files stay until everything is unpacked. */
internal const val USENET_SPACE_FACTOR = 2

/** Decides whether a release is downloaded. All rules are checked, so that every reason can be shown. */
object ReleaseRules {
    fun decide(
        candidate: ReleaseCandidate,
        wanted: WantedRelease,
        profile: QualityProfile,
        state: DecisionState,
    ): ReleaseDecision {
        val name = candidate.name
        val contents = findContents(candidate, wanted)
        val grading = profile.grading
        val grade = name?.let { grading.grade(candidate.toSubject(it, contents, wanted)) }
        val files = if (name == null) {
            FileCheck()
        } else {
            checkFiles(Replacement(name, grade!!, contents.ids), contents, candidate, wanted, profile, state)
        }
        val refusals = mutableListOf<Refusal>()

        refusals += checkIdentity(candidate, wanted, contents, files.skippedItems, state)
        refusals += checkTime(candidate, wanted, contents, state)
        if (name != null) {
            refusals += grade!!.refusals
            // Nobody admits it in the name of such a copy.
            val isDoubtful = profile.policy != null && name.quality.run { source == null && !isUnknown }
            // Once it's published for home, such a copy from before is still there.
            val uploadedAt = minOf(candidate.publishedAt ?: state.now, state.now)
            val isFromCinema = !wanted.isShow && contents.items.any { item -> item.homeAt.let { it == null || it > uploadedAt } }
            if (isDoubtful && isFromCinema && refusals.none { it.reason == RefusalReason.QUALITY_UNKNOWN }) {
                refusals += Refusal(RefusalReason.QUALITY_UNKNOWN, actual = name.quality.toText())
            }
            refusals += checkSize(name, candidate, contents, profile, state)
        }
        refusals += files.refusals
        val isImported = candidate.isImported || (state.isOfPerson && candidate.importedItems.any { it in wanted.searchedItems })
        if (isImported) refusals += Refusal(RefusalReason.ALREADY_IMPORTED)
        if (candidate.wasDownloaded && !state.isOfPerson) refusals += Refusal(RefusalReason.ALREADY_DOWNLOADED)
        refusals += checkSafety(candidate, state)
        refusals += checkSpace(candidate, state)
        refusals += checkUserRules(contents, wanted, state)

        val waits = findWaits(candidate, grade, profile, state)
        val isOnlyWaiting = refusals.isEmpty() && waits.isNotEmpty()
        refusals += waits.map { Refusal(it.key) }
        return ReleaseDecision(
            candidate = candidate,
            refusals = refusals,
            tier = grade?.tier,
            points = grade?.points ?: 0,
            items = contents.ids,
            skippedItems = files.skippedItems,
            replacedFiles = files.replacedFiles,
            waitsUntil = if (isOnlyWaiting) waits.values.max() else null,
            isPack = contents.isPack,
            score = grade?.score,
        )
    }
}

private fun ReleaseCandidate.toSubject(
    name: ReleaseName,
    contents: Contents,
    wanted: WantedRelease,
): PreferenceSubject {
    // What is there already can have the group that was followed before.
    val missing = contents.items.filter { it.file == null }
    val followed = missing.ifEmpty { contents.items }.mapNotNull { it.followedGroup }.distinct()
    return PreferenceSubject(
        release = name,
        sizeBytes = sizeBytes,
        downloadFactor = downloadFactor,
        originalLanguage = wanted.originalLanguage,
        multiLanguages = provider.multiLanguages,
        runtime = contents.runtime,
        source = ReleaseOffer(protocol, providerId, providerName),
        isShow = wanted.isShow,
        // One of several seasons can only have the group of one of them.
        followedGroup = followed.firstOrNull { !it.equals(name.group, ignoreCase = true) } ?: followed.firstOrNull(),
    )
}

/** Whether an episode can already have been published somewhere. */
internal fun hasAired(
    availableAt: Instant?,
    now: Instant,
): Boolean = availableAt != null && availableAt - FIRST_TIME_ZONE <= now

internal val DecisionState.isOfPerson: Boolean get() = chosenBy == ChosenBy.PERSON
private val DecisionState.isOfServer: Boolean get() = chosenBy == ChosenBy.SERVER

/** The movie or episodes in a release. */
private class Contents(
    val ids: Set<MetadataId>,
    /** Without those that the server doesn't know the state of. */
    val items: List<WantedItemState>,
    /** Has a file for each episode, so some of them can be left out. */
    val isPack: Boolean,
    /** Complete seasons, not only some episodes of them. */
    val isSeason: Boolean,
) {
    /** Of all together, null when it isn't known for one of them. */
    val runtime: Duration? = items
        .mapNotNull { it.runtime }
        .takeIf { it.isNotEmpty() && it.size == ids.size }
        ?.fold(Duration.ZERO, Duration::plus)
}

private fun findContents(
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
): Contents {
    val stated = candidate.name?.episodes
    val ids = if (wanted.isShow) {
        (candidate.identity?.episodes as? EpisodeMatch.Certain)?.episodes.orEmpty().toSet()
    } else {
        wanted.items.mapTo(mutableSetOf()) { it.id }
    }
    val isSeason = wanted.isShow && (stated is ReleaseEpisodes.Seasons || stated is ReleaseEpisodes.CompleteSeries)
    return Contents(
        ids = ids,
        items = wanted.items.filter { it.id in ids },
        isPack = isSeason || (stated is ReleaseEpisodes.Absolute && stated.isPack),
        isSeason = isSeason,
    )
}

private fun checkIdentity(
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
    contents: Contents,
    skippedItems: Set<MetadataId>,
    state: DecisionState,
): List<Refusal> {
    val name = candidate.name
    val identity = candidate.identity
    if (name == null || identity == null) return listOf(Refusal(RefusalReason.NAME_NOT_UNDERSTOOD))
    return buildList {
        when (identity.title) {
            TitleMatch.EXACT -> Unit
            TitleMatch.OTHER_TITLE -> add(Refusal(RefusalReason.OTHER_TITLE, actual = name.titles.firstOrNull()))
            TitleMatch.OTHER_YEAR -> add(Refusal(RefusalReason.OTHER_YEAR, actual = name.year?.toString()))
            TitleMatch.UNCERTAIN -> add(Refusal(RefusalReason.UNCERTAIN_TITLE, actual = name.titles.firstOrNull()))
        }
        if (name.isBonusMaterial) add(Refusal(RefusalReason.BONUS_MATERIAL))
        if (name.part != null) add(Refusal(RefusalReason.MOVIE_IN_PARTS, actual = name.part.toString()))
        if (wanted.isShow) {
            addAll(checkEpisodes(name, identity, wanted, contents, skippedItems, state))
        } else if (identity.title == TitleMatch.EXACT && name.episodes.isOfShow()) {
            // A show can have the same title and year.
            add(Refusal(RefusalReason.OTHER_TITLE, actual = name.titles.firstOrNull()))
        }
    }
}

/** Some movies have a part in their title, everything else belongs to a show. */
private fun ReleaseEpisodes?.isOfShow(): Boolean = this != null && this !is ReleaseEpisodes.Parts && this !is ReleaseEpisodes.Special

private fun checkEpisodes(
    name: ReleaseName,
    identity: ReleaseIdentity,
    wanted: WantedRelease,
    contents: Contents,
    skippedItems: Set<MetadataId>,
    state: DecisionState,
): List<Refusal> =
    when (val episodes = identity.episodes) {
        null, EpisodeMatch.None -> {
            listOf(Refusal(RefusalReason.OTHER_EPISODE))
        }

        is EpisodeMatch.Uncertain -> {
            listOf(Refusal(RefusalReason.UNCERTAIN_EPISODE))
        }

        is EpisodeMatch.Certain -> {
            buildList {
                val hasOnlyExtras = (name.episodes as? ReleaseEpisodes.Seasons)?.isExtras == true
                if (hasOnlyExtras || contents.ids.none { it in wanted.searchedItems }) add(Refusal(RefusalReason.OTHER_EPISODE))
                if (episodes.isPartialSeason || contents.isPartOfSeason(wanted, state)) add(Refusal(RefusalReason.PARTIAL_SEASON))
                if (episodes.seasonCount > 1 && !(state.isOfPerson && contents.hasOnlySearchedSeasons(wanted, skippedItems))) {
                    add(Refusal(RefusalReason.SEVERAL_SEASONS, actual = episodes.seasonCount.toString()))
                }
            }
        }
    }

/**
 * Somebody who searches a whole show also means releases with several of its seasons. Once a download has failed, only the episodes
 * that it would have brought are searched, without the seasons that are there already.
 */
private fun Contents.hasOnlySearchedSeasons(
    wanted: WantedRelease,
    skippedItems: Set<MetadataId>,
): Boolean {
    val searched = wanted.items
        .filter { it.id in wanted.searchedItems }
        .mapNotNull { it.seasonId }
        .toSet()
    val others = items.filter { it.seasonId !in searched }
    return items.isNotEmpty() && (others.isEmpty() || (searched.size > 1 && others.all { it.id in skippedItems }))
}

/** Packs of anime name their first and last episode, which can be only some of the season. */
private fun Contents.isPartOfSeason(
    wanted: WantedRelease,
    state: DecisionState,
): Boolean {
    if (state.isOfPerson || !isPack || isSeason) return false
    val seasons = items.mapNotNull { it.seasonId }.toSet()
    return wanted.items.any { it.seasonId in seasons && it.id !in ids }
}

private fun checkTime(
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
    contents: Contents,
    state: DecisionState,
): List<Refusal> =
    buildList {
        if (contents.isPack && !state.isOfPerson) {
            val seasons = contents.items.mapNotNull { it.seasonId }.toSet()
            val airing = wanted.items
                .filter { it.id in contents.ids || it.seasonId in seasons }
                .filterNot { it.isAvailable || it.hasSurelyAired(wanted, state) }
            if (airing.isNotEmpty()) add(Refusal(RefusalReason.SEASON_NOT_OVER, expected = airing.lastDate()?.toString()))
        } else if (state.isOfServer) {
            val missing = contents.items.filterNot { it.isAvailable }
            if (missing.isNotEmpty()) add(Refusal(RefusalReason.NOT_AVAILABLE_YET, expected = missing.lastDate()?.toString()))
        }
        // Movies often appear in one country before the known date.
        val airedAt = if (wanted.isShow) contents.items.lastDate() else null
        val publishedAt = candidate.publishedAt
        if (airedAt != null && publishedAt != null && publishedAt + AIR_DATE_TOLERANCE < airedAt) {
            add(Refusal(RefusalReason.PUBLISHED_TOO_EARLY, publishedAt.toString(), airedAt.toString()))
        }
    }

/** Without a date of its own. */
private fun WantedItemState.hasSurelyAired(
    wanted: WantedRelease,
    state: DecisionState,
): Boolean {
    val own = number ?: return false
    if (availableAt != null) return false
    return wanted.items.any { other ->
        val airedAt = other.availableAt
        other.seasonId == seasonId && (other.number ?: 0) > own && airedAt != null && airedAt < state.now - SURELY_AIRED_AFTER
    }
}

private fun List<WantedItemState>.lastDate(): Instant? = mapNotNull { it.availableAt }.maxOrNull()

private fun checkSize(
    name: ReleaseName,
    candidate: ReleaseCandidate,
    contents: Contents,
    profile: QualityProfile,
    state: DecisionState,
): List<Refusal> {
    // Without episodes there is nothing to compare with, and another reason to refuse it.
    if (contents.ids.isEmpty()) return emptyList()
    val size = candidate.sizeBytes?.takeIf { it > 0 }
    val runtime = contents.runtime?.takeIf { it > Duration.ZERO }
    if (size == null || runtime == null) {
        val isSafe = when (candidate.protocol) {
            DownloadProtocol.TORRENT -> (candidate.seeders ?: 0) >= SAFE_SEEDERS
            DownloadProtocol.USENET -> (candidate.grabs ?: 0) >= SAFE_GRABS
        }
        return if (isSafe || state.isOfPerson) emptyList() else listOf(Refusal(RefusalReason.SIZE_UNKNOWN, actual = size?.toString()))
    }
    val range = profile.sizeRangeOf(name.quality, runtime) ?: return emptyList()
    return when (range.fit(size)) {
        SizeFit.FITS -> emptyList()
        SizeFit.TOO_SMALL -> listOf(Refusal(RefusalReason.TOO_SMALL, size.toString(), range.minimum.toString()))
        SizeFit.TOO_LARGE -> listOf(Refusal(RefusalReason.TOO_LARGE, size.toString(), range.maximum?.toString()))
    }
}

private class FileCheck(
    val refusals: List<Refusal> = emptyList(),
    val skippedItems: Set<MetadataId> = emptySet(),
    /** Also filled for refused releases, for people who download them anyway. */
    val replacedFiles: Set<MediaLinkId> = emptySet(),
)

/** Compares with the files that are there and with other downloads. */
private fun checkFiles(
    replacement: Replacement,
    contents: Contents,
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
    profile: QualityProfile,
    state: DecisionState,
): FileCheck {
    // A file with several episodes appears in each of them.
    val refusalsByFile = contents.items
        .mapNotNull { it.file }
        .distinctBy { it.id }
        .associate { file ->
            val isAgreed = state.isOfPerson && file.id in state.agreedFiles
            val isKept = if (state.isOfPerson) {
                contents.items.any { it.keepsFile && it.id in file.items }
            } else {
                // The others that are kept are found for each episode.
                file.isPickedByPerson(profile)
            }
            val kept = listOfNotNull(Refusal(RefusalReason.FILE_KEPT).takeIf { isKept })
            file.id to (file.refusalsFor(replacement, profile, state.now) + kept).filterNot { isAgreed && it.isNotice }
        }

    fun WantedItemState.findRefusals(): List<Refusal> =
        findReasonsToLeaveOut(candidate, wanted, contents, state) +
            listOfNotNull(findOtherDownload(replacement, profile, state), findOtherVersion(replacement.release)) +
            file?.let { refusalsByFile[it.id] }.orEmpty()

    val refusals = contents.items.associate { it.id to it.findRefusals() }
    val wantedItems = contents.items.filter { refusals.getValue(it.id).isEmpty() && (!state.isOfServer || it.isMonitored) }
    val wantedIds = wantedItems.mapTo(mutableSetOf()) { it.id }
    // When one episode of a file is left out, the file has to stay, and so the others in it aren't needed either.
    val useful = wantedItems.filter { it.file?.isCoveredBy(wantedIds) != false }
    val isWholeLoaded = wanted.isShow && !state.isOfPerson && candidate.protocol == DownloadProtocol.USENET
    // For a person, an episode with a file can be meant as well.
    val usefulCount = if (state.isOfPerson) contents.items.count { item -> refusals.getValue(item.id).all { it.isNotice } } else useful.size
    val hasEnough = contents.ids.isEmpty() ||
        if (contents.isPack && isWholeLoaded) {
            usefulCount * USENET_PARTS >= contents.ids.size * USENET_PARTS_NEEDED
        } else {
            usefulCount * 2 >= contents.ids.size
        }
    val tooMany = Refusal(RefusalReason.TOO_MANY_EPISODES, contents.ids.size.toString(), usefulCount.toString())
    if (!contents.isPack) {
        val files = contents.items.mapNotNull { it.file }
        return FileCheck(
            refusals = refusals.values.flatten().distinct() + listOfNotNull(tooMany.takeIf { contents.ids.size > 1 && !hasEnough }),
            replacedFiles = files.filter { it.isBound && it.isCoveredBy(contents.ids) }.mapTo(mutableSetOf()) { it.id },
        )
    }
    val kept = contents.ids - useful.mapTo(mutableSetOf()) { it.id }
    val searched = contents.items.filter { it.id in wanted.searchedItems }
    // It isn't worth it for the others alone, and nobody has asked for them.
    val isWithoutSearched = !state.isOfPerson && searched.isNotEmpty() && useful.none { it.id in wanted.searchedItems }
    return FileCheck(
        refusals = when {
            isWithoutSearched && useful.isNotEmpty() -> searched.flatMap { refusals.getValue(it.id) }.distinct() + tooMany
            hasEnough && useful.isNotEmpty() -> emptyList()
            hasEnough -> refusals.values.flatten().distinct()
            useful.isEmpty() -> refusals.values.flatten().distinct() + tooMany
            else -> listOf(tooMany)
        },
        // All of them would be an empty download. A person who takes it anyway wants everything.
        skippedItems = if (useful.isEmpty()) emptySet() else kept,
        replacedFiles = useful.mapNotNull { it.file?.id }.toSet(),
    )
}

/**
 * What speaks against downloading this episode, whatever the release is worth for the others. A pack leaves it out, and one file
 * with several episodes isn't downloaded at all. Nothing for a release that a person has picked.
 */
private fun WantedItemState.findReasonsToLeaveOut(
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
    contents: Contents,
    state: DecisionState,
): List<Refusal> {
    if (!wanted.isShow || state.isOfPerson) return emptyList()
    val isSearched = id in wanted.searchedItems
    // Nobody has decided about one that isn't monitored. In a file with others, it comes with them when nothing speaks against it.
    val isAskedFor = isMonitored || (!state.isOfServer && (isSearched || (!contents.isPack && hasNothing)))
    val reasons = buildList {
        if (!isAskedFor) add(RefusalReason.NOT_MONITORED)
        if (isFileGone) add(RefusalReason.FILE_GONE)
        if (hasUnknownFile) add(RefusalReason.UNKNOWN_FILE)
        if (keepsFile) add(RefusalReason.FILE_KEPT)
        if (isRenumbered && file != null && !isSearched) add(RefusalReason.EPISODE_RENUMBERED)
        if (hasUnboundFile || isFileUnclear) add(RefusalReason.FILE_NOT_BOUND)
        if (id in candidate.downloadedItems) add(RefusalReason.ALREADY_DOWNLOADED)
        if (id in candidate.importedItems) add(RefusalReason.ALREADY_IMPORTED)
        if (id in wanted.excludedItems) add(RefusalReason.AUTOMATIC_DOWNLOADS_OFF)
        if (state.isOfServer) {
            // Suggestions are looked for separately, so that nothing is started together with them.
            if (wanted.isOnlySuggested) {
                if (!isSearched && !isOnlySuggested) add(RefusalReason.AUTOMATIC_DOWNLOADS_OFF)
            } else {
                if (hasTooManyAttempts) add(RefusalReason.TOO_MANY_ATTEMPTS)
                if (isOnlySuggested) add(RefusalReason.AUTOMATIC_DOWNLOADS_OFF)
            }
        }
    }
    return reasons.map { Refusal(it) }
}

private val WantedItemState.hasNothing: Boolean get() = file == null && downloads.isEmpty()

/** Whether the server may start nothing of what was searched. */
private val WantedRelease.isOnlySuggested: Boolean
    get() = items.filter { it.id in searchedItems }.let { searched -> searched.isNotEmpty() && searched.all { it.isOnlySuggested } }

/** A person can also have one that is better than everything that is loading. Those that have stopped don't count. */
private fun WantedItemState.findOtherDownload(
    replacement: Replacement,
    profile: QualityProfile,
    state: DecisionState,
): Refusal? =
    downloads
        .filterNot { it.isStalled }
        .firstOrNull { download ->
            val isImproved = state.isOfPerson && profile.grading.isWorthReplacing(replacement, download)
            !isImproved
        }?.let { Refusal(RefusalReason.ALREADY_DOWNLOADING, expected = it.release?.name) }

/** An earlier version of the title is there for that picture. Both files would have the same name, and be the same twice. */
private fun WantedItemState.findOtherVersion(release: ReleaseName): Refusal? {
    val other = otherResolution ?: return null
    val resolution = release.quality.resolution ?: return null
    return Refusal(
        RefusalReason.FOR_OTHER_VERSION,
        "${resolution.height}p",
        "${other.height}p",
    ).takeIf { resolution.height <= other.height }
}

private fun checkSafety(
    candidate: ReleaseCandidate,
    state: DecisionState,
): List<Refusal> =
    buildList {
        if (candidate.isBlocked) add(Refusal(RefusalReason.BLOCKED))
        if (candidate.hasDangerousFile) add(Refusal(RefusalReason.DANGEROUS_FILE))
        val seeders = candidate.seeders
        val minimum = candidate.provider.minimumSeeders
        if (candidate.protocol == DownloadProtocol.TORRENT && seeders != null && seeders < minimum) {
            add(Refusal(RefusalReason.TOO_FEW_SEEDERS, seeders.toString(), minimum.toString()))
        }
        if (candidate.provider.isPaused) add(Refusal(RefusalReason.PROVIDER_PAUSED))
        if (candidate.provider.needsThanks) add(Refusal(RefusalReason.THANKS_NEEDED))
        if (candidate.protocol !in state.protocols) add(Refusal(RefusalReason.NO_CLIENT, expected = candidate.protocol.name))
    }

private fun checkSpace(
    candidate: ReleaseCandidate,
    state: DecisionState,
): List<Refusal> {
    if (!state.isOfPerson) {
        when (state.library) {
            LibraryState.READY -> Unit
            LibraryState.DISCONNECTED -> return listOf(Refusal(RefusalReason.LIBRARY_DISCONNECTED))
            LibraryState.NOT_SET_UP -> return listOf(Refusal(RefusalReason.LIBRARY_NOT_SET_UP))
        }
        // Without a client there is nobody to ask.
        val isUnknown = state.freeLibraryBytes == null || (state.freeDownloadBytes == null && candidate.protocol in state.protocols)
        if (isUnknown) return listOf(Refusal(RefusalReason.SPACE_UNKNOWN))
    }
    val size = candidate.sizeBytes ?: if (state.isOfPerson) return emptyList() else 0
    val downloadSize = if (candidate.protocol == DownloadProtocol.USENET) size * USENET_SPACE_FACTOR else size
    val missing = listOfNotNull(
        state.freeDownloadBytes?.let { it to downloadSize },
        state.freeLibraryBytes?.let { it to size },
    ).firstOrNull { (free, needed) -> free - state.reservedBytes < needed } ?: return emptyList()
    val available = (missing.first - state.reservedBytes).coerceAtLeast(0)
    return listOf(Refusal(RefusalReason.NOT_ENOUGH_SPACE, missing.second.toString(), available.toString()))
}

private fun checkUserRules(
    contents: Contents,
    wanted: WantedRelease,
    state: DecisionState,
): List<Refusal> =
    buildList {
        if (wanted.isManagedElsewhere) add(Refusal(RefusalReason.MANAGED_ELSEWHERE))
        // Those of episodes are checked for each of them.
        if (state.isOfPerson || wanted.isShow) return@buildList
        // Also for a search that somebody has asked for, as the file can have been deleted or restored since.
        if (contents.items.any { it.isFileGone }) add(Refusal(RefusalReason.FILE_GONE))
        if (contents.items.any { it.hasUnknownFile }) add(Refusal(RefusalReason.UNKNOWN_FILE))
        if (contents.items.any { it.keepsFile }) add(Refusal(RefusalReason.FILE_KEPT))
        // The import would leave both of them.
        if (contents.items.any { it.hasUnboundFile }) add(Refusal(RefusalReason.FILE_NOT_BOUND))
        if (!state.isOfServer) return@buildList
        if (contents.items.isNotEmpty() && contents.items.none { it.isMonitored }) add(Refusal(RefusalReason.NOT_MONITORED))
        if (contents.items.any { it.hasTooManyAttempts }) add(Refusal(RefusalReason.TOO_MANY_ATTEMPTS))
    }

/** What it waits for, each with its end. */
private fun findWaits(
    candidate: ReleaseCandidate,
    grade: Grade?,
    profile: QualityProfile,
    state: DecisionState,
): Map<RefusalReason, Instant> {
    if (!state.isOfServer) return emptyMap()
    val firstFoundAt = state.firstFoundAt ?: state.now
    val preferred = profile.preferredProtocol
    // Nothing comes with a protocol that has no client.
    val isOtherProtocol = preferred != null && preferred in state.protocols && candidate.protocol != preferred
    return buildMap {
        if (grade == null || profile.grading.mustWait(grade)) {
            put(RefusalReason.WAITING_FOR_BETTER, firstFoundAt + profile.grading.waitTime)
        }
        if (isOtherProtocol) put(RefusalReason.WAITING_FOR_PROTOCOL, firstFoundAt + profile.protocolWaitMinutes.minutes)
    }.filterValues { it > state.now }
}
