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
import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseIdentity
import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.TitleMatch
import anystream.models.DownloadProtocol
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RefusalReason
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

internal const val GB = 1_000_000_000L
internal val now = Instant.parse("2026-12-27T12:00:00Z")
internal val web1080 = Quality(Resolution.P1080, ReleaseSource.WEB_DL)
internal val web720 = Quality(Resolution.P720, ReleaseSource.WEB_DL)
internal val tv1080 = Quality(Resolution.P1080, ReleaseSource.TV)
internal val dvd = Quality(source = ReleaseSource.DVD)
internal val english = ReleaseLanguages(audio = setOf("eng"))

/** 1080p, also 720p, until there is a file in 1080p. */
internal val profile = includedProfiles.first { it.isDefault }

internal val movieId = MetadataId("movie")
internal val season1 = MetadataId("season1")

internal fun episodeId(number: Int) = MetadataId("episode$number")

internal val movieItem = WantedItemState(
    id = movieId,
    isMonitored = true,
    isAvailable = true,
    availableAt = now - 30.days,
    homeAt = now - 30.days,
    runtime = 100.minutes,
)
internal val wantedMovie = WantedRelease(listOf(movieItem), setOf(movieId), isShow = false, originalLanguage = "eng")
internal val state = DecisionState(
    now = now,
    protocols = DownloadProtocol.entries.toSet(),
    freeDownloadBytes = 1_000 * GB,
    freeLibraryBytes = 1_000 * GB,
)

internal fun episode(
    number: Int,
    file: PresentFile? = null,
) = WantedItemState(
    id = episodeId(number),
    seasonId = season1,
    isMonitored = true,
    isAvailable = true,
    availableAt = now - 60.days,
    runtime = 50.minutes,
    file = file,
)

/** By default, all episodes are searched. */
internal fun wantedShow(
    vararg episodes: WantedItemState,
    searched: Set<MetadataId> = episodes.map { it.id }.toSet(),
) = WantedRelease(episodes.toList(), searched, isShow = true, originalLanguage = "eng")

internal val movieName = ReleaseName(
    name = "Alien.1979.1080p.WEB-DL.x264-GROUP",
    titles = listOf("Alien"),
    year = 1979,
    quality = web1080,
    group = "GROUP",
)

internal fun movieRelease(name: ReleaseName? = movieName) =
    ReleaseCandidate(
        providerId = "provider",
        releaseId = "release",
        protocol = DownloadProtocol.TORRENT,
        name = name,
        identity = ReleaseIdentity(TitleMatch.EXACT),
        sizeBytes = 5 * GB,
        publishedAt = now - 10.days,
        seeders = 20,
    )

/** One file with all [numbers]. */
internal fun episodeRelease(
    vararg numbers: Int,
    quality: Quality = web1080,
) = movieRelease(
    ReleaseName(
        name = "Dark.S01",
        titles = listOf("Dark"),
        quality = quality,
        episodes = ReleaseEpisodes.Numbers(1, numbers.toList()),
        group = "GROUP",
    ),
).copy(
    identity = ReleaseIdentity(TitleMatch.EXACT, EpisodeMatch.Certain(numbers.map(::episodeId))),
    sizeBytes = numbers.size * 2 * GB,
)

/** A season with one file for each of the [numbers]. */
internal fun seasonPack(
    numbers: IntRange,
    quality: Quality = web1080,
): ReleaseCandidate =
    episodeRelease(*numbers.toList().toIntArray(), quality = quality).run {
        copy(name = name!!.copy(episodes = ReleaseEpisodes.Seasons(listOf(1))))
    }

internal fun presentFile(
    items: Set<MetadataId> = setOf(movieId),
    quality: Quality = web720,
    tier: Int? = profile.tierOf(quality),
    points: Int? = 0,
) = PresentFile(
    id = MediaLinkId("file-" + items.joinToString("-")),
    items = items,
    isBound = true,
    release = ReleaseName(name = "present", quality = quality, group = "GROUP"),
    tier = tier,
    points = points,
    importedAt = now - 5.days,
)

internal fun episodeFile(
    vararg numbers: Int,
    quality: Quality = web720,
) = presentFile(numbers.map(::episodeId).toSet(), quality)

internal fun WantedRelease.withFile(file: PresentFile?): WantedRelease = copy(items = items.map { it.copy(file = file) })

internal fun decide(
    candidate: ReleaseCandidate = movieRelease(),
    wanted: WantedRelease = wantedMovie,
    profile: QualityProfile = anystream.acquisition.decision.profile,
    state: DecisionState = anystream.acquisition.decision.state,
): ReleaseDecision = ReleaseRules.decide(candidate, wanted, profile, state)

internal val ReleaseDecision.reasons: List<RefusalReason?> get() = refusals.map { it.reason }
