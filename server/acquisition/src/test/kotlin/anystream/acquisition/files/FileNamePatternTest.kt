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

import anystream.acquisition.files.FileNamePatternProblem.Kind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.Revision
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.datetime.LocalDate
import kotlin.io.path.Path

private val movie = FileNameValues(
    title = "The Movie's Title: Part 1",
    originalTitle = "Le Film",
    translatedTitles = mapOf("de" to "Der Film"),
    year = 2009,
    collection = "The Movie Collection",
    certification = "PG-13",
    imdbId = "tt0012345",
    tmdbId = 345,
    edition = "Director's Cut",
    quality = Quality(Resolution.P1080, ReleaseSource.WEB_DL),
    media = MediaValues("x265", 10, "HDR", "DV HDR10", true, "DTS-HD MA", "5.1", listOf("en", "de"), listOf("en")),
    releaseGroup = "GRP",
    releaseTitle = "Movie.2009.1080p.WEB-DL-GRP",
    originalFileName = "movie-file",
)

private val show = FileNameValues(
    title = "The Office (US)",
    year = 2005,
    tvdbId = 73244,
    episodes = EpisodeValues(1, "First Season", listOf(EpisodeValue(2, "Diversity Day", LocalDate(2005, 3, 29), 12))),
    quality = Quality(Resolution.P720, ReleaseSource.TV),
)

private fun parse(
    text: String,
    kind: FileNameKind = FileNameKind.MOVIE_FILE,
): FileNamePattern = ArrFileNamePatternParser.parse(text, kind).shouldBeInstanceOf<FileNamePatternResult.Valid>().pattern

private fun problems(
    text: String,
    kind: FileNameKind = FileNameKind.MOVIE_FILE,
): List<FileNamePatternProblem> = ArrFileNamePatternParser.parse(text, kind).shouldBeInstanceOf<FileNamePatternResult.Invalid>().problems

/** The [token] behind what every movie file needs. */
private fun formatToken(
    token: String,
    values: FileNameValues = movie,
): String = parse("{Movie Title:DE} {Release Year} $token").format(values).removePrefix("Der Film 2009").trim()

private fun formatEpisode(
    text: String,
    values: FileNameValues = show,
    options: FileNameOptions = FileNameOptions(),
    kind: FileNameKind = FileNameKind.EPISODE_FILE,
): String = parse(text, kind).format(values, options)

private fun FileNameValues.withEpisodes(vararg numbers: Int): FileNameValues =
    copy(episodes = episodes!!.copy(episodes = numbers.map { EpisodeValue(it, "Title $it", absoluteNumber = it + 10) }))

