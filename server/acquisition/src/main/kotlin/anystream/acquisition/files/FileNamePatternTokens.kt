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
package anystream.acquisition.files

import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution

private val EPISODE_FILES = setOf(FileNameKind.EPISODE_FILE, FileNameKind.DAILY_EPISODE_FILE, FileNameKind.ANIME_EPISODE_FILE)

internal val FileNameKind.isEpisodeFile: Boolean get() = this in EPISODE_FILES
internal val FileNameKind.isMovie: Boolean get() = this == FileNameKind.MOVIE_FOLDER || this == FileNameKind.MOVIE_FILE

/** Where a token can be used. */
internal enum class TokenPlace(
    val kinds: Set<FileNameKind>,
) {
    ANYWHERE(FileNameKind.entries.toSet()),
    MOVIES(setOf(FileNameKind.MOVIE_FOLDER, FileNameKind.MOVIE_FILE)),
    SHOWS(EPISODE_FILES + FileNameKind.SHOW_FOLDER + FileNameKind.SEASON_FOLDER),
    SEASONS(EPISODE_FILES + FileNameKind.SEASON_FOLDER),
    EPISODES(EPISODE_FILES),

    /** Folders have several files, so nothing that belongs to one of them. */
    FILES(EPISODE_FILES + FileNameKind.MOVIE_FILE),
}

/** What can follow a colon in a token. */
internal enum class TokenOption(
    val pattern: Regex?,
) {
    NONE(null),

    /** The digits of a number, like `00`. */
    DIGITS(Regex("0+")),

    /** The most bytes, a negative number cuts the start instead of the end. */
    LENGTH(Regex("""-?[1-9]\d{0,3}""")),

    /** The same, or the language of the title. */
    LENGTH_OR_LANGUAGE(Regex("""-?[1-9]\d{0,3}|\p{L}{2}""")),

    /** Languages to show, like `EN+DE`, or to hide, like `-DE`. A plus at the end marks that there are others. */
    LANGUAGES(Regex("""-?\p{L}{2,3}(?:[+-]\p{L}{2,3})*\+?""")),

    /** Names divided by commas, behind a minus those to hide. */
    NAMES(Regex(".+")),
}

/** What a token becomes. Titles are apart, because they are shortened when a name is too long. */
internal enum class TokenRole { TEXT, TITLE, EPISODE_TITLE, SEASON, EPISODE, ABSOLUTE, AIR_DATE, YEAR, ORIGINAL }

