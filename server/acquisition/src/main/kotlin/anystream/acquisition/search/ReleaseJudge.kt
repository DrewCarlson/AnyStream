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
package anystream.acquisition.search

import anystream.acquisition.decision.DecisionState
import anystream.acquisition.decision.PolicyScore
import anystream.acquisition.decision.PreferenceSubject
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.ProviderRules
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.REASONS_FOR_PEOPLE
import anystream.acquisition.decision.ReleaseCandidate
import anystream.acquisition.decision.ReleaseDecision
import anystream.acquisition.decision.ReleaseOffer
import anystream.acquisition.decision.ReleaseRanking
import anystream.acquisition.decision.ReleaseRules
import anystream.acquisition.decision.Replacement
import anystream.acquisition.decision.WantedRelease
import anystream.acquisition.decision.areAllPassing
import anystream.acquisition.decision.describe
import anystream.acquisition.decision.isCoveredBy
import anystream.acquisition.decision.isSameAs
import anystream.acquisition.decision.isUpToPerson
import anystream.acquisition.decision.refusalsFor
import anystream.acquisition.decision.scoreOffer
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.provider.ReleaseFile
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.release.EpisodeChoice
import anystream.acquisition.release.EpisodeMatch
import anystream.acquisition.release.EpisodeNumbers
import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.ReleasePart
import anystream.acquisition.release.TitleMatch
import anystream.acquisition.release.TitleMatcher
import anystream.acquisition.release.isNameOfProgram
import anystream.acquisition.tracking.FoundTarget
import anystream.acquisition.tracking.UNNAMED_RELEASE
import anystream.acquisition.tracking.cleanReleaseTitle
import anystream.db.AnimeState
import anystream.db.findBlocking
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseNumbering
import anystream.models.ReleaseProviderId
import anystream.models.api.FoundRelease
import torrentsearch.models.Protocol
import torrentsearch.models.TorrentDescription
import torrentsearch.models.TorrentGroups
import java.util.IdentityHashMap

/** A result of one site. */
class LocatedRelease(
    val providerId: ReleaseProviderId,
    val providerName: String,
    val protocol: DownloadProtocol,
    val rules: ProviderRules,
    val match: ReleaseMatch,
) {
    internal fun withFile(file: ReleaseFile): LocatedRelease =
        LocatedRelease(providerId, providerName, protocol, rules, match.withFile(file))
}

/** A file of the library that the server wouldn't replace by a release, so that a person has to decide about it. */
class QuestionedFile(
    val file: PresentFile,
    /** Why it wouldn't. */
    val notices: List<Refusal>,
    /** Whether it stays anyway, as the episodes of it are left out. */
    val isKept: Boolean,
    /** Whether the person has decided to replace it. */
    val isAgreed: Boolean,
)

/** Results with the same hash are one release. */
class SearchedRelease(
    /** The same for the same release in every search. */
    val key: String,
    /** The one that it's downloaded from is the first. Another one is used when that doesn't work. */
    val locations: List<LocatedRelease>,
    /** Null when it wasn't understood. */
    val name: ReleaseName?,
    /** All reasons against it. */
    val refusals: List<Refusal>,
    /** Null in a search without a title. */
    val decision: ReleaseDecision? = null,
    /** When its numbers can mean different episodes. */
    val episodeChoices: List<EpisodeChoice> = emptyList(),
    /** What a download of it is for: all that it has and that is needed. What was searched when that isn't clear. */
    val broughtItems: Set<MetadataId> = emptySet(),
    /** Whether that would move files into the recycle bin. */
    val replacesFiles: Boolean = false,
    /** See [anystream.models.api.FoundRelease.languages]. */
    val languages: List<String> = emptyList(),
    /** Only for a person who picks it. */
    val questionedFiles: List<QuestionedFile> = emptyList(),
    /** See [anystream.models.api.FoundRelease.labels]. */
    val labels: List<String> = emptyList(),
) {
    val isAccepted: Boolean get() = refusals.isEmpty()

    /** Those that it replaces although the server wouldn't. */
    val replacedByChoice: List<QuestionedFile> get() = questionedFiles.filterNot { it.isKept }

    fun withRefusals(
        refusals: List<Refusal>,
        locations: List<LocatedRelease> = this.locations,
    ): SearchedRelease =
        SearchedRelease(
            key = key,
            locations = locations,
            name = name,
            refusals = refusals,
            decision = decision,
            episodeChoices = episodeChoices,
            broughtItems = broughtItems,
            replacesFiles = replacesFiles,
            languages = languages,
            questionedFiles = questionedFiles,
            labels = labels,
        )

    /** Whether it's wanted, although something else can have to happen first. */
    val isGood: Boolean get() = refusals.areAllPassing()

    /** Whether the server only suggests it, as nobody knows enough about it. */
    val isUpToPerson: Boolean get() = refusals.isUpToPerson()

    /** Whether that is all that speaks against it. */
    val isOnlyUpToPerson: Boolean get() = refusals.isNotEmpty() && refusals.all { it.reason in REASONS_FOR_PEOPLE }

    /** Why nobody can download it. */
    val finalRefusals: List<Refusal> get() = refusals.filter { it.reason?.canBeIgnored == false }
}