class FileNamePatternTest :
    FunSpec({
        test("tokens of movies") {
            mapOf(
                "{Movie Title}" to "The Movie's Title - Part 1",
                "{Movie CleanTitle}" to "The Movies Title Part 1",
                "{Movie TitleThe}" to "Movie's Title - Part 1, The",
                "{Movie CleanTitleThe}" to "Movies Title Part 1, The",
                "{Movie OriginalTitle}" to "Le Film",
                "{Movie TitleFirstCharacter}" to "M",
                "{Movie Title:FR}" to "The Movie's Title - Part 1",
                "{Movie Collection}" to "The Movie Collection",
                "{Movie CollectionThe}" to "Movie Collection, The",
                "{Movie Certification}" to "PG-13",
                "{ImdbId}" to "tt0012345",
                "{TmdbId}" to "345",
                "{Edition Tags}" to "Director's Cut",
                "{Quality Full}" to "WEBDL-1080p",
                "{Quality Title}" to "WEBDL-1080p",
                "{Quality Resolution}" to "1080p",
                "{MediaInfo Simple}" to "x265 DTS-HD MA",
                "{MediaInfo Full}" to "x265 DTS-HD MA[EN+DE] [EN]",
                "{MediaInfo VideoCodec}" to "x265",
                "{MediaInfo VideoBitDepth}" to "10",
                "{MediaInfo VideoDynamicRange}" to "HDR",
                "{MediaInfo VideoDynamicRangeType}" to "DV HDR10",
                "{MediaInfo 3D}" to "3D",
                "{MediaInfo AudioCodec}" to "DTS-HD MA",
                "{MediaInfo AudioChannels}" to "5.1",
                "{MediaInfo AudioLanguages}" to "[EN+DE]",
                "{MediaInfo SubtitleLanguages}" to "[EN]",
                "{Release Group}" to "GRP",
                "{Original Title}" to "Movie.2009.1080p.WEB-DL-GRP",
                "{Original Filename}" to "movie-file",
            ).forEach { (token, expected) -> token to formatToken(token) shouldBe (token to expected) }
        }

        test("tokens of shows") {
            fun format(token: String): String = formatEpisode("S{season:00}E{episode:00} $token").removePrefix("S01E02").trim()
            mapOf(
                "{Series Title}" to "The Office (US)",
                "{Series CleanTitle}" to "The Office US",
                "{Series TitleThe}" to "Office, The (US)",
                "{Series TitleYear}" to "The Office (US) (2005)",
                "{Series Year}" to "2005",
                "{Series TitleFirstCharacter}" to "O",
                "{Season Title}" to "First Season",
                "{Episode Title}" to "Diversity Day",
                "{Air-Date}" to "2005-03-29",
                "{Air Date}" to "2005 03 29",
                "{absolute:000}" to "012",
                "{absolute}" to "12",
                "{TvdbId}" to "73244",
                "{Quality Full}" to "HDTV-720p",
            ).forEach { (token, expected) -> token to format(token) shouldBe (token to expected) }

            val withYear = show.copy(title = "Archer (2009)", year = 2009)
            formatEpisode("{Series TitleYear} {season}x{episode:00}", withYear) shouldBe "Archer (2009) 1x02"
            formatEpisode("{Series TitleWithoutYear} {season}x{episode:00}", withYear) shouldBe "Archer 1x02"
            formatEpisode("{Series CleanTitleTheYear} {season}x{episode:00}") shouldBe "Office, The US 2005 1x02"
        }

        test("separators and case come from the token") {
            formatToken("{MediaInfo.AudioCodec}") shouldBe "DTS-HD.MA"
            formatToken("{MEDIAINFO_AUDIOCODEC}") shouldBe "DTS-HD_MA"
            formatToken("{mediainfo audiocodec}") shouldBe "dts-hd ma"
            parse("{movie.cleantitle}.{Release.Year}{.Quality.Full}{-Release Group}").format(movie) shouldBe
                "the.movies.title.part.1.2009.WEBDL-1080p-GRP"
        }

        test("text in the braces and brackets disappears with a missing value") {
            val pattern = parse(
                "{Movie Title:DE} {(Release Year)} {tmdb-{TmdbId}} [imdbid-{ImdbId}] - {edition-{Edition Tags}} " +
                    "{[Quality Full]}{[MediaInfo AudioCodec}{ MediaInfo AudioChannels]}" +
                    "[{MediaInfo VideoCodec }{MediaInfo VideoBitDepth}bit]{-Release Group}",
            )
            pattern.format(movie) shouldBe
                "Der Film (2009) {tmdb-345} [imdbid-tt0012345] - {edition-Director's Cut} [WEBDL-1080p][DTS-HD MA 5.1][x265 10bit]-GRP"
            pattern.format(FileNameValues("Der Film", year = 2009)) shouldBe "Der Film (2009)"
            parse("{Movie Title} ({Release Year}) {{Edition Tags}}").format(movie) shouldEndWith "(2009) {Director's Cut}"
            formatEpisode(
                "S{season:00}E{episode:00} - {Episode Title} - {Quality Title}",
                show.withEpisodes(1).run { copy(episodes = episodes!!.copy(episodes = listOf(EpisodeValue(1)))) },
            ) shouldBe "S01E01 - HDTV-720p"
        }

        test("missing values leave no separators behind") {
            val pattern = parse("{Movie.Title}.{Release.Year}.{Edition.Tags}.{Quality.Full}_{Release Group}_{MediaInfo.VideoCodec}")
            pattern.format(movie.copy(title = "What If...", edition = null, releaseGroup = null)) shouldBe
                "What.If....2009.WEBDL-1080p_x265"
            pattern.format(FileNameValues("Alien", year = 1979)) shouldBe "Alien.1979"
        }

        test("languages are filtered") {
            formatToken("{MediaInfo AudioLanguages:DE}") shouldBe "[DE]"
            formatToken("{MediaInfo AudioLanguages:-DE}") shouldBe ""
            formatToken("{MediaInfo AudioLanguagesAll:-DE}") shouldBe "[EN]"
            formatToken("{MediaInfo AudioLanguagesAll:EN+}") shouldBe "[EN+--]"
            formatToken("{MediaInfo AudioLanguages:FR+}") shouldBe "[--]"
        }

        test("preferences are shown as custom formats") {
            val values = movie.copy(preferences = listOf("AMZN", "Surround Sound"))
            formatToken("{[Custom Formats]}", values) shouldBe "[AMZN Surround Sound]"
            formatToken("{Custom Formats:-AMZN}", values) shouldBe "Surround Sound"
            formatToken("{Custom Format:amzn}", values) shouldBe "AMZN"
            formatToken("{Custom Format:300}", values) shouldBe ""
        }

        test("corrections and qualities have the usual names") {
            fun format(
                quality: Quality,
                revision: Revision = Revision(),
            ): String = formatToken("{Quality Full}", movie.copy(quality = quality, revision = revision))
            val web = Quality(Resolution.P1080, ReleaseSource.WEB_DL)
            val remux = Quality(Resolution.P2160, ReleaseSource.BLURAY, QualityModifier.REMUX)
            format(web, Revision(2)) shouldBe "WEBDL-1080p Proper"
            format(web, Revision(1, real = 1)) shouldBe "WEBDL-1080p REAL"
            format(remux) shouldBe "Remux-2160p"
            format(Quality(source = ReleaseSource.DVD)) shouldBe "DVD"
            format(Quality(Resolution.P720)) shouldBe "720p"
            val anime = show.copy(revision = Revision(2))
            formatEpisode("{absolute:00} {Quality Full}", anime, kind = FileNameKind.ANIME_EPISODE_FILE) shouldBe "12 HDTV-720p v2"
            formatEpisode("{season}x{episode:00} {Quality Full}", show.copy(quality = remux)) shouldBe "1x02 Bluray-2160p Remux"
        }

        test("a length cuts the end or the start") {
            formatEpisode("S{season:00}E{episode:00} - {Episode Title:10}") shouldBe "S01E02 - Diversi"
            formatEpisode("S{season:00}E{episode:00} - {Episode Title:10} x") shouldBe "S01E02 - Diversi... x"
            formatEpisode("S{season:00}E{episode:00} - {Episode Title:-10}") shouldBe "S01E02 - ...ity Day"
            formatEpisode("S{season:00}E{episode:00} - {Episode Title:90}") shouldBe "S01E02 - Diversity Day"
        }

        test("each style of several episodes") {
            fun format(
                style: EpisodeStyle,
                values: FileNameValues = show.withEpisodes(1, 2, 3),
                pattern: String = "{Series Year} S{season:00}E{episode:00}",
            ): String = formatEpisode(pattern, values, FileNameOptions(episodeStyle = style)).removePrefix("2005 ")
            EpisodeStyle.entries.associateWith { format(it) } shouldBe mapOf(
                EpisodeStyle.EXTEND to "S01E01-02-03",
                EpisodeStyle.DUPLICATE to "S01E01.S01E02.S01E03",
                EpisodeStyle.REPEAT to "S01E01E02E03",
                EpisodeStyle.SCENE to "S01E01-E02-E03",
                EpisodeStyle.RANGE to "S01E01-03",
                EpisodeStyle.PREFIXED_RANGE to "S01E01-E03",
            )
            // Episode 2 isn't in the file, and the scanner must not see a range either.
            val gap = show.withEpisodes(1, 3)
            EpisodeStyle.entries.forEach { format(it, gap) shouldBe "S01E01E03" }
            format(EpisodeStyle.PREFIXED_RANGE, show.withEpisodes(1, 4, 5)) shouldBe "S01E01E04E05"
            format(EpisodeStyle.RANGE, gap, "Season {season} Episode {episode}") shouldBe "Season 1 Episode 1+3"
            format(EpisodeStyle.RANGE, gap, "{absolute:000}") shouldBe "011+013"
            listOf("S01E01E03", "Season 1 Episode 1+3", "The Office - 011+013").forEach { name ->
                TvFileNameParser()
                    .parseFileName(Path("$name.mkv"))
                    .shouldBeInstanceOf<ParsedFileNameResult.Tv.EpisodeFile>()
                    .lastEpisodeNumber
                    .shouldBeNull()
            }
            format(EpisodeStyle.REPEAT, pattern = "{season}x{episode:00}") shouldBe "1x01x02x03"
            format(EpisodeStyle.REPEAT, pattern = "Season {season} Episode {episode}") shouldBe "Season 1 Episode 1-2-3"
            format(EpisodeStyle.SCENE, pattern = "{absolute:000}") shouldBe "011-013"
        }

        test("titles of several episodes are joined") {
            fun format(vararg titles: String?): String =
                formatEpisode(
                    "S{season}E{episode} {Episode Title}",
                    show.copy(episodes = EpisodeValues(1, null, titles.mapIndexed { index, title -> EpisodeValue(index + 1, title) })),
                ).substringAfter(' ', "")
            format("Secrets", "Lies") shouldBe "Secrets + Lies"
            format("Pilot (1)", "Pilot (2)") shouldBe "Pilot"
            format("Pilot, Part 1", "Pilot, Part 2") shouldBe "Pilot"
            format("Pilot (1)", "Other (2)") shouldBe "Pilot (1) + Other (2)"
            format("Secrets", null) shouldBe "Secrets"
            format("Pilot (1)") shouldBe "Pilot (1)"
        }

        test("each replacement of colons") {
            fun format(style: ColonStyle): String =
                parse("{Movie Title} {Release Year}").format(movie.copy(title = "A: B:C"), FileNameOptions(colonStyle = style))
            ColonStyle.entries.associateWith(::format) shouldBe mapOf(
                ColonStyle.DELETE to "A BC 2009",
                ColonStyle.DASH to "A- B-C 2009",
                ColonStyle.SPACE_DASH to "A - B -C 2009",
                ColonStyle.SPACE_DASH_SPACE to "A - B - C 2009",
                ColonStyle.SMART to "A - B-C 2009",
            )
        }

        test("the result can be used on Windows") {
            fun format(title: String): String = parse("{Movie Title}/{Movie Title} ({Release Year})").format(movie.copy(title = title))
            format("Face/Off\\On") shouldBe "Face-Off-On/Face-Off-On (2009)"
            format("What? <\"Now\"> | Then*\u0000\n") shouldBe "What 'Now' - Then/What 'Now' - Then- (2009)"
            format("CON") shouldBe "CON_/CON (2009)"
            format("nul.name").substringBefore('/') shouldBe "nul_.name"
            format("Console").substringBefore('/') shouldBe "Console"
            format("Wait...").substringBefore('/') shouldBe "Wait"
            // Neither leaves the folder nor makes one without a name.
            format("..") shouldBe "(2009)"
            format("???") shouldBe "(2009)"
        }

        test("slashes in the pattern make folders") {
            val pattern = parse("Season {season:00}\\{Series Title}/{season}x{episode:00}", FileNameKind.EPISODE_FILE)
            pattern.format(show) shouldBe "Season 01/The Office (US)/1x02"
        }

        test("long names lose the title of the episode first") {
            val pattern = parse("{Series Title} - S{season:00}E{episode:00} - {Episode Title} [{Quality Title}]", FileNameKind.EPISODE_FILE)

            fun format(
                title: String,
                episodeTitle: String,
                options: FileNameOptions = FileNameOptions(),
            ): String =
                pattern
                    .format(show.copy(title = title, episodes = EpisodeValues(1, null, listOf(EpisodeValue(2, episodeTitle)))), options)
                    .also { it.toByteArray().size shouldBeLessThanOrEqual options.maximumBytes - options.reservedBytes }

            val long = format("Show", "ä".repeat(300))
            long shouldStartWith "Show - S01E02 - ää"
            long shouldEndWith "ä... [HDTV-720p]"
            long.toByteArray().size shouldBe 239
            format("Show", "😀".repeat(100), FileNameOptions(reservedBytes = 4)) shouldNotContain "\uFFFD"

            val both = format("x".repeat(300), "Title")
            both shouldNotContain "Title"
            both shouldContain "x... - S01E02"
            both shouldEndWith "[HDTV-720p]"

            format("Show", "Title", FileNameOptions(maximumBytes = 10)) shouldBe "Show - S01"
        }

        test("episodes without a date or absolute number get a name with their episode") {
            val values = show.copy(episodes = EpisodeValues(1, null, listOf(EpisodeValue(2, "Pilot"))))
            formatEpisode("{Series Year} {Air-Date}", values, kind = FileNameKind.DAILY_EPISODE_FILE) shouldBe
                "The Office (US) - S01E02 - Pilot"
            formatEpisode("{Series Year} {absolute:000}", values, kind = FileNameKind.ANIME_EPISODE_FILE) shouldBe
                "The Office (US) - S01E02 - Pilot"
            parse("{Original Title}").format(FileNameValues("Movie", year = 2000)) shouldBe "Movie (2000)"
        }

        test("a date only names the episodes that all aired on it") {
            fun name(vararg dates: LocalDate?): String {
                val episodes = dates.mapIndexed { index, date -> EpisodeValue(index + 2, "Pilot", date) }
                val values = show.copy(episodes = EpisodeValues(1, null, episodes))
                return formatEpisode("{Series Title} - {Air-Date}", values, kind = FileNameKind.DAILY_EPISODE_FILE)
            }
            val date = LocalDate(2005, 3, 29)
            name(date, date) shouldBe "The Office (US) - 2005-03-29"
            name(date, LocalDate(2005, 3, 30)) shouldStartWith "The Office (US) - S01E02-E03"
            name(date, null) shouldStartWith "The Office (US) - S01E02-E03"
        }

        test("mistakes are named with their place") {
            problems(" ") shouldBe listOf(FileNamePatternProblem(Kind.EMPTY))
            problems("{Movie Title} {Movie Yaer} {foo}") shouldBe listOf(
                FileNamePatternProblem(Kind.UNKNOWN_TOKEN, "{Movie Yaer}", 14),
                FileNamePatternProblem(Kind.UNKNOWN_TOKEN, "{foo}", 27),
            )
            problems("{Movie Title:abc} {Release Year:4}").map { it.kind to it.text } shouldBe listOf(
                Kind.UNKNOWN_TOKEN to "{Movie Title:abc}",
                Kind.UNKNOWN_TOKEN to "{Release Year:4}",
            )
            problems("{Movie Title} ({Release Year}) {Episode Title}") shouldBe
                listOf(FileNamePatternProblem(Kind.TOKEN_NOT_ALLOWED, "{Episode Title}", 31))
            problems("{Movie Title} {Quality Full}", FileNameKind.MOVIE_FOLDER).single().kind shouldBe Kind.TOKEN_NOT_ALLOWED
            problems("{Movie Title} {Release Year").single() shouldBe FileNamePatternProblem(Kind.UNCLOSED_BRACE, "{Release Year", 14)
            problems("{Movie Title}: {Release Year}").single() shouldBe FileNamePatternProblem(Kind.CHARACTER_NOT_ALLOWED, ":", 13)
            problems("{Movie Title} {Release Year}}").single() shouldBe FileNamePatternProblem(Kind.CHARACTER_NOT_ALLOWED, "}", 28)
        }

        test("a name must say what it is") {
            problems("{Movie Title}").single().kind shouldBe Kind.MISSING_TITLE_OR_YEAR
            problems("{Movie Title} ({Release Year})/{Quality Full}").single().kind shouldBe Kind.MISSING_TITLE_OR_YEAR
            problems("Shows", FileNameKind.SHOW_FOLDER).single().kind shouldBe Kind.MISSING_TITLE_OR_YEAR
            problems("Season", FileNameKind.SEASON_FOLDER).single().kind shouldBe Kind.MISSING_SEASON
            problems("{Series Title}", FileNameKind.EPISODE_FILE).single().kind shouldBe Kind.MISSING_EPISODE
            problems("{Series Title} {episode:00}", FileNameKind.EPISODE_FILE).single().kind shouldBe Kind.MISSING_EPISODE
            parse("{Original Title}")
            parse("{Series Title}", FileNameKind.SHOW_FOLDER)
            parse("{Air-Date}", FileNameKind.DAILY_EPISODE_FILE)
        }

        fun parserOf(kind: FileNameKind) = if (kind.isMovie) MovieFileNameParser() else TvFileNameParser()

        test("the library reads every name of the suggested patterns") {
            defaultFileNamePatterns.keys shouldBe FileNameKind.entries.toSet()
            for ((kind, text) in defaultFileNamePatterns) {
                for (style in EpisodeStyle.entries) {
                    val previews = parse(text, kind).preview(parserOf(kind), FileNameOptions(episodeStyle = style))
                    previews.filterNot { it.isReadable } shouldBe emptyList()
                }
            }
            parse(defaultFileNamePatterns.getValue(FileNameKind.MOVIE_FILE)).preview(MovieFileNameParser()).map { it.name } shouldBe listOf(
                "Alien (1979) - 1080p",
                "Alien (1979) {edition-Director's Cut} - 1080p",
                "Mission - Impossible (1996) - 1080p",
                "Alien (1979)",
            )
        }

        test("the library reads names with everything in them") {
            val details = "{[Custom Formats]}{[Quality Full]}{[MediaInfo AudioCodec}{ MediaInfo AudioChannels]}" +
                "{[MediaInfo VideoDynamicRangeType]}{[MediaInfo VideoCodec]}{-Release Group}"
            val dottedDetails = "{.Quality.Full}{.MediaInfo.AudioCodec}{.MediaInfo.AudioChannels}{.MediaInfo.VideoCodec}{-Release Group}"
            val patterns = listOf(
                FileNameKind.MOVIE_FOLDER to "{Movie CleanTitle} ({Release Year}) [tmdbid-{TmdbId}]",
                FileNameKind.MOVIE_FILE to "{Movie CleanTitle} {(Release Year)} {imdb-{ImdbId}} - {edition-{Edition Tags}} $details",
                FileNameKind.MOVIE_FILE to "{Movie.CleanTitle}{.Release.Year}{.Edition.Tags}$dottedDetails",
                FileNameKind.SHOW_FOLDER to "{Series TitleYear} {tvdb-{TvdbId}}",
                FileNameKind.SEASON_FOLDER to "S{season:00}",
                FileNameKind.EPISODE_FILE to "{Series CleanTitle} - S{season:00}E{episode:00} - {Episode CleanTitle:90} $details",
                FileNameKind.EPISODE_FILE to "{Series.CleanTitleYear}.S{season:00}E{episode:00}{.Episode.CleanTitle}$dottedDetails",
                FileNameKind.EPISODE_FILE to "{season}x{episode:00} - {Episode Title}",
                FileNameKind.DAILY_EPISODE_FILE to "{Series Title} - {Air.Date} - {Episode Title} $details",
                FileNameKind.ANIME_EPISODE_FILE to "{Series Title} - {absolute:000} - {Episode Title} $details",
            )
            for ((kind, text) in patterns) {
                parse(text, kind).preview(parserOf(kind)).filterNot { it.isReadable } shouldBe emptyList()
            }
        }

        test("names that the library doesn't understand are found") {
            val pattern = parse("{Series Title} {season:00}-{episode:00}", FileNameKind.EPISODE_FILE)
            pattern.preview(TvFileNameParser()).none { it.isReadable } shouldBe true
            isReadable("Alien (1986)", FileNameKind.MOVIE_FILE, FileNameValues("Alien", year = 1979), MovieFileNameParser()) shouldBe false
            isReadable("Aliens (1979)", FileNameKind.MOVIE_FILE, FileNameValues("Alien", year = 1979), MovieFileNameParser()) shouldBe false
        }

        test("dots in the name of a show aren't an extension") {
            val values = FileNameValues("Mr. Robot", year = 2015, episodes = show.episodes)
            isReadable("Mr. Robot (2015)", FileNameKind.SHOW_FOLDER, values, TvFileNameParser()) shouldBe true
        }
    })