internal enum class Token(
    /** In lower case and with spaces. */
    val id: String,
    val place: TokenPlace,
    val option: TokenOption = TokenOption.NONE,
    val role: TokenRole = TokenRole.TEXT,
    /** Null when there is nothing to show. Numbers and dates are formatted by the pattern. */
    val read: (values: FileNameValues, option: String?, kind: FileNameKind) -> String? = { _, _, _ -> null },
) {
    MOVIE_TITLE("movie title", TokenPlace.MOVIES, TokenOption.LENGTH_OR_LANGUAGE, TokenRole.TITLE, { values, option, _ ->
        values.titleIn(option)
    }),
    MOVIE_CLEAN_TITLE("movie cleantitle", TokenPlace.MOVIES, TokenOption.LENGTH_OR_LANGUAGE, TokenRole.TITLE, { values, option, _ ->
        values.titleIn(option).cleanTitle()
    }),
    MOVIE_TITLE_THE("movie titlethe", TokenPlace.MOVIES, TokenOption.LENGTH_OR_LANGUAGE, TokenRole.TITLE, { values, option, _ ->
        values.titleIn(option).withArticleAtEnd()
    }),
    MOVIE_CLEAN_TITLE_THE("movie cleantitlethe", TokenPlace.MOVIES, TokenOption.LENGTH_OR_LANGUAGE, TokenRole.TITLE, { values, option, _ ->
        values.titleIn(option).cleanTitle().withArticleAtEnd()
    }),
    MOVIE_ORIGINAL_TITLE("movie originaltitle", TokenPlace.MOVIES, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.originalTitle ?: values.title
    }),
    MOVIE_CLEAN_ORIGINAL_TITLE("movie cleanoriginaltitle", TokenPlace.MOVIES, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        (values.originalTitle ?: values.title).cleanTitle()
    }),
    MOVIE_FIRST_CHARACTER("movie titlefirstcharacter", TokenPlace.MOVIES, read = { values, _, _ -> values.title.firstCharacter() }),
    MOVIE_COLLECTION("movie collection", TokenPlace.MOVIES, TokenOption.LENGTH, read = { values, _, _ -> values.collection }),
    MOVIE_COLLECTION_THE("movie collectionthe", TokenPlace.MOVIES, TokenOption.LENGTH, read = { values, _, _ ->
        values.collection?.withArticleAtEnd()
    }),
    MOVIE_CLEAN_COLLECTION_THE("movie cleancollectionthe", TokenPlace.MOVIES, TokenOption.LENGTH, read = { values, _, _ ->
        values.collection?.cleanTitle()?.withArticleAtEnd()
    }),
    MOVIE_CERTIFICATION("movie certification", TokenPlace.MOVIES, read = { values, _, _ -> values.certification }),
    RELEASE_YEAR("release year", TokenPlace.MOVIES, role = TokenRole.YEAR, read = { values, _, _ -> values.year?.toString() }),

    SERIES_TITLE("series title", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ -> values.title }),
    SERIES_CLEAN_TITLE("series cleantitle", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.cleanTitle()
    }),
    SERIES_TITLE_THE("series titlethe", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withArticleAtEnd()
    }),
    SERIES_CLEAN_TITLE_THE("series cleantitlethe", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.cleanTitle().withArticleAtEnd()
    }),
    SERIES_TITLE_YEAR("series titleyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withYear(values.year)
    }),
    SERIES_CLEAN_TITLE_YEAR("series cleantitleyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withYear(values.year).cleanTitle()
    }),
    SERIES_TITLE_THE_YEAR("series titletheyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withYear(values.year).withArticleAtEnd()
    }),
    SERIES_CLEAN_TITLE_THE_YEAR("series cleantitletheyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title
            .withYear(values.year)
            .withArticleAtEnd()
            .cleanTitleWithArticle()
    }),
    SERIES_TITLE_WITHOUT_YEAR("series titlewithoutyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withoutYear()
    }),
    SERIES_CLEAN_TITLE_WITHOUT_YEAR("series cleantitlewithoutyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withoutYear().cleanTitle()
    }),
    SERIES_TITLE_THE_WITHOUT_YEAR("series titlethewithoutyear", TokenPlace.SHOWS, TokenOption.LENGTH, TokenRole.TITLE, { values, _, _ ->
        values.title.withoutYear().withArticleAtEnd()
    }),
    SERIES_CLEAN_TITLE_THE_WITHOUT_YEAR(
        "series cleantitlethewithoutyear",
        TokenPlace.SHOWS,
        TokenOption.LENGTH,
        TokenRole.TITLE,
        { values, _, _ ->
            values.title
                .withoutYear()
                .cleanTitle()
                .withArticleAtEnd()
        },
    ),
    SERIES_FIRST_CHARACTER("series titlefirstcharacter", TokenPlace.SHOWS, read = { values, _, _ -> values.title.firstCharacter() }),
    SERIES_YEAR("series year", TokenPlace.SHOWS, role = TokenRole.YEAR, read = { values, _, _ -> values.year?.toString() }),

    SEASON("season", TokenPlace.SEASONS, TokenOption.DIGITS, TokenRole.SEASON),
    SEASON_TITLE("season title", TokenPlace.SEASONS, TokenOption.LENGTH, read = { values, _, _ -> values.episodes?.seasonTitle }),
    SEASON_CLEAN_TITLE("season cleantitle", TokenPlace.SEASONS, TokenOption.LENGTH, read = { values, _, _ ->
        values.episodes?.seasonTitle?.cleanTitle()
    }),
    EPISODE("episode", TokenPlace.EPISODES, TokenOption.DIGITS, TokenRole.EPISODE),
    ABSOLUTE("absolute", TokenPlace.EPISODES, TokenOption.DIGITS, TokenRole.ABSOLUTE),
    AIR_DATE("air date", TokenPlace.EPISODES, role = TokenRole.AIR_DATE),
    EPISODE_TITLE("episode title", TokenPlace.EPISODES, TokenOption.LENGTH, TokenRole.EPISODE_TITLE, { values, _, _ ->
        values.episodes?.joinTitles()
    }),
    EPISODE_CLEAN_TITLE("episode cleantitle", TokenPlace.EPISODES, TokenOption.LENGTH, TokenRole.EPISODE_TITLE, { values, _, _ ->
        values.episodes?.joinTitles()?.cleanTitle()
    }),

    IMDB_ID("imdbid", TokenPlace.ANYWHERE, read = { values, _, _ -> values.imdbId }),
    TMDB_ID("tmdbid", TokenPlace.ANYWHERE, read = { values, _, _ -> values.tmdbId?.toString() }),
    TVDB_ID("tvdbid", TokenPlace.ANYWHERE, read = { values, _, _ -> values.tvdbId?.toString() }),

    EDITION("edition tags", TokenPlace.FILES, TokenOption.LENGTH, read = { values, _, _ -> values.edition }),
    QUALITY_FULL("quality full", TokenPlace.FILES, read = { values, _, kind ->
        listOfNotNull(values.quality?.toName(kind), values.properText(kind), values.realText()).joinToString(" ")
    }),
    QUALITY_TITLE("quality title", TokenPlace.FILES, read = { values, _, kind -> values.quality?.toName(kind) }),
    QUALITY_PROPER("quality proper", TokenPlace.FILES, read = { values, _, kind -> values.properText(kind) }),
    QUALITY_REAL("quality real", TokenPlace.FILES, read = { values, _, _ -> values.realText() }),
    QUALITY_RESOLUTION("quality resolution", TokenPlace.FILES, read = { values, _, _ -> values.quality?.resolution?.toText() }),

    MEDIA_SIMPLE("mediainfo simple", TokenPlace.FILES, read = { values, _, _ ->
        listOfNotNull(values.media?.videoCodec, values.media?.audioCodec).joinToString(" ")
    }),
    MEDIA_FULL("mediainfo full", TokenPlace.FILES, TokenOption.LANGUAGES, read = { values, option, _ ->
        values.media?.run {
            val audio = listOfNotNull(audioCodec, audioLanguages.toText(option, hidesEnglish = true)).joinToString("")
            listOfNotNull(videoCodec, audio.ifEmpty { null }, subtitleLanguages.toText(option)).joinToString(" ")
        }
    }),
    MEDIA_VIDEO("mediainfo video", TokenPlace.FILES, read = { values, _, _ -> values.media?.videoCodec }),
    MEDIA_VIDEO_CODEC("mediainfo videocodec", TokenPlace.FILES, read = { values, _, _ -> values.media?.videoCodec }),
    MEDIA_BIT_DEPTH("mediainfo videobitdepth", TokenPlace.FILES, read = { values, _, _ -> values.media?.bitDepth?.toString() }),
    MEDIA_DYNAMIC_RANGE("mediainfo videodynamicrange", TokenPlace.FILES, read = { values, _, _ -> values.media?.dynamicRange }),
    MEDIA_DYNAMIC_RANGE_TYPE("mediainfo videodynamicrangetype", TokenPlace.FILES, read = { values, _, _ ->
        values.media?.dynamicRangeType
    }),
    MEDIA_3D("mediainfo 3d", TokenPlace.FILES, read = { values, _, _ -> if (values.media?.is3d == true) "3D" else null }),
    MEDIA_AUDIO("mediainfo audio", TokenPlace.FILES, read = { values, _, _ -> values.media?.audioCodec }),
    MEDIA_AUDIO_CODEC("mediainfo audiocodec", TokenPlace.FILES, read = { values, _, _ -> values.media?.audioCodec }),
    MEDIA_AUDIO_CHANNELS("mediainfo audiochannels", TokenPlace.FILES, read = { values, _, _ -> values.media?.audioChannels }),
    MEDIA_AUDIO_LANGUAGES("mediainfo audiolanguages", TokenPlace.FILES, TokenOption.LANGUAGES, read = { values, option, _ ->
        values.media?.audioLanguages?.toText(option, hidesEnglish = true)
    }),
    MEDIA_ALL_AUDIO_LANGUAGES("mediainfo audiolanguagesall", TokenPlace.FILES, TokenOption.LANGUAGES, read = { values, option, _ ->
        values.media?.audioLanguages?.toText(option)
    }),
    MEDIA_SUBTITLES("mediainfo subtitlelanguages", TokenPlace.FILES, TokenOption.LANGUAGES, read = { values, option, _ ->
        values.media?.subtitleLanguages?.toText(option)
    }),
    MEDIA_ALL_SUBTITLES("mediainfo subtitlelanguagesall", TokenPlace.FILES, TokenOption.LANGUAGES, read = { values, option, _ ->
        values.media?.subtitleLanguages?.toText(option)
    }),

    RELEASE_GROUP("release group", TokenPlace.FILES, TokenOption.LENGTH, read = { values, _, _ -> values.releaseGroup }),
    RELEASE_HASH("release hash", TokenPlace.FILES, read = { values, _, _ -> values.releaseHash }),
    CUSTOM_FORMATS("custom formats", TokenPlace.FILES, TokenOption.NAMES, read = { values, option, _ -> values.preferencesIn(option) }),
    CUSTOM_FORMAT("custom format", TokenPlace.FILES, TokenOption.NAMES, read = { values, option, _ ->
        values.preferences.firstOrNull { it.equals(option, ignoreCase = true) }
    }),
    ORIGINAL_TITLE("original title", TokenPlace.FILES, role = TokenRole.ORIGINAL, read = { values, _, _ ->
        values.releaseTitle ?: values.originalFileName
    }),
    ORIGINAL_FILE_NAME("original filename", TokenPlace.FILES, role = TokenRole.ORIGINAL, read = { values, _, _ ->
        values.originalFileName ?: values.releaseTitle
    }),
    ;

    companion object {
        private val byId = entries.associateBy(Token::id)

        fun find(id: String): Token? = byId[id]
    }
}

