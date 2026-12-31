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
import anystream.models.Descriptor
import anystream.models.HDR_TRANSFERS
import anystream.models.MediaExtras
import anystream.models.MediaLink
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
import anystream.models.fileExtension
import anystream.models.filename
import anystream.models.label
import anystream.models.languageName
import anystream.models.languageTag
import anystream.models.seasonLabel
import anystream.presentation.newepisodes.toNextEpisodeLabel
import anystream.presentation.newepisodes.toUpcomingDay
import anystream.util.formatted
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
    /** What the person speaks as the character of [role], null when it isn't known. */
    val language: VoiceLanguage? = null,
    /** Whether something else begins here, so that everybody who speaks one character is seen as a group. */
    val startsGroup: Boolean = false,
    /** Somebody who speaks several characters can be in the list several times. */
    val key: String = person.id.value,
) {
    /** For screen readers, like "Haru Sano, Japanese". */
    val spokenName: String get() = listOfNotNull(person.name, language?.name).joinToString()
}

@Immutable
data class VoiceLanguage(
    /** Like "JP". */
    val label: String,
    /** Like "Japanese". */
    val name: String,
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
    /** On the server. */
    val path: String? = null,
    /** Whether there is nothing more to find out about it. */
    val isAnalyzed: Boolean = true,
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
                    "Cast" to cast.findVoiceSource()?.credit,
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
                    (if (extras.networkNames.size > 1) "Networks" else "Network") to extras.networkNames.joinToString(),
                    "Studio" to companies.joinToString { it.name },
                    "Episode order" to orderSources.joinToString("\n") { it.credit },
                    "Cast" to cast.findVoiceSource()?.credit,
                ),
                bonusFiles = bonusFiles,
            )
        }

        is SeasonResponse -> {
            MediaDetailsModel(
                mediaId = season.id,
                mediaType = MediaType.TV_SEASON,
                title = show.name,
                seasonTitle = season.label,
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
                seasonTitle = seasonLabel(episode.seasonNumber),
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
                    "Cast" to cast.findVoiceSource()?.credit,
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

/**
 * The cast first. Those whose language is known are listed by character, once for each they are the main voice of. Everybody else is
 * listed once.
 */
fun people(
    cast: List<CastCredit>,
    crew: List<CrewCredit>,
): List<PersonModel> {
    val (voices, others) = cast
        .filter { it.person.name.isNotBlank() }
        .sortedBy(CastCredit::order)
        .partition { !it.language.isNullOrBlank() }
    // Between characters it's clear that people only lend their voice.
    val credits = others.map { Triple(it.person, if (voices.isEmpty()) it.character else it.character.withoutVoice(), it.order) } +
        crew
            .filter { it.person.name.isNotBlank() }
            .sortedBy { CREW_ORDER.indexOf(it.job) }
            .map { Triple(it.person, it.job.label, Int.MAX_VALUE) }
    val people = credits.groupBy { (person) -> person.id }.values.map { roles ->
        val (person, _, order) = roles.first()
        order to listOf(PersonModel(person, roles.map { it.second }.joinNames()))
    }
    val groups = (voices.toVoiceGroups() + people).sortedBy { (order) -> order }.map { it.second }
    return groups.flatMapIndexed { index, group ->
        val isApart = index > 0 && (group.first().language != null || groups[index - 1].last().language != null)
        if (isApart) listOf(group.first().copy(startsGroup = true)) + group.drop(1) else group
    }
}

/**
 * With the order of each. First the main voices of each character, the original next to the others, then everybody else who speaks
 * one of them. Characters with the same main voices are listed together.
 */
private fun List<CastCredit>.toVoiceGroups(): List<Pair<Int, List<PersonModel>>> {
    if (isEmpty()) return emptyList()
    val (known, others) = map(::VoiceCredit).partition { it.ids.isNotEmpty() }
    val languages = map { it.language }.distinct()
    val named = findCharacterNames(known).map { (id, name) ->
        VoicedCharacter(id, name, known.filter { id in it.ids }.sortedFor(name, languages))
    }
    val unknown = others.map { credit -> VoicedCharacter(id = null, credit.names.joinToString(" / ") { it.text }, listOf(credit)) }
    val characters = (named + unknown).sortedBy { it.order }

    val main = characters.groupBy { character -> character.main.map { it.voice } }.values.map { same ->
        val ids = same.mapNotNull { it.id }.joinToString(" ")
        val role = same.map { it.name }.joinNames()
        same.first().order to same.first().main.map { it.toPerson(role, key = "voice $ids") }
    }
    val further = characters
        .flatMap { character -> character.further.map { it to character.nameIn(it) } }
        .groupBy({ (credit) -> credit.voice }) { it }
        .values
        .map { roles -> listOf(roles.first().first.toPerson(roles.map { it.second }.joinNames(), key = "further voice")) }
    val last = main.maxOf { (order) -> order }
    return main + further.map { last to it }
}

private class VoicedCharacter(
    /** Null when only the name is known. */
    val id: String?,
    val name: String,
    /** The best of each language first. */
    credits: List<VoiceCredit>,
) {
    val main = credits.distinctBy { it.language }
    val further = main.map { it.voice }.let { voices -> credits.filter { it.voice !in voices } }
    val order = main.first().credit.order

    /** With what [credit] says about the part, like "Aki (Young)", which tells its voice from the main one. */
    fun nameIn(credit: VoiceCredit): String = listOfNotNull(name, credit.nameOf(name)?.note).filter(String::isNotEmpty).joinToString(" ")
}

private class VoiceCredit(
    val credit: CastCredit,
) {
    val ids = credit.characterIds.distinct()

    /** Not always in the order of [ids], and sometimes fewer. */
    val names = credit.character
        .split(" / ")
        .map(::CharacterName)
        .filter { it.text.isNotEmpty() }

    /** Whether each of [ids] has one of [names]. */
    val isComplete = ids.size == names.size

    val language = credit.language.orEmpty().trim().let { code ->
        val label = COUNTRY_LABELS[code.lowercase()] ?: code.uppercase()
        VoiceLanguage(label, languageTag(code)?.let(::languageName) ?: label)
    }

    /** Who speaks what. */
    val voice = credit.person.id to language

    fun nameOf(character: String): CharacterName? = names.find { it.text == character } ?: names.singleOrNull()?.takeIf { ids.size == 1 }

    fun toPerson(
        role: String,
        key: String,
    ) = PersonModel(credit.person, role, language, key = "$key ${credit.person.id} ${language.label}")
}

private class CharacterName(
    name: String,
) {
    val text: String

    /** What is said about the part, like "(Young)" or "(eps 1-52)". */
    val note: String?
    val hasNote: Boolean get() = note != null

    init {
        val withoutVoice = name.withoutVoice()
        val withoutNotes = withoutVoice.replace(NOTES, "").trim()
        text = withoutNotes.ifEmpty { withoutVoice }
        note = withoutVoice.removePrefix(text).trim().ifEmpty { null }
    }
}

private val NOTES = Regex("""(\s*\([^()]*\))+\s*$""")

private fun String.withoutVoice(): String = trim().removeSuffix("(voice)").trim()

/**
 * The name of each character, all that are possible when it isn't sure, like "Aki / Ren". Those who only appear in credits that
 * are about others are left out, the others have the same people.
 */
private fun findCharacterNames(credits: List<VoiceCredit>): Map<String, String> {
    val creditsById = credits.flatMap { it.ids }.distinct().associateWith { id -> credits.filter { id in it.ids } }
    val sure = mutableMapOf<String, String>()
    creditsById.forEach { (id, own) ->
        val names = own.filter { it.ids.size == 1 }.mapNotNull { it.names.singleOrNull() }
        (names.find { !it.hasNote } ?: names.firstOrNull())?.let { sure[id] = it.text }
    }

    /** What the names of the other characters leave for [id]. */
    fun VoiceCredit.namesLeft(id: String): List<String> =
        ids.filter { it != id }.mapNotNull(sure::get).fold(names.map { it.text }) { left, name -> left - name }

    // One name can tell the next.
    do {
        val found = creditsById.filterKeys { it !in sure }.mapNotNull { (id, own) ->
            val complete = own.filter { it.isComplete }
            val name = complete.firstNotNullOfOrNull { it.namesLeft(id).singleOrNull() } ?: complete.findCommonName()
            name?.let { id to it }
        }
        sure += found
    } while (found.isNotEmpty())

    return creditsById
        .mapNotNull { (id, own) ->
            val name = sure[id]
                ?: own.map { it.namesLeft(id) }.find { it.isNotEmpty() }?.joinToString(" / ")
                ?: "".takeIf { own.any { it.names.isEmpty() } }
            name?.let { id to it }
        }.toMap()
}

/** The name in all of them when they also have only one character in common. */
private fun List<VoiceCredit>.findCommonName(): String? {
    if (size < 2 || map { it.ids.toSet() }.reduce(Set<String>::intersect).size != 1) return null
    return map { credit -> credit.names.map { it.text }.toSet() }.reduce(Set<String>::intersect).singleOrNull()
}

/**
 * The best one of each language comes first, in the order of [languages]. That's who speaks [character] most of the time, and not
 * only when young, in some episodes or next to others.
 */
private fun List<VoiceCredit>.sortedFor(
    character: String,
    languages: List<String?>,
): List<VoiceCredit> {
    val sorted = sortedWith(
        compareBy({ languages.indexOf(it.credit.language) }, { credit ->
            val name = credit.nameOf(character)
            when {
                name == null -> 3
                name.hasNote -> 2
                credit.ids.size > 1 -> 1
                else -> 0
            }
        }),
    )
    return (sorted.distinctBy { it.credit.language } + sorted).distinct()
}

/** These are usually named after the country. */
private val COUNTRY_LABELS = mapOf("ja" to "JP", "ko" to "KR", "zh" to "CN")

private fun List<String>.joinNames(): String = filter(String::isNotBlank).distinct().joinToString()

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

private fun MediaLookupResponse.files(): List<FileModel> = playableFiles().map { it.toFileModel(streamEncodings[it.id].orEmpty()) }

internal fun MediaLink.toFileModel(streams: List<StreamEncoding>): FileModel {
    if (descriptor != Descriptor.VIDEO) return toOtherFileModel(streams)
    val video = streams.filter { it.type == StreamEncodingType.VIDEO }
    val mainVideo = video.firstOrNull(StreamEncoding::default) ?: video.firstOrNull()
    val resolution = mainVideo?.resolutionLabel()
    return FileModel(
        id = id,
        name = filename,
        summary = listOfNotNull(
            versionLabel,
            resolution,
            mainVideo?.codecName?.uppercase(),
            sizeBytes?.toSizeString(),
        ).joinToString(" · "),
        video = streams.toTracks(StreamEncodingType.VIDEO),
        audio = streams.toTracks(StreamEncodingType.AUDIO),
        subtitles = streams.toTracks(StreamEncodingType.SUBTITLE),
        path = filePath,
        isAnalyzed = streams.isNotEmpty(),
        edition = edition,
        resolution = resolution,
        badges = resolution?.split(' ').orEmpty() + listOfNotNull(streams.soundBadge()),
    )
}

/** Of music, audiobooks and books. A picture in them is only their cover. */
private fun MediaLink.toOtherFileModel(streams: List<StreamEncoding>): FileModel {
    val sound = streams.filter { it.type == StreamEncodingType.AUDIO }
    val main = sound.firstOrNull(StreamEncoding::default) ?: sound.firstOrNull()
    return FileModel(
        id = id,
        name = filename,
        summary = listOfNotNull(
            main?.let { audioFormatLabel(it.codecName, channels = null) } ?: fileExtension?.uppercase(),
            main?.duration?.takeIf { it.isPositive() }?.formatted(),
            sizeBytes?.toSizeString(),
        ).joinToString(" · "),
        video = emptyList(),
        audio = sound.map { it.toSoundTrack(sizeBytes) },
        subtitles = emptyList(),
        path = filePath,
        isAnalyzed = sound.isNotEmpty() || descriptor == Descriptor.BOOK,
    )
}

/** @param fileSize for formats that don't tell their bit rate. */
private fun StreamEncoding.toSoundTrack(fileSize: Long?): TrackModel {
    val seconds = duration?.inWholeSeconds ?: 0
    val average = if (fileSize != null && seconds > 0) fileSize * 8 / seconds else null
    val details = listOfNotNull(
        language?.let(::languageName)?.takeUnless { it == languageName(null) },
        (bitRate?.toLong()?.takeIf { it > 0 } ?: average)?.let { "${(it / 1_000.0).roundToInt()} kbps" },
        sampleRate?.takeIf { it > 0 }?.let { "${(it / 1_000.0).toOneDecimal().removeSuffix(".0")} kHz" },
    )
    return TrackModel(audioFormatLabel(codecName, channels), details.joinToString(" · "))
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
        this >= 1_000_000 -> "${(this / 1_000_000.0).roundToInt()} MB"
        else -> "${(this / 1_000.0).roundToInt().coerceAtLeast(1)} KB"
    }
