/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.components.media

import anystream.models.*
import anystream.models.api.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.roundToInt
import kotlin.time.Duration

internal class MediaDetails(
    val response: MediaLookupResponse,
) {
    val item = when (response) {
        is MovieResponse -> response.toMediaItem()
        is TvShowResponse -> response.toMediaItem()
        is SeasonResponse -> response.toMediaItem()
        is EpisodeResponse -> response.toMediaItem()
    }
    val title = when (response) {
        is EpisodeResponse -> response.episode.name
        is SeasonResponse -> response.season.label
        else -> item.contentTitle
    }
    val libraryId = when (response) {
        is MovieResponse -> response.libraryId
        is TvShowResponse -> response.libraryId
        else -> null
    }
    val rootId = item.rootMetadataId ?: item.mediaId
    val posterId = if (response is EpisodeResponse) response.show.id else item.mediaId
    val tagline = when (response) {
        is MovieResponse -> response.movie.tagline
        is TvShowResponse -> response.tvShow.tagline
        else -> null
    }?.takeIf(String::isNotBlank)
    val playable = response.mediaLinks.firstOrNull { it.id == item.playbackState?.mediaLinkId && it.canPlay() }
        ?: response.mediaLinks.firstOrNull { it.canPlay() }
    val runtime = item.runtime?.takeIf { it > Duration.ZERO }
        ?: response.streamEncodings[playable?.id]?.firstOrNull { it.type == StreamEncodingType.VIDEO }?.duration
    val rating =
        item.contentRating ?: (response as? EpisodeResponse)?.show?.contentRating ?: (response as? SeasonResponse)?.show?.contentRating
    val extras = when (response) {
        is MovieResponse -> response.extras
        is TvShowResponse -> response.extras
        else -> MediaExtras()
    }
    val orderSources = when (response) {
        is TvShowResponse -> response.orderSources
        is SeasonResponse -> response.orderSources
        else -> emptyList()
    }
    val bonusFiles = when (response) {
        is MovieResponse -> response.bonusFiles
        is TvShowResponse -> response.bonusFiles
        else -> emptyList()
    }
    val originalTitle = extras.originalTitle?.takeUnless { it.isBlank() || it.equals(title, ignoreCase = true) }
    val overview = item.overview.ifBlank { (response as? SeasonResponse)?.show?.overview.orEmpty() }
    val ratings = extras.ratings.filter { it.value > 0 }.ifEmpty {
        // Older servers only send this one, in percent.
        val percent = item.tmdbRating ?: (response as? EpisodeResponse)?.episode?.tmdbRating
        listOfNotNull(percent?.takeIf { it > 0 }?.let { Rating("tmdb", it / 10.0) })
    }
    val facts = listOfNotNull(
        item.releaseDate
            ?.toLocalDateTime(TimeZone.UTC)
            ?.year
            ?.toString(),
        when (response) {
            is TvShowResponse -> count(response.seasons.count { it.seasonNumber > 0 }, "season")
            is SeasonResponse -> count(response.episodes.size, "episode")
            else -> runtime?.asFriendlyString()
        }?.takeIf(String::isNotBlank),
        extras.showStatus?.label,
    )

    /** Everyone once with all their parts and jobs, the cast first. */
    val people: List<Pair<Person, String>> =
        (item.cast.map { it.person to it.character } + item.crew.map { it.person to it.job.label })
            .groupBy({ it.first }, { it.second })
            .map { (person, parts) -> person to parts.filter(String::isNotBlank).distinct().joinToString() }

    /** The page of the title on the site of [rating]. */
    fun ratingUrl(rating: Rating): String? {
        val (imdbId, tmdbPath) = when (response) {
            is MovieResponse -> response.movie.imdbId to "movie/${response.movie.tmdbId}".takeIf { response.movie.tmdbId > 0 }
            is TvShowResponse -> null to "tv/${response.tvShow.tmdbId}".takeIf { response.tvShow.tmdbId > 0 }
            else -> return null
        }
        return when (rating.source) {
            "imdb" -> imdbId?.takeIf(String::isNotBlank)?.let { "https://www.imdb.com/title/$it" }
            "tmdb" -> tmdbPath?.let { "https://www.themoviedb.org/$it" }
            else -> null
        }
    }
}

