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
package anystream.presentation.media

import androidx.compose.runtime.Immutable
import anystream.models.AverageRating
import anystream.models.BonusFile
import anystream.models.CastCredit
import anystream.models.CreditJob
import anystream.models.CrewCredit
import anystream.models.HDR_TRANSFERS
import anystream.models.MediaExtras
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.ShowStatus
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.TvShow
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.asFriendlyString
import anystream.models.audioFormatLabel
import anystream.models.filename
import anystream.models.languageName
import anystream.presentation.newepisodes.toNextEpisodeLabel
import anystream.presentation.newepisodes.toUpcomingDay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

/** What the details of a title show, ready to be displayed. */
data class MediaDetailsModel(
    val mediaId: MetadataId,
    val mediaType: MediaType,
    /** The name of the show for its seasons and episodes. */
    val title: String,
    /** Like "Season 2", null for movies and shows. */
    val seasonTitle: String? = null,
    /** Like "Episode 5", null for everything else. */
    val episodeLabel: String? = null,
    val episodeTitle: String? = null,
    /** The parents, null when this is one itself. */
    val showId: MetadataId? = null,
    val seasonId: MetadataId? = null,
    val tagline: String? = null,
    val overview: String = "",
    /** Year, runtime, age rating and the like. */
    val facts: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val ratings: List<RatingModel> = emptyList(),
    /** Of all users of the server. */
    val averageRating: AverageRating? = null,
    /** Like "Airs tomorrow", null for what is already out. */
    val upcoming: String? = null,
    /** Whether there is a picture of the name, never for seasons and episodes. */
    val hasLogo: Boolean = false,
    val trailerUrl: String? = null,
    /** Like "Directed by …". */
    val credits: List<String> = emptyList(),
    val people: List<PersonModel> = emptyList(),
    val collection: TitleListModel? = null,
    val related: TitleListModel? = null,
    /** Less important facts with their label. */
    val information: List<Pair<String, String>> = emptyList(),
    /** What can be played, only for movies and episodes. */
    val files: List<FileModel> = emptyList(),
    /** Trailers and the like in the library, only for movies and shows. */
    val bonusFiles: List<BonusFile> = emptyList(),
) {
    /** What the page itself is about, without its parents. */
    val name: String get() = episodeTitle ?: seasonTitle ?: title
}

data class RatingModel(
    val source: String,
    val value: String,
) {
    val isTmdb: Boolean get() = source == TMDB
}

@Immutable
data class PersonModel(
    val person: Person,
    /** The characters and jobs, empty when unknown. */
    val role: String,
)

data class TitleListModel(
    val name: String,
    val titles: List<TitleModel>,
)

data class TitleModel(
    val id: MetadataId,
    val name: String,
    val year: String?,
)

data class FileModel(
    val id: MediaLinkId,
    val name: String,
    /** What tells it apart from other files, like "4K HDR · HEVC · 12.4 GB", empty when nothing is known. */
    val summary: String,
    val video: List<TrackModel>,
    val audio: List<TrackModel>,
    val subtitles: List<TrackModel>,
    /** Like "Director's Cut", null when the name of the file doesn't tell. */
    val edition: String? = null,
    /** Like "4K HDR", null when it isn't known. */
    val resolution: String? = null,
    /** What is good about the picture and sound, like "4K", "HDR" and "5.1". */
    val badges: List<String> = emptyList(),
) {
    val label: String get() = summary.ifEmpty { name }

    /** Also tells files of different editions apart. */
    val fullLabel: String get() = listOfNotNull(edition, label).joinToString(" · ")
}

@Immutable
data class TrackModel(
    /** The language, or the resolution of a video. */
    val name: String,
    /** Like "Default · Dolby TrueHD 7.1", empty when nothing else is known. */
    val details: String = "",
)

/** How many tracks of one kind are shown before the others are asked for. */
const val SHOWN_TRACKS = 4

/** The first ones, or all when only one more would be left out. */
fun List<TrackModel>.firstTracks(): List<TrackModel> = if (size <= SHOWN_TRACKS + 1) this else take(SHOWN_TRACKS)

/** What files are called whose edition isn't known, next to others. */
const val STANDARD_EDITION = "Standard"

/** The label of a bonus file below its title, like "Interview · 12 min". */
val BonusFile.summary: String
    get() = listOfNotNull(
        type?.label?.takeUnless { it == title },
        runtime?.let { it.asFriendlyString().ifBlank { "Less than a minute" } },
    ).joinToString(" · ")

private const val TMDB = "TMDB"

