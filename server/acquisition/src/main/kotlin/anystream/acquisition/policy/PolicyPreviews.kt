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
package anystream.acquisition.policy

import anystream.acquisition.decision.PreferenceSubject
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.ReleaseOffer
import anystream.acquisition.decision.describe
import anystream.acquisition.decision.includedProfiles
import anystream.acquisition.decision.score
import anystream.acquisition.decision.toLanguage
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.wanted.SeasonGroups
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.SeenReleaseDao
import anystream.db.TitleSearchDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RequestPurpose
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewTitle
import anystream.models.api.ReleasePolicy
import anystream.models.api.ScoredRelease
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Duration

private const val TITLES_SHOWN = 20

/** More of them would need more pages of a list that nobody reads. */
private const val RELEASES_SHOWN = 30

/** Several can be about the same title. */
private const val SEARCHES_READ = 200

private const val BYTES_PER_MB = 1_000_000.0
private const val BYTES_PER_GB = 1_000_000_000.0

/** For which kind of titles a policy is tried. */
enum class PreviewKind {
    MOVIES,

    /** Without anime. */
    SHOWS,
    ANIME,
    ALL_SHOWS,
}

private val ALL_KINDS = setOf(PreviewKind.MOVIES, PreviewKind.ALL_SHOWS)