/** An earlier download, and what its release shouldn't be downloaded for again. */
internal class EarlierDownload(
    val acquisition: AcquisitionRow,
    val items: Set<MetadataId>,
)

/** What a search and its results are about. */
internal class SearchedTitle(
    val found: FoundTarget,
    val title: ImportTitle,
    val profile: QualityProfile,
    val wanted: WantedRelease,
    /** Every present file of the version, and those that belong to none. */
    val files: List<PresentFile>,
    val keepsOthers: Boolean,
    val matcher: TitleMatcher,
    /** Null for movies. */
    val numbers: EpisodeNumbers?,
    /** What the library has of a release, by its name in lower case. */
    val importedReleases: Map<String, Set<MetadataId>>,
    /** The downloads whose releases don't come again by themselves. */
    val earlierDownloads: List<EarlierDownload>,
    val numbering: ReleaseNumbering?,
    val anime: AnimeState,
    val searchNames: SearchNames,
    /** Whether the sites have another show with this name, so that a name alone says too little. */
    val hasNamesake: Boolean = false,
) {
    /** Whether a download with these would replace any. */
    fun replacesFiles(items: Set<MetadataId>): Boolean = !keepsOthers && files.any { items.containsAll(it.items) }

    /** Whether a person has chosen it. */
    fun isKept(file: PresentFile): Boolean = wanted.items.any { it.keepsFile && it.id in file.items }

    /**
     * Those with any of the episodes that the [release] brings, as they are now.
     *
     * @param isChosen whether a person has seen what the release replaces.
     */
    fun findPresent(
        release: SearchedRelease,
        isChosen: Boolean,
    ): List<PresentFileVersion> =
        files.filter { file -> file.items.any { it in release.broughtItems } }.map { file ->
            val question = release.questionedFiles.find { it.file.id == file.id }
            val isAgreed = isChosen && !keepsOthers && file.isCoveredBy(release.broughtItems) && (question?.isAgreed ?: file.isBound)
            PresentFileVersion(file.id, file.path, file.sizeBytes, file.modifiedAt, isAgreed, wasKept = isKept(file))
        }

    /**
     * Those of the [items] that nothing has come for since a person chose a release: neither a file nor another download.
     *
     * @param present the files at that time, null when nobody has looked.
     */
    fun findNeeded(
        items: Collection<MetadataId>,
        present: List<PresentFileVersion>?,
    ): List<MetadataId> {
        val added = if (keepsOthers || present == null) {
            emptySet()
        } else {
            // One that somebody has exchanged is as new as another one.
            files
                .filter { file ->
                    present.none { it.isSameAs(file) || (it.path == null && it.id == file.id) }
                }.flatMap { it.items }
                .toSet()
        }
        val loading = wanted.items
            .filter { item -> item.downloads.any { !it.isStalled } }
            .map { it.id }
            .toSet()
        return items.filter { it !in added && it !in loading }
    }
}

/** What sites know a title by. Two are of different titles when one kind of id says so and none is the same. */
private fun ReleaseMatch.findIdMatch(title: SearchNames): Boolean? {
    val same = listOfNotNull(
        imdbId?.toImdbNumber()?.let { id -> title.imdbId?.toImdbNumber()?.let { it == id } },
        tmdbId?.let { id -> title.tmdbId?.let { it == id } },
        tvdbId?.let { id -> title.tvdbId?.let { it == id } },
    )
    return if (same.isEmpty()) null else same.any { it }
}

/** Some leave out zeros at the start. */
private fun String.toImdbNumber(): Long? = removePrefix("tt").toLongOrNull()?.takeIf { it > 0 }

/** The names and ids that sites are asked for. */
internal class SearchNames(
    val title: String,
    /** Those that are tried after it, the best one first. */
    val others: List<String>,
    val year: Int?,
    /** Others in which the movie has appeared somewhere. */
    val otherYears: Set<Int>,
    val imdbId: String?,
    val tmdbId: Int?,
    val tvdbId: Int?,
    /** An ISO 639-2/T code. */
    val originalLanguage: String?,
)

