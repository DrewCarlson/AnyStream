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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.SeedingMinimum
import anystream.acquisition.decision.SeedingTarget
import anystream.acquisition.decision.toText
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.toModel
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.tracking.ChosenRelease
import anystream.models.AcquisitionId
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.PresentFileVersion
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.RequestPurpose
import anystream.models.api.AcquisitionProblem
import anystream.models.api.FoundRelease
import anystream.models.api.PresentFileInfo
import anystream.models.api.ReleaseEpisodeChoice
import anystream.models.api.ReleaseLocation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** For one release, with the time that the site wants between two requests. */
private val LOADING_TIME = 60.seconds

private val logger = LoggerFactory.getLogger("anystream.acquisition.search.FoundReleases")

internal sealed interface OpenedRelease {
    class Loaded(
        val source: DownloadSource,
        val site: EnabledReleaseProvider,
    ) : OpenedRelease

    class Failed(
        val problem: ProviderProblem,
    ) : OpenedRelease
}

/** Why a site is asked for something that is downloaded. */
internal fun findPurpose(
    chosenBy: ChosenBy,
    start: AcquisitionStart,
): RequestPurpose =
    when {
        chosenBy != ChosenBy.SERVER -> RequestPurpose.PERSON
        start == AcquisitionStart.FEED -> RequestPurpose.FEED
        else -> RequestPurpose.PLANNED
    }

/**
 * Adds a release from the first site that has it.
 *
 * Throws [AcquisitionProblem.RELEASE_NOT_LOADED] when none of them does, with the problem of the preferred one, which says the most.
 *
 * @param add can throw the same when the site gave something else.
 */
internal suspend fun <T> ReleaseProviders.load(
    release: SearchedRelease,
    purpose: RequestPurpose,
    add: suspend (LocatedRelease, OpenedRelease.Loaded) -> T,
): T {
    var problem: ProviderProblem? = null
    for (location in release.locations) {
        when (val opened = open(location, purpose)) {
            is OpenedRelease.Failed -> {
                problem = problem ?: opened.problem
            }

            is OpenedRelease.Loaded -> {
                try {
                    return add(location, opened)
                } catch (e: AcquisitionException) {
                    if (e.problem != AcquisitionProblem.RELEASE_NOT_LOADED) throw e
                    problem = problem ?: e.providerProblem
                } catch (e: DownloadClientException) {
                    if (e.problem != DownloadClientProblem.INVALID_SOURCE) throw e
                    problem = problem ?: ProviderProblem.UNEXPECTED_ANSWER
                }
            }
        }
    }
    throw AcquisitionException(AcquisitionProblem.RELEASE_NOT_LOADED, problem ?: ProviderProblem.NOT_FOUND)
}

/** Loads what a client needs from the site that the release was found on. */
internal suspend fun ReleaseProviders.open(
    location: LocatedRelease,
    purpose: RequestPurpose,
): OpenedRelease {
    // It was turned off meanwhile.
    val site = find(location.providerId, purpose) ?: return OpenedRelease.Failed(ProviderProblem.NOT_FOUND)
    return try {
        withTimeoutOrNull(LOADING_TIME) { site.provider.open(location.match) }
            ?.let { OpenedRelease.Loaded(it, site) }
            ?: OpenedRelease.Failed(ProviderProblem.TOO_SLOW)
    } catch (e: ReleaseProviderException) {
        OpenedRelease.Failed(e.problem.toModel())
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        // Without the message, which can have an address with a key.
        logger.warn("{} couldn't give a release: {}", site.provider.name, e::class.simpleName)
        OpenedRelease.Failed(ProviderProblem.UNEXPECTED_ANSWER)
    }
}

/** For the queue, from one of its [SearchedRelease.locations]. */
internal fun SearchedRelease.choose(
    location: LocatedRelease,
    site: EnabledReleaseProvider,
    start: AcquisitionStart,
    chosenBy: ChosenBy,
    seeds: Boolean?,
    searchId: ReleaseSearchId? = null,
    previousId: AcquisitionId? = null,
    presentFiles: List<PresentFileVersion>? = null,
    episodeOrder: String? = null,
    ignoresBlocking: Boolean = false,
): ChosenRelease =
    ChosenRelease(
        providerId = location.providerId,
        providerName = location.providerName,
        key = location.match.id,
        title = location.match.title,
        start = start,
        chosenBy = chosenBy,
        infoHash = location.match.infoHash,
        detailsUrl = location.match.detailsUrl,
        sizeBytes = location.match.sizeBytes,
        publishedAt = location.match.publishedAt,
        tier = decision?.tier,
        points = decision?.points,
        seedingTarget = site.findSeedingTarget(name),
        seedingMinimum = SeedingMinimum(location.match.minimumRatio, location.match.minimumSeedMinutes?.minutes),
        seeds = seeds,
        searchId = searchId,
        previousId = previousId,
        presentFiles = presentFiles,
        episodeOrder = episodeOrder,
        ignoresBlocking = ignoresBlocking,
    )

private fun EnabledReleaseProvider.findSeedingTarget(name: ReleaseName?): SeedingTarget? {
    val isSeason = name?.episodes is ReleaseEpisodes.Seasons || name?.episodes is ReleaseEpisodes.CompleteSeries
    return if (isSeason) packSeedingTarget ?: seedingTarget else seedingTarget
}

/** Has no link, which could have a key. */
internal fun SearchedRelease.toModel(): FoundRelease {
    val match = locations.first().match
    val needsToKeepOthers = finalRefusals.isNotEmpty() && finalRefusals.all { it.reason == RefusalReason.FILE_HAS_MORE_EPISODES }
    return FoundRelease(
        id = key,
        title = match.title,
        protocol = locations.first().protocol,
        locations = locations.map {
            ReleaseLocation(it.providerId, it.providerName, it.match.detailsUrl, it.match.seeders, it.match.leechers)
        },
        category = locations.firstNotNullOfOrNull { it.match.category }?.toSearch(),
        sizeBytes = decision?.candidate?.sizeBytes ?: locations.firstNotNullOfOrNull { it.match.sizeBytes },
        publishedAt = decision?.candidate?.publishedAt ?: locations.firstNotNullOfOrNull { it.match.publishedAt },
        seeders = locations.mapNotNull { it.match.seeders }.maxOrNull(),
        leechers = locations.mapNotNull { it.match.leechers }.maxOrNull(),
        grabs = locations.mapNotNull { it.match.grabs }.maxOrNull(),
        quality = name?.quality?.toText(),
        languages = languages,
        points = decision?.points,
        items = decision?.items.orEmpty().toList(),
        episodeChoices = episodeChoices.map { ReleaseEpisodeChoice(it.orderId, it.episodes) },
        refusals = refusals,
        canDownload = finalRefusals.isEmpty() || needsToKeepOthers,
        needsToKeepOthers = needsToKeepOthers,
        replacesFiles = !needsToKeepOthers && replacesFiles,
        filesToConfirm = if (needsToKeepOthers) emptyList() else replacedByChoice.map { it.file.id },
        keptFiles = if (needsToKeepOthers) emptyList() else questionedFiles.filter { it.isKept }.map { it.file.id },
    )
}

/** What a person is asked about, each file once. */
internal fun Collection<SearchedRelease>.findQuestionedFiles(): List<PresentFileInfo> =
    flatMap { release -> release.questionedFiles.map { it.file } }
        .distinctBy { it.id }
        .map { PresentFileInfo(it.id, it.name, isOwn = !it.isBound, it.sizeBytes, it.modifiedAt) }
        .sortedBy { it.name }
