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
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleasePart
import anystream.acquisition.release.TitleMatch
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** So many people have a release whose size can't be judged, otherwise it could be anything. */
private const val SAFE_SEEDERS = 10
private const val SAFE_GRABS = 10

/** The day of an episode has no time zone, and some publish it at the start of their day. */
private val AIR_DATE_TOLERANCE = 1.days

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
        val tier = name?.let { profile.tierOf(it.quality) }
        val preferences = name?.let {
            profile.checkPreferences(PreferenceSubject(it, candidate.sizeBytes, candidate.downloadFactor, wanted.originalLanguage))
        }
        val points = preferences?.points ?: 0
        val contents = findContents(candidate, wanted)
        val refusals = mutableListOf<Refusal>()

        refusals += checkIdentity(candidate, wanted, contents)
        refusals += checkTime(candidate, wanted, contents, state)
        if (name != null) {
            refusals += checkQuality(name, tier)
            refusals += checkPreferences(preferences!!, profile)
            refusals += checkLanguages(name, candidate, wanted, profile)
            refusals += checkSize(name, candidate, contents, profile, state)
        }
        val files = if (name == null) {
            FileCheck()
        } else {
            checkFiles(Replacement(name, tier, points, contents.ids), contents, profile, state)
        }
        refusals += files.refusals
        if (candidate.isImported) refusals += Refusal(RefusalReason.ALREADY_IMPORTED)
        if (candidate.wasDownloaded && !state.isOfPerson) refusals += Refusal(RefusalReason.ALREADY_DOWNLOADED)
        refusals += checkSafety(candidate, state)
        refusals += checkSpace(candidate, state)
        refusals += checkUserRules(contents, wanted, state)

        val waits = findWaits(candidate, tier, points, profile, state)
        val isOnlyWaiting = refusals.isEmpty() && waits.isNotEmpty()
        refusals += waits.map { Refusal(it.key) }
        return ReleaseDecision(
            candidate = candidate,
            refusals = refusals,
            tier = tier,
            points = points,
            items = contents.ids,
            skippedItems = files.skippedItems,
            replacedFiles = files.replacedFiles,
            waitsUntil = if (isOnlyWaiting) waits.values.max() else null,
        )
    }
}

private val DecisionState.isOfPerson: Boolean get() = chosenBy == ChosenBy.PERSON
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
            addAll(checkEpisodes(name, identity, wanted, contents))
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
                if (episodes.isPartialSeason) add(Refusal(RefusalReason.PARTIAL_SEASON))
                if (episodes.seasonCount > 1) add(Refusal(RefusalReason.SEVERAL_SEASONS, actual = episodes.seasonCount.toString()))
            }
        }
    }

private fun checkTime(
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
    contents: Contents,
    state: DecisionState,
): List<Refusal> =
    buildList {
        if (state.isOfServer) {
            if (contents.isSeason) {
                val seasons = contents.items.mapNotNull { it.seasonId }.toSet()
                val airing = wanted.items.filter { it.id in contents.ids || it.seasonId in seasons }.filterNot { it.isAvailable }
                if (airing.isNotEmpty()) add(Refusal(RefusalReason.SEASON_NOT_OVER, expected = airing.lastDate()?.toString()))
            } else {
                val missing = contents.items.filterNot { it.isAvailable }
                if (missing.isNotEmpty()) add(Refusal(RefusalReason.NOT_AVAILABLE_YET, expected = missing.lastDate()?.toString()))
            }
        }
        // Movies often appear in one country before the known date.
        val airedAt = if (wanted.isShow) contents.items.lastDate() else null
        val publishedAt = candidate.publishedAt
        if (airedAt != null && publishedAt != null && publishedAt + AIR_DATE_TOLERANCE < airedAt) {
            add(Refusal(RefusalReason.PUBLISHED_TOO_EARLY, publishedAt.toString(), airedAt.toString()))
        }
    }

private fun List<WantedItemState>.lastDate(): Instant? = mapNotNull { it.availableAt }.maxOrNull()

private fun checkQuality(
    name: ReleaseName,
    tier: Int?,
): List<Refusal> =
    buildList {
        val quality = name.quality
        if (ReleasePart.QUALITY in name.unclear || (tier == null && quality.source == null && quality.modifier == QualityModifier.NONE)) {
            add(Refusal(RefusalReason.QUALITY_UNKNOWN, actual = quality.toText()))
        } else if (tier == null) {
            add(Refusal(RefusalReason.QUALITY_NOT_WANTED, actual = quality.toText()))
        }
        if (name.is3d) add(Refusal(RefusalReason.QUALITY_NOT_WANTED, actual = "3D"))
    }

private fun checkPreferences(
    result: PreferenceResult,
    profile: QualityProfile,
): List<Refusal> =
    buildList {
        result.missing.forEach { add(Refusal(RefusalReason.REQUIRED_PREFERENCE_MISSING, expected = it.toText())) }
        result.unwanted.forEach { add(Refusal(RefusalReason.UNWANTED_PREFERENCE, actual = it.toText())) }
        val minimum = profile.minimumPoints
        if (minimum != null && result.points < minimum) {
            add(Refusal(RefusalReason.TOO_FEW_POINTS, result.points.toString(), minimum.toString()))
        }
    }