/** What decides about all results of a search, as it was when it started. Nothing is loaded anymore. */
internal class ReleaseJudge(
    /** Null in a search without a title. */
    val subject: SearchedTitle?,
    private val state: DecisionState,
    /** The free space of the clients. Missing when it isn't known. */
    private val freeBytes: Map<DownloadProtocol, Long>,
    private val blocked: Map<DownloadProtocol, List<BlockedReleaseRow>>,
    private val parser: ReleaseParser,
    /** The order that a person has just chosen for the episodes. */
    private val chosenOrder: String? = null,
) {
    /** What the order comes from, see [ReleaseSearchState.policyName]. */
    val policyName: String? = subject?.profile?.takeIf { it.policy != null }?.name

    private val ranking = subject?.let { ReleaseRanking(it.profile, it.wanted, state.now, isOfPerson = isOfPerson) }

    /** Whether results of the search have a country behind the title of the show, so that others can be of the other country. */
    private var hasCountries = false

    /**
     * Has to see all results before they are judged.
     *
     * @return whether those that were judged before have to be judged again.
     */
    fun compare(releases: Collection<LocatedRelease>): Boolean {
        if (hasCountries || subject?.wanted?.isShow != true) return false
        hasCountries = releases.any { release ->
            val name = cleanReleaseTitle(release.match.title)?.let(parser::parse)
            name != null && subject.matcher.hasCountry(name)
        }
        return hasCountries
    }

    /**
     * What the names and the ids of the sites say together. Movies are told apart by them, while sites also use the id of an
     * episode for its show.
     */
    private fun SearchedTitle.matchTitle(
        name: ReleaseName,
        locations: List<LocatedRelease>,
    ): TitleMatch {
        val byName = matcher.match(name)
        val byIds = locations.mapNotNull { it.match.findIdMatch(searchNames) }
        return when {
            byName == TitleMatch.OTHER_TITLE || byName == TitleMatch.OTHER_YEAR -> byName

            false in byIds -> if (wanted.isShow) TitleMatch.UNCERTAIN else TitleMatch.OTHER_TITLE

            true in byIds -> TitleMatch.EXACT

            (hasCountries || hasNamesake) && name.year == null && !matcher.hasCountry(name) -> TitleMatch.UNCERTAIN

            // Movies with the same title are common, and nobody looks at the release before it's downloaded.
            byName == TitleMatch.EXACT && !wanted.isShow && !isOfPerson && !hasSameYear(name) -> TitleMatch.UNCERTAIN

            else -> byName
        }
    }

    private val isOfPerson: Boolean get() = state.chosenBy == ChosenBy.PERSON

    /** Another year can also mean another movie, which must never replace a file. */
    private fun SearchedTitle.hasSameYear(name: ReleaseName): Boolean =
        name.year != null && (name.year == searchNames.year || (files.isEmpty() && name.year in searchNames.otherYears))

    /** How the policy likes a download from there. */
    private enum class SiteFit { WANTED, UNSURE, REFUSED }

    private fun QualityProfile.scoreSite(location: LocatedRelease): PolicyScore? {
        val name = cleanReleaseTitle(location.match.title)?.let(parser::parse) ?: return null
        val offer = ReleaseOffer(location.protocol, location.providerId.value, location.providerName)
        return scoreOffer(PreferenceSubject(name, downloadFactor = location.match.downloadFactor, source = offer))
    }

    /**
     * The first one is downloaded, and the next ones only when that isn't possible. Without a person, that can't be one that the policy
     * likes less than the first.
     */
    private fun sortSites(locations: List<LocatedRelease>): List<LocatedRelease> {
        val byRules =
            compareBy<LocatedRelease>({ it.rules.needsThanks }, { it.rules.priority }).thenByDescending { it.match.seeders ?: 0 }
        val profile = subject?.profile?.takeIf { locations.size > 1 }
        val scores = locations.associateWith { profile?.scoreSite(it) }
        val fits = scores.mapValues { (_, score) ->
            when {
                score == null -> SiteFit.WANTED
                score.parts.any { it.isRefused } -> SiteFit.REFUSED
                score.parts.any { it.isUnsure } -> SiteFit.UNSURE
                else -> SiteFit.WANTED
            }
        }
        return locations
            .filter { isOfPerson || fits[it] == fits.values.min() }
            .sortedWith(
                compareBy<LocatedRelease>({ fits[it] }, { it.rules.needsThanks }, { -(scores[it]?.points ?: 0) }).then(byRules),
            )
    }

    /** @param locations of the same release, at least one. */
    fun judge(locations: List<LocatedRelease>): SearchedRelease {
        val sorted = sortSites(locations)
        val first = sorted.first()
        val title = cleanReleaseTitle(first.match.title) ?: UNNAMED_RELEASE
        val name = parser.parse(title)
        // The same torrent can have a harmless name on another site.
        val names = locations.map { cleanReleaseTitle(it.match.title) ?: UNNAMED_RELEASE }.distinct()
        val blockings = names.mapNotNull { blocked[first.protocol].orEmpty().findBlocking(first.match.infoHash, it) }
        val blocking = blockings.find { it.isDangerous } ?: blockings.firstOrNull()
        if (subject == null) {
            val refusals = listOfNotNull(
                blocking?.let { Refusal(if (it.isDangerous) RefusalReason.DANGEROUS_FILE else RefusalReason.BLOCKED) },
                Refusal(RefusalReason.NO_CLIENT, expected = first.protocol.name).takeIf { first.protocol !in state.protocols },
            )
            return SearchedRelease(
                first.key,
                sorted,
                name,
                refusals,
                languages = name?.findLanguages(null).orEmpty(),
                labels = name?.let { describe(PreferenceSubject(it, multiLanguages = first.rules.multiLanguages)) }.orEmpty(),
            )
        }
        val episodes = name?.let { subject.findEpisodes(it) }
        val isShow = subject.wanted.isShow
        val searched = subject.wanted.searchedItems
        val importedItems = subject.importedReleases[title.lowercase()].orEmpty()
        val downloadedItems = subject.earlierDownloads
            .filter { download -> locations.any { download.acquisition.isOf(it) } }
            .flatMap { it.items }
            .toSet()
        val candidate = ReleaseCandidate(
            providerId = first.providerId.value,
            releaseId = first.match.id,
            protocol = first.protocol,
            name = name,
            identity = name?.let { ReleaseIdentity(subject.matchTitle(it, locations), episodes) },
            sizeBytes = first.match.sizeBytes ?: sorted.firstNotNullOfOrNull { it.match.sizeBytes },
            publishedAt = first.match.publishedAt ?: sorted.firstNotNullOfOrNull { it.match.publishedAt },
            grabs = sorted.mapNotNull { it.match.grabs }.maxOrNull(),
            seeders = sorted.mapNotNull { it.match.seeders }.maxOrNull(),
            infoHash = first.match.infoHash,
            downloadFactor = first.match.downloadFactor,
            // Paused sites aren't asked, and one that was paused since says so when the release is loaded.
            provider = first.rules.copy(isPaused = false),
            isBlocked = blocking != null && !blocking.isDangerous,
            isImported = !isShow && importedItems.isNotEmpty(),
            wasDownloaded = !isShow && downloadedItems.isNotEmpty(),
            importedItems = if (isShow) importedItems else emptySet(),
            downloadedItems = if (isShow) downloadedItems else emptySet(),
            hasDangerousFile = blocking?.isDangerous == true || locations.any { isNameOfProgram(it.match.title) },
            providerName = first.providerName,
        )
        val decision = ReleaseRules.decide(
            candidate,
            subject.wanted,
            subject.profile,
            state.copy(freeDownloadBytes = freeBytes[first.protocol]),
        )
        val brought = (decision.items - decision.skippedItems).takeIf { items -> items.any { it in searched } } ?: searched
        val questions = if (isOfPerson) subject.findQuestions(decision, brought) else emptyList()
        // A pack doesn't have those reasons, and there can be a second file next to that of the version.
        val notices = questions.filterNot { it.isKept || it.isAgreed }.flatMap { it.notices }
        return SearchedRelease(
            key = first.key,
            locations = sorted,
            name = name,
            refusals = (decision.refusals + notices).distinctBy { if (it.isNotice) it.reason else it },
            decision = decision,
            episodeChoices = (episodes as? EpisodeMatch.Uncertain)?.possible.orEmpty(),
            broughtItems = brought,
            replacesFiles = subject.replacesFiles(brought),
            languages = name?.findLanguages(subject.wanted.originalLanguage).orEmpty(),
            questionedFiles = questions,
            labels = name
                ?.let {
                    val facts = PreferenceSubject(
                        release = it,
                        originalLanguage = subject.wanted.originalLanguage,
                        multiLanguages = first.rules.multiLanguages,
                    )
                    describe(facts, subject.profile.serverLanguage)
                }.orEmpty(),
        )
    }

    /** All files that the release could replace and that the server would keep. */
    private fun SearchedTitle.findQuestions(
        decision: ReleaseDecision,
        brought: Set<MetadataId>,
    ): List<QuestionedFile> {
        if (keepsOthers) return emptyList()
        val name = decision.candidate.name
        val offered = decision.items + brought
        val replacement = name?.let { Replacement(it, decision.tier, decision.points, offered, decision.score) }
        return files.filter { it.isCoveredBy(offered) }.mapNotNull { file ->
            val reasons = when {
                replacement != null -> file.refusalsFor(replacement, profile, state.now).filter { it.isNotice }
                file.isBound -> emptyList()
                else -> listOf(Refusal(RefusalReason.FILE_NOT_BOUND))
            }
            val notices = reasons + listOfNotNull(Refusal(RefusalReason.FILE_KEPT).takeIf { isKept(file) })
            // Nobody can compare a release without a readable name.
            if (notices.isEmpty() && replacement != null) return@mapNotNull null
            QuestionedFile(file, notices, isKept = !file.isCoveredBy(brought), isAgreed = file.id in state.agreedFiles)
        }
    }

    /** The best one first. Without a title, the one with the most seeders or the newest. */
    fun sort(releases: Collection<SearchedRelease>): List<SearchedRelease> =
        if (ranking == null) {
            releases.sortedWith(
                compareByDescending<SearchedRelease> { release -> release.locations.maxOf { it.match.seeders ?: 0 } }
                    .thenByDescending {
                        it.locations
                            .first()
                            .match.publishedAt
                    }.thenBy { it.key },
            )
        } else {
            ranking.sort(releases) { it.decision!! }
        }

    private fun SearchedTitle.findEpisodes(name: ReleaseName): EpisodeMatch? {
        val match = numbers?.match(name, matcher.findSeason(name)) ?: return null
        val chosen = (match as? EpisodeMatch.Uncertain)?.possible?.find { it.orderId == chosenOrder } ?: return match
        val seasons = title.episodes.filter { it.id in chosen.episodes }.map { it.season }
        return EpisodeMatch.Certain(chosen.episodes, seasonCount = seasons.distinct().size.coerceAtLeast(1))
    }

    private val BlockedReleaseRow.isDangerous: Boolean get() = reason == AcquisitionReason.DANGEROUS_FILE
}