/** @param today where the user is. */
fun MediaLookupResponse.toDetails(
    today: LocalDate = Clock.System
        .now()
        .toLocalDateTime(TimeZoneContext.System.currentTimeZone())
        .date,
): MediaDetailsModel =
    when (this) {
        is MovieResponse -> {
            MediaDetailsModel(
                mediaId = movie.id,
                mediaType = MediaType.MOVIE,
                title = movie.title,
                tagline = movie.tagline?.takeIf(String::isNotBlank),
                overview = movie.overview,
                upcoming = movie.releaseDate?.toUpcomingLabel("Comes out", today, isHere = playableFiles().isNotEmpty()),
                facts = facts(
                    movie.releaseYear,
                    movie.runtime.asFriendlyString().ifBlank { fileRuntime() },
                    movie.contentRating,
                ),
                genres = genres.map { it.name },
                ratings = extras.ratingModels(movie.tmdbRating),
                averageRating = averageRating,
                hasLogo = hasLogo,
                trailerUrl = extras.trailerUrl(),
                credits = listOfNotNull(crew.names("Directed by ", CreditJob.DIRECTOR)),
                people = people(cast, crew),
                collection = extras.collection?.let { collection ->
                    titleList(collection.name, collection.movies.filterNot { it.id == movie.id }.map(Movie::toTitle))
                },
                related = extras.relatedTitles(movie.id),
                information = information(
                    "Original title" to extras.originalTitle?.takeIf { it != movie.title },
                    "Release date" to movie.releaseDate?.toDateString(),
                    "Written by" to crew.names("", CreditJob.WRITER, CreditJob.SCREENPLAY),
                    "Studio" to companies.joinToString { it.name },
                ),
                files = files(),
                bonusFiles = bonusFiles,
            )
        }

        is TvShowResponse -> {
            val seasonCount = seasons.count { it.seasonNumber > 0 }
            MediaDetailsModel(
                mediaId = tvShow.id,
                mediaType = MediaType.TV_SHOW,
                title = tvShow.name,
                tagline = tvShow.tagline?.takeIf(String::isNotBlank),
                overview = tvShow.overview,
                upcoming = tvShow.firstAirDate?.toUpcomingLabel("Starts", today),
                facts = facts(
                    tvShow.releaseYear,
                    when (seasonCount) {
                        0 -> null
                        1 -> "1 season"
                        else -> "$seasonCount seasons"
                    },
                    tvShow.contentRating,
                    nextAirDate?.takeUnless { tvShow.firstAirDate.isUpcoming(today) }?.toNextEpisodeLabel(today),
                ),
                genres = genres.map { it.name },
                ratings = extras.ratingModels(tvShow.tmdbRating),
                averageRating = averageRating,
                hasLogo = hasLogo,
                trailerUrl = extras.trailerUrl(),
                credits = listOfNotNull(crew.names("Created by ", CreditJob.CREATOR)),
                people = people(cast, crew),
                related = extras.relatedTitles(tvShow.id),
                information = information(
                    "Original title" to extras.originalTitle?.takeIf { it != tvShow.name },
                    "Status" to when (extras.showStatus) {
                        ShowStatus.CONTINUING -> "Continuing"
                        ShowStatus.ENDED -> "Ended"
                        ShowStatus.UPCOMING -> "Upcoming"
                        null -> null
                    },
                    "First air date" to tvShow.firstAirDate?.toDateString(),
                    "Network" to extras.network,
                    "Studio" to companies.joinToString { it.name },
                    "Episode order" to orderSources.joinToString("\n") { it.credit },
                ),
                bonusFiles = bonusFiles,
            )
        }

        is SeasonResponse -> {
            MediaDetailsModel(
                mediaId = season.id,
                mediaType = MediaType.TV_SEASON,
                title = show.name,
                seasonTitle = season.name.ifBlank { "Season ${season.seasonNumber}" },
                showId = show.id,
                overview = season.overview,
                upcoming = season.airDate?.toUpcomingLabel("Starts", today),
                facts = facts(
                    season.airDate
                        ?.toUtcDate()
                        ?.year
                        ?.toString(),
                    show.contentRating,
                    findNextAirDate(today)?.takeUnless { season.airDate.isUpcoming(today) }?.toNextEpisodeLabel(today),
                ),
                genres = genres.map { it.name },
                information = information("Episode order" to orderSources.joinToString("\n") { it.credit }),
            )
        }

        is EpisodeResponse -> {
            val airs = episode.airDate?.toUpcomingLabel("Airs", today, isHere = playableFiles().isNotEmpty())
            MediaDetailsModel(
                mediaId = episode.id,
                mediaType = MediaType.TV_EPISODE,
                title = show.name,
                seasonTitle = if (episode.seasonNumber == 0) "Specials" else "Season ${episode.seasonNumber}",
                episodeLabel = "Episode ${episode.number}",
                episodeTitle = episode.name.ifBlank { "Episode ${episode.number}" },
                showId = show.id,
                seasonId = episode.seasonId,
                overview = episode.overview,
                upcoming = airs,
                facts = facts(episode.airDate?.toDateString().takeIf { airs == null }, fileRuntime(), show.contentRating),
                genres = genres.map { it.name },
                ratings = MediaExtras().ratingModels(episode.tmdbRating),
                credits = listOfNotNull(
                    crew.names("Directed by ", CreditJob.DIRECTOR),
                    crew.names("Written by ", CreditJob.WRITER),
                ),
                people = people(cast, crew),
                information = information(
                    "In the same file" to otherFileEpisodes.joinToString("\n") { "Episode ${it.number} - ${it.name}" },
                ),
                files = files(),
            )
        }
    }