private fun checkLanguages(
    name: ReleaseName,
    candidate: ReleaseCandidate,
    wanted: WantedRelease,
    profile: QualityProfile,
): List<Refusal> =
    buildList {
        val language = profile.audioLanguage
        // Dubbed, but in which language? The names of most dubs say it, so that nothing else can be assumed.
        val isUnknown = ReleasePart.LANGUAGES in name.unclear && !name.languages.isStated && language != AudioLanguage.Any
        if (isUnknown || !name.languages.has(language, wanted.originalLanguage, candidate.provider.multiLanguages)) {
            val expected = if (language is AudioLanguage.Chosen) language.code else wanted.originalLanguage
            add(Refusal(RefusalReason.OTHER_LANGUAGE, name.languages.toText(), expected))
        }
        if (name.languages.hasBurnedInSubtitles) add(Refusal(RefusalReason.BURNED_IN_SUBTITLES))
    }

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
    profile: QualityProfile,
    state: DecisionState,
): FileCheck {
    // A file with several episodes appears in each of them.
    val refusalsByFile = contents.items
        .mapNotNull { it.file }
        .distinctBy { it.id }
        .associate { it.id to it.refusalsFor(replacement, profile, state.now) }

    fun WantedItemState.findRefusals(): List<Refusal> =
        listOfNotNull(findOtherDownload(replacement, state)) + file?.let { refusalsByFile[it.id] }.orEmpty()

    val refusals = contents.items.associate { it.id to it.findRefusals() }
    val wantedItems = contents.items.filter { refusals.getValue(it.id).isEmpty() && (!state.isOfServer || it.isMonitored) }
    val wantedIds = wantedItems.mapTo(mutableSetOf()) { it.id }
    // When one episode of a file is left out, the file has to stay, and so the others in it aren't needed either.
    val useful = wantedItems.filter { it.file?.isCoveredBy(wantedIds) != false }
    val hasEnough = contents.ids.isEmpty() || useful.size * 2 >= contents.ids.size
    val tooMany = Refusal(RefusalReason.TOO_MANY_EPISODES, contents.ids.size.toString(), useful.size.toString())
    if (!contents.isPack) {
        val files = contents.items.mapNotNull { it.file }
        return FileCheck(
            refusals = refusals.values.flatten().distinct() + listOfNotNull(tooMany.takeIf { contents.ids.size > 1 && !hasEnough }),
            replacedFiles = files.filter { it.isBound && it.isCoveredBy(contents.ids) }.mapTo(mutableSetOf()) { it.id },
        )
    }
    val kept = contents.ids - useful.mapTo(mutableSetOf()) { it.id }
    return FileCheck(
        refusals = when {
            hasEnough -> emptyList()
            useful.isEmpty() -> refusals.values.flatten().distinct() + tooMany
            else -> listOf(tooMany)
        },
        // All of them would be an empty download. A person who takes it anyway wants everything.
        skippedItems = if (useful.isEmpty()) emptySet() else kept,
        replacedFiles = useful.mapNotNull { it.file?.id }.toSet(),
    )
}

/** A person can also have one that is better than everything that is loading. Those that have stopped don't count. */
private fun WantedItemState.findOtherDownload(
    replacement: Replacement,
    state: DecisionState,
): Refusal? =
    downloads
        .filterNot { it.isStalled }
        .firstOrNull { download ->
            val isImproved = state.isOfPerson && replacement.tier != null && download.tier != null &&
                isBetter(replacement.tier, replacement.points, download.tier, download.points)
            !isImproved
        }?.let { Refusal(RefusalReason.ALREADY_DOWNLOADING, expected = it.release?.name) }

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
        if (state.isOfPerson) return@buildList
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
    tier: Int?,
    points: Int,
    profile: QualityProfile,
    state: DecisionState,
): Map<RefusalReason, Instant> {
    if (!state.isOfServer) return emptyMap()
    val firstFoundAt = state.firstFoundAt ?: state.now
    val preferred = profile.preferredProtocol
    // Nothing comes with a protocol that has no client.
    val isOtherProtocol = preferred != null && preferred in state.protocols && candidate.protocol != preferred
    return buildMap {
        if (!profile.isTargetReached(tier, points)) {
            put(RefusalReason.WAITING_FOR_BETTER, firstFoundAt + profile.waitMinutes.minutes)
        }
        if (isOtherProtocol) put(RefusalReason.WAITING_FOR_PROTOCOL, firstFoundAt + profile.protocolWaitMinutes.minutes)
    }.filterValues { it > state.now }
}

/** Language neutral, null when nothing is stated. */
private fun ReleaseLanguages.toText(): String? =
    (audio.sorted() + listOfNotNull("MULTI".takeIf { hasSeveral })).joinToString(" ").ifEmpty { null }