internal fun count(
    count: Int,
    noun: String,
): String = if (count == 1) "1 $noun" else "$count ${noun}s"

internal val ShowStatus.label: String
    get() = when (this) {
        ShowStatus.CONTINUING -> "Continuing"
        ShowStatus.ENDED -> "Ended"
        ShowStatus.UPCOMING -> "Upcoming"
    }

internal val CreditJob.label: String
    get() = name.lowercase().replaceFirstChar(Char::titlecaseChar)

internal val Rating.sourceName: String
    get() = when (source) {
        "imdb" -> "IMDb"
        "tmdb" -> "TMDB"
        "rottentomatoes" -> "Rotten Tomatoes"
        else -> source.replaceFirstChar(Char::titlecaseChar)
    }

/** The value like its site shows it: 7.8, 74 or 94%. */
internal fun Rating.text(): String =
    when (source) {
        "rottentomatoes" -> "${value.roundToInt()}%"
        "metacritic" -> value.roundToInt().toString()
        else -> value.asDynamic().toFixed(1).unsafeCast<String>()
    }

internal fun MediaLink.canPlay() = descriptor.isMediaFileLink() && (lifecycleState == null || lifecycleState == "READY")

internal fun List<StreamEncoding>.video() =
    firstOrNull { it.type == StreamEncodingType.VIDEO && it.default }
        ?: firstOrNull { it.type == StreamEncodingType.VIDEO }

/** The bars of wide movies are often cut off, so the height alone doesn't tell. */
internal fun StreamEncoding.quality(): String? {
    val height = height ?: return null
    val width = width ?: 0
    val resolution = when {
        width >= 3200 || height >= 1800 -> "4K"
        width >= 1600 || height >= 900 -> "1080p"
        width >= 1100 || height >= 650 -> "720p"
        else -> "${height}p"
    }
    return resolution + if (colorTransfer in setOf("smpte2084", "arib-std-b67")) " HDR" else ""
}

internal fun Long.fileSize(): String =
    when {
        this >= 1_000_000_000_000 -> "${(this / 100_000_000_000.0).toInt() / 10.0} TB"
        this >= 1_000_000_000 -> "${(this / 100_000_000.0).toInt() / 10.0} GB"
        this >= 1_000_000 -> "${(this / 100_000.0).toInt() / 10.0} MB"
        this >= 1_000 -> "${this / 1_000} KB"
        else -> "$this B"
    }

/** Tells the files of a title apart, like "4K HDR · HEVC · 24.1 GB". */
internal fun MediaLink.describeVersion(streams: List<StreamEncoding>): String =
    listOfNotNull(
        versionLabel,
        streams.video()?.quality(),
        streams.video()?.codecName?.uppercase(),
        sizeBytes?.fileSize(),
    ).joinToString(" · ").ifBlank { filename }

/** What the person does in most of the titles first, like "Acting, Director · 4 titles". */
internal fun PersonResponse.summary(): String {
    val roles = characters.filterValues { it.isNotEmpty() }.map { "Acting" } + jobs.values.flatten().map { it.label }
    val byCount = roles
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedByDescending { it.value }
        .joinToString { it.key }
    return listOf(byCount, count(movies.size + tvShows.size, "title")).filter(String::isNotBlank).joinToString(" · ")
}

/** Like "2019 · as Ava · Director". */
internal fun PersonResponse.part(
    id: MetadataId,
    year: String?,
): String {
    val characters = characters[id].orEmpty().filter(String::isNotBlank)
    val character = if (characters.isEmpty()) null else "as ${characters.joinToString(" / ")}"
    return (listOfNotNull(year, character) + jobs[id].orEmpty().map { it.label }.distinct()).joinToString(" · ")
}