private fun SeasonResponse.findNextAirDate(today: LocalDate): LocalDate? =
    episodes
        .filter { it.id !in mediaLinkMap }
        .mapNotNull { it.airDate?.toUtcDate() }
        .filter { it >= today }
        .minOrNull()

/** Dates are stored as the start of the day in UTC, other time zones could show the day before. */
private fun Instant.toUtcDate(): LocalDate = toLocalDateTime(TimeZone.UTC).date

private fun Instant?.isUpcoming(today: LocalDate): Boolean = this != null && toUtcDate() >= today

/** @param isHere whether it can already be played, like when it was published early. */
private fun Instant.toUpcomingLabel(
    verb: String,
    today: LocalDate,
    isHere: Boolean = false,
): String? = if (isHere || !isUpcoming(today)) null else "$verb ${toUtcDate().toUpcomingDay(today)}"

/** Like "Jan 5, 2024". */
fun Instant.toDateString(): String = toUtcDate().toDateString()

internal fun LocalDate.toDateString(): String {
    val month = month.name
        .lowercase()
        .replaceFirstChar(Char::uppercase)
        .take(3)
    return "$month $day, $year"
}

private fun facts(vararg facts: String?): List<String> = facts.filterNot { it.isNullOrBlank() }.map { it.orEmpty() }

private fun information(vararg rows: Pair<String, String?>): List<Pair<String, String>> =
    rows.mapNotNull { (label, value) -> value?.takeIf(String::isNotBlank)?.let { label to it } }

/** Movies and episodes without a runtime take the one of their file. */
private fun MediaLookupResponse.fileRuntime(): String? =
    playableFiles().firstNotNullOfOrNull { streamEncodings[it.id]?.videoDuration() }?.asFriendlyString()

private fun MediaExtras.ratingModels(tmdbPercent: Int?): List<RatingModel> {
    val models = ratings.filter { it.value > 0 }.map { rating ->
        when (rating.source) {
            "imdb" -> RatingModel("IMDb", rating.value.toOneDecimal())

            // Shown like on the site.
            "tmdb" -> RatingModel(TMDB, "${(rating.value * 10).roundToInt()}%")

            "metacritic" -> RatingModel("Metacritic", rating.value.toOneDecimal())

            "rottentomatoes" -> RatingModel("Rotten Tomatoes", "${rating.value.roundToInt()}%")

            else -> RatingModel(rating.source.replaceFirstChar(Char::titlecaseChar), rating.value.toOneDecimal())
        }
    }
    val hasTmdb = models.any(RatingModel::isTmdb)
    // Without any votes it is 0.
    return if (hasTmdb || tmdbPercent == null || tmdbPercent <= 0) models else models + RatingModel(TMDB, "$tmdbPercent%")
}

/** Without the decimal when it is 0, on all platforms. */
private fun Double.toOneDecimal(): String {
    val tenths = (this * 10).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
}

private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]+")

private fun MediaExtras.trailerUrl(): String? = trailerId?.takeIf(YOUTUBE_ID::matches)?.let { "https://www.youtube.com/watch?v=$it" }

private fun List<CrewCredit>.names(
    prefix: String,
    vararg jobs: CreditJob,
): String? {
    val names = filter { it.job in jobs }.map { it.person.name }.distinct()
    if (names.isEmpty()) return null
    return names.joinToString(separator = if (names.size > 2) ", " else " & ", prefix = prefix)
}

/** Everybody once, the cast first. */
private fun people(
    cast: List<CastCredit>,
    crew: List<CrewCredit>,
): List<PersonModel> {
    val credits = cast.sortedBy(CastCredit::order).map { it.person to it.character } +
        crew.sortedBy { CREW_ORDER.indexOf(it.job) }.map { it.person to it.job.label }
    return credits
        .filter { (person) -> person.name.isNotBlank() }
        .groupBy({ (person) -> person.id }) { it }
        .values
        .map { roles ->
            PersonModel(
                roles.first().first,
                roles
                    .map { it.second }
                    .filter(String::isNotBlank)
                    .distinct()
                    .joinToString(),
            )
        }
}