private val PART_NUMBER = Regex("""\s*(?:\(\d{1,2}\)|(?:[,-]\s*)?\bpart \w+)$""", RegexOption.IGNORE_CASE)

/** `Pilot` for "Pilot (1)" and "Pilot (2)", other titles are all named. */
private fun EpisodeValues.joinTitles(): String? {
    val titles = episodes.mapNotNull { it.title?.trim()?.ifEmpty { null } }
    val common = titles.map { it.replace(PART_NUMBER, "") }.distinct().singleOrNull()
    if (titles.size > 1 && !common.isNullOrEmpty()) return common
    return titles.distinct().joinToString(" + ").ifEmpty { null }
}

/** The comma of the article is no punctuation of the title. */
private fun String.cleanTitleWithArticle(): String {
    val article = Regex(", (?:the|an|a)(?=$| \\()", RegexOption.IGNORE_CASE).find(this) ?: return cleanTitle()
    return take(article.range.first).cleanTitle() + article.value + " " + drop(article.range.last + 1).cleanTitle()
}

private fun FileNameValues.titleIn(option: String?): String {
    val language = option?.takeIf { it.all(Char::isLetter) } ?: return title
    return translatedTitles.entries.firstOrNull { it.key.equals(language, ignoreCase = true) }?.value ?: title
}