/** Shows what a policy would pick, from releases that the server has found before. Asks no site and stores nothing. */
@SingleIn(ServerScope::class)
@Inject
class PolicyPreviews(
    private val seenDao: SeenReleaseDao,
    private val metadataDao: MetadataDao,
    private val searchDao: TitleSearchDao,
    private val profileDao: QualityProfileDao,
    private val providers: ReleaseProviders,
    private val wantedDao: WantedTitleDao,
    private val seasonGroups: SeasonGroups,
    private val clock: Clock,
) {
    private class Candidate(
        val name: String,
        val subject: PreferenceSubject,
    )

    /**
     * @param itemId a movie or episode, null for made-up releases. The same when nothing was found for it, or when the user can't see it.
     */
    suspend fun find(
        policy: ReleasePolicy,
        itemId: MetadataId?,
        kind: PreviewKind,
        access: ContentAccess,
    ): PolicyPreview {
        val profile = createProfile(policy)
        val titles = findTitles(kind, access)
        val item = itemId?.let { metadataDao.find(it, access) }
        val found = item?.let { findCandidates(it, profile, access) }.orEmpty()
        return PolicyPreview(
            title = item?.takeIf { found.isNotEmpty() }?.let { describe(it) },
            titles = titles,
            releases = profile.rate(found.ifEmpty { findExamples(kind, profile) }),
        )
    }

    private suspend fun createProfile(policy: ReleasePolicy): QualityProfile {
        val base = includedProfiles.first()
        return base.copy(serverLanguage = profileDao.findServerLanguage() ?: base.serverLanguage).withPolicy(policy, savedAt = null)
    }

    /** Movies or episodes with releases, the ones that were searched last first. */
    suspend fun findTitles(
        kind: PreviewKind,
        access: ContentAccess,
    ): List<PolicyPreviewTitle> {
        val searches = seenDao.findSearches(if (kind == PreviewKind.MOVIES) MediaType.MOVIE else MediaType.TV_SHOW, SEARCHES_READ)
        val anime = searchDao.findAnimeStates(searches.map { it.metadataId }).filterValues { it.isAnime }.keys
        return searches
            .filter { kind in ALL_KINDS || (it.metadataId in anime) == (kind == PreviewKind.ANIME) }
            // One of each show, so that there is more to choose from.
            .distinctBy { it.metadataId }
            .mapNotNull { it.itemIds.firstOrNull() }
            .asFlow()
            .mapNotNull { metadataDao.find(it, access) }
            .take(TITLES_SHOWN)
            .map { describe(it) }
            .toList()
    }

    /** Like "Winter Bakery · Season 2, episode 5". */
    private suspend fun describe(item: Metadata): PolicyPreviewTitle {
        if (item.mediaType != MediaType.TV_EPISODE) return PolicyPreviewTitle(item.id, item.title.orEmpty())
        val show = item.rootId?.let { metadataDao.find(it) }?.title
        val season = item.parentIndex
        val place = listOfNotNull(season?.let { "Season $it" }, item.index?.let { "episode $it" })
            .joinToString()
            .replaceFirstChar(Char::titlecaseChar)
        return PolicyPreviewTitle(item.id, listOfNotNull(show, place.ifEmpty { item.title }).joinToString(" · "))
    }

    /**
     * Whose releases the season has with the tried policy. It can be another one in each version, and then the first one is as good as
     * any.
     */
    private suspend fun findFollowedGroup(
        episode: Metadata,
        profile: QualityProfile,
        access: ContentAccess,
    ): String? {
        val versions = episode.rootId
            ?.let { wantedDao.find(it, access) }
            ?.versions
            .orEmpty()
        return versions.firstNotNullOfOrNull { seasonGroups.find(it, profile)?.find(episode.parentIndex)?.name }
    }

    private suspend fun findCandidates(
        item: Metadata,
        profile: QualityProfile,
        access: ContentAccess,
    ): List<Candidate> {
        val isShow = item.mediaType == MediaType.TV_EPISODE
        val titleId = if (isShow) item.rootId ?: return emptyList() else item.id
        val searches = seenDao.findSearchesOf(titleId).filter { item.id in it.itemIds }.associateBy { it.id }
        if (searches.isEmpty()) return emptyList()
        val sites = providers.findEnabled(RequestPurpose.PLANNED).associateBy { it.id }
        // Also of those that are off.
        val names = providers.findNames()
        val language = toLanguage(searchDao.findInfo(titleId)?.originalLanguage)
        val runtimes = metadataDao
            .findAllByIds(searches.values.flatMap { it.itemIds }.distinct())
            .associate { it.id to it.runtime }
        val followedGroup = if (isShow) findFollowedGroup(item, profile, access) else null
        val parser = ReleaseParser(clock)
        // The same release can be better at another site. Only the best one is shown.
        val rows = seenDao
            .findResults(searches.keys)
            .distinctBy { Triple(it.releaseTitle.lowercase(), it.providerId, it.downloadFactor) }
            .groupBy { it.releaseTitle.lowercase() }
        return rows.values
            .take(RELEASES_SHOWN)
            .flatten()
            .mapNotNull { row ->
                val site = sites[row.providerId]
                // A season has the length of all its episodes.
                val lengths = searches.getValue(row.searchId).itemIds.map { runtimes[it] }
                Candidate(
                    name = row.releaseTitle,
                    subject = PreferenceSubject(
                        release = parser.parse(row.releaseTitle) ?: return@mapNotNull null,
                        sizeBytes = row.sizeBytes,
                        downloadFactor = row.downloadFactor,
                        originalLanguage = language,
                        multiLanguages = site?.rules?.multiLanguages.orEmpty(),
                        runtime = lengths.filterNotNull().takeIf { it.size == lengths.size }?.fold(Duration.ZERO, Duration::plus),
                        source = ReleaseOffer(row.protocol, row.providerId.value, names[row.providerId]),
                        isShow = isShow,
                        followedGroup = followedGroup,
                    ),
                )
            }
    }

    private fun findExamples(
        kind: PreviewKind,
        profile: QualityProfile,
    ): List<Candidate> {
        val example = when (kind) {
            PreviewKind.MOVIES -> findExample(isForShows = false, profile.serverLanguage)
            PreviewKind.SHOWS, PreviewKind.ALL_SHOWS -> findExample(isForShows = true, profile.serverLanguage)
            PreviewKind.ANIME -> ANIME_EXAMPLE
        }
        val parser = ReleaseParser(clock)
        return example.releases.mapNotNull { release ->
            Candidate(
                name = release.name,
                subject = PreferenceSubject(
                    release = parser.parse(release.name) ?: return@mapNotNull null,
                    sizeBytes = release.sizeBytes,
                    originalLanguage = example.language,
                    // What most of them stand for.
                    multiLanguages = setOf(example.language, profile.serverLanguage),
                    runtime = example.runtime,
                    isShow = example.isShow,
                    followedGroup = example.followedGroup,
                ),
            )
        }
    }

    /** The best one first, and what is refused at the end. */
    private fun QualityProfile.rate(candidates: List<Candidate>): List<ScoredRelease> =
        candidates
            .mapNotNull { candidate -> score(candidate.subject)?.let { candidate to it } }
            .sortedWith(
                compareBy(
                    { (_, score) -> score.refused != null },
                    { (_, score) -> score.hasOnlyForeignSubtitles },
                    { (_, score) -> -score.points },
                ),
            ).distinctBy { (candidate, _) -> candidate.name.lowercase() }
            .map { (candidate, score) ->
                val subject = candidate.subject
                ScoredRelease(
                    title = candidate.name,
                    labels = describe(subject, serverLanguage) + listOfNotNull(subject.sizeBytes?.let(::formatSize)),
                    score = score.toModel(),
                    group = subject.release.group,
                )
            }
}

/** Like "1.9 GB". */
private fun formatSize(bytes: Long): String =
    if (bytes < BYTES_PER_GB / 2) {
        "%.0f MB".format(Locale.ROOT, bytes / BYTES_PER_MB)
    } else {
        "%.1f GB".format(Locale.ROOT, bytes / BYTES_PER_GB)
    }