private val CREW_ORDER = listOf(
    CreditJob.CREATOR,
    CreditJob.DIRECTOR,
    CreditJob.WRITER,
    CreditJob.SCREENPLAY,
    CreditJob.STORY,
    CreditJob.CHARACTERS,
    CreditJob.PRODUCER,
)

internal val CreditJob.label: String
    get() = name.lowercase().replaceFirstChar(Char::titlecaseChar)

internal fun Movie.toTitle() = TitleModel(id, title, releaseYear)

internal fun TvShow.toTitle() = TitleModel(id, name, releaseYear)

private fun titleList(
    name: String,
    titles: List<TitleModel>,
): TitleListModel? = if (titles.isEmpty()) null else TitleListModel(name, titles)

private fun MediaExtras.relatedTitles(mediaId: MetadataId): TitleListModel? =
    titleList("More like this", (related.movies.map(Movie::toTitle) + related.tvShows.map(TvShow::toTitle)).filterNot { it.id == mediaId })

private fun MediaLookupResponse.files(): List<FileModel> =
    playableFiles().map { link ->
        val streams = streamEncodings[link.id].orEmpty()
        val video = streams.filter { it.type == StreamEncodingType.VIDEO }
        val mainVideo = video.firstOrNull(StreamEncoding::default) ?: video.firstOrNull()
        val resolution = mainVideo?.resolutionLabel()
        FileModel(
            id = link.id,
            name = link.filename,
            summary = listOfNotNull(
                link.versionLabel,
                resolution,
                mainVideo?.codecName?.uppercase(),
                link.sizeBytes?.toSizeString(),
            ).joinToString(" · "),
            video = streams.toTracks(StreamEncodingType.VIDEO),
            audio = streams.toTracks(StreamEncodingType.AUDIO),
            subtitles = streams.toTracks(StreamEncodingType.SUBTITLE),
            edition = link.edition,
            resolution = resolution,
            badges = resolution?.split(' ').orEmpty() + listOfNotNull(streams.soundBadge()),
        )
    }

/** The best sound of all tracks, null when it is only stereo. */
private fun List<StreamEncoding>.soundBadge(): String? {
    val tracks = filter { it.type == StreamEncodingType.AUDIO }
    val channels = tracks.maxOfOrNull { it.channels ?: 0 } ?: return null
    return when {
        tracks.any { it.codecName == "eac3_joc" || it.profile.orEmpty().contains("Atmos") } -> "Dolby Atmos"
        channels >= 8 -> "7.1"
        channels >= 6 -> "5.1"
        else -> null
    }
}

/** The bars of wide movies are often cut off, so the height alone doesn't tell. */
private fun StreamEncoding.resolutionLabel(): String? {
    val width = width ?: return null
    val height = height ?: return null
    val size = when {
        width >= 3200 || height >= 1800 -> "4K"
        width >= 1600 || height >= 900 -> "1080p"
        width >= 1100 || height >= 650 -> "720p"
        else -> "${height}p"
    }
    return if (colorTransfer in HDR_TRANSFERS) "$size HDR" else size
}

/** What is shown of the streams of one [type]. */
fun List<StreamEncoding>.toTracks(type: StreamEncodingType): List<TrackModel> =
    filter { it.type == type }.map { if (type == StreamEncodingType.VIDEO) it.toVideoTrack() else it.toLanguageTrack() }

private fun StreamEncoding.toVideoTrack(): TrackModel {
    val codec = codecName.uppercase()
    val resolution = resolutionLabel()
    val details = listOfNotNull(
        codec.takeIf { resolution != null },
        if (width != null && height != null) "$width×$height" else null,
        bitRate?.takeIf { it > 0 }?.let { "${(it / 1_000_000.0).toOneDecimal()} Mbps" },
    )
    return TrackModel(resolution ?: codec, details.joinToString(" · "))
}

/** Audio and subtitles. The title often repeats the language or the format, which are only shown once. */
private fun StreamEncoding.toLanguageTrack(): TrackModel {
    val language = languageName(language)
    val title = title?.trim()?.takeUnless { it.isEmpty() || it.equals(language, ignoreCase = true) }
    val format = audioFormatLabel(codecName, channels).takeIf { type == StreamEncodingType.AUDIO }
    val isInTitle = format != null && title != null && format.split(' ').all { title.contains(it, ignoreCase = true) }
    // What can be long and is cut off comes last.
    val details = listOfNotNull("Default".takeIf { default }, format.takeUnless { isInTitle }, title)
    return TrackModel(language, details.joinToString(" · "))
}

internal fun Long.toSizeString(): String? =
    when {
        this <= 0 -> null
        this >= 1_000_000_000 -> "${(this / 1_000_000_000.0).toOneDecimal()} GB"
        else -> "${(this / 1_000_000.0).roundToInt().coerceAtLeast(1)} MB"
    }