private fun FileNameValues.preferencesIn(option: String?): String? {
    val names = option?.removePrefix("-")?.split(',')?.map { it.trim().lowercase() }
    val shown = when {
        names == null -> preferences
        option.startsWith("-") -> preferences.filter { it.lowercase() !in names }
        else -> preferences.filter { it.lowercase() in names }
    }
    return shown.joinToString(" ").ifEmpty { null }
}

private fun FileNameValues.properText(kind: FileNameKind): String? =
    when {
        revision.version <= 1 -> null
        kind == FileNameKind.ANIME_EPISODE_FILE -> "v${revision.version}"
        else -> "Proper"
    }

private fun FileNameValues.realText(): String? = if (revision.real > 0) "REAL" else null

/** `[EN+DE]`, null when nothing is left. */
private fun List<String>.toText(
    option: String?,
    hidesEnglish: Boolean = false,
): String? {
    val languages = map(String::uppercase).distinct()
    val named = option?.uppercase()?.split('+', '-')?.filter(String::isNotEmpty)
    val shown = when {
        named == null -> languages
        option.startsWith("-") -> languages - named.toSet()
        else -> languages.filter { it in named }
    }
    val all = if (option?.endsWith("+") == true && shown.size < languages.size) shown + "--" else shown
    if (all.isEmpty() || (hidesEnglish && all == listOf("EN"))) return null
    return all.joinToString("+", "[", "]")
}

private fun Resolution.toText(): String = "${height}p"

/** The names that are common in files, like `WEBDL-1080p`. */
private fun Quality.toName(kind: FileNameKind): String? {
    val resolutionText = resolution?.toText()
    val disc = listOfNotNull("Bluray", resolutionText).joinToString("-")
    when (modifier) {
        QualityModifier.REMUX -> return if (kind.isMovie) listOfNotNull("Remux", resolutionText).joinToString("-") else "$disc Remux"
        QualityModifier.DISC -> return if (source == ReleaseSource.DVD) "DVD-R" else "BR-DISK"
        QualityModifier.RAW -> return "Raw-HD"
        QualityModifier.NONE -> Unit
    }
    val name = when (source) {
        null -> return resolutionText
        ReleaseSource.WORKPRINT -> return "WORKPRINT"
        ReleaseSource.CAM -> return "CAM"
        ReleaseSource.TELESYNC -> return "TELESYNC"
        ReleaseSource.TELECINE -> return "TELECINE"
        ReleaseSource.SCREENER -> return "DVDSCR"
        ReleaseSource.REGIONAL -> return "REGIONAL"
        ReleaseSource.DVD -> return "DVD"
        ReleaseSource.TV -> if (resolution == null || resolution.isSd) return "SDTV" else "HDTV"
        ReleaseSource.WEB_RIP -> "WEBRip"
        ReleaseSource.WEB_DL -> "WEBDL"
        ReleaseSource.BLURAY -> "Bluray"
    }
    return listOfNotNull(name, resolutionText).joinToString("-")
}