/** Like the rules, a name that says nothing stands for the [original] language. */
private fun ReleaseName.findLanguages(original: String?): List<String> {
    val isOriginal = languages.hasOriginal || (!languages.isStated && ReleasePart.LANGUAGES !in unclear)
    val stated = languages.audio.sorted() + listOfNotNull(FoundRelease.MANY_LANGUAGES.takeIf { languages.hasSeveral })
    return (listOfNotNull(original.takeIf { isOriginal }) + stated).distinct()
}

/** Whether it was the same release. Other sites can have it with another hash. */
private fun AcquisitionRow.isOf(release: LocatedRelease): Boolean {
    val match = release.match
    val title = cleanReleaseTitle(match.title)
    return (infoHash != null && infoHash.equals(match.infoHash, ignoreCase = true)) ||
        (providerId == release.providerId && releaseKey == match.id) ||
        (releaseTitle != UNNAMED_RELEASE && releaseTitle.equals(title, ignoreCase = true))
}

/** The same for a torrent on every site. */
internal val LocatedRelease.key: String get() = match.infoHash?.lowercase() ?: "$providerId-${match.id}"

/** Puts the results of all sites together. */
internal fun Collection<LocatedRelease>.merge(): Map<String, List<LocatedRelease>> = GroupedReleases().also { it.addAll(this) }.results()

/**
 * Results with the same hash are one release, whenever they come. Each account is a source of its own with its own rules, also when
 * several have the same site.
 */
internal class GroupedReleases {
    private val groups = TorrentGroups()
    private val locations = IdentityHashMap<TorrentDescription, LocatedRelease>()

    fun addAll(found: Collection<LocatedRelease>) = found.forEach(::add)

    private fun add(location: LocatedRelease) {
        val match = location.match
        val torrent = TorrentDescription(location.providerId.value, match.title) {
            id = match.id
            hash = match.infoHash
            protocol = if (location.protocol == DownloadProtocol.USENET) Protocol.USENET else Protocol.TORRENT
        }
        locations[torrent] = location
        groups.add(torrent)
    }

    fun results(): Map<String, List<LocatedRelease>> =
        groups.results().associate { group ->
            val sources = group.map(locations::getValue)
            sources.first().key to sources
        }
}
