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

import anystream.models.BonusFile
import anystream.models.CastCredit
import anystream.models.CollectionId
import anystream.models.CreditJob
import anystream.models.CrewCredit
import anystream.models.Episode
import anystream.models.ExtraType
import anystream.models.MediaExtras
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.MovieCollection
import anystream.models.Person
import anystream.models.Rating
import anystream.models.RelatedTitles
import anystream.models.ShowStatus
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.TagId
import anystream.models.TvNetwork
import anystream.models.TvShow
import anystream.models.api.EpisodeOrderSource
import anystream.models.api.EpisodeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.toMediaItem
import anystream.presentation.episode
import anystream.presentation.link
import anystream.presentation.season
import anystream.presentation.seasonResponse
import anystream.presentation.show
import anystream.presentation.watched
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private fun movie(
    id: String,
    tmdbRating: Int? = null,
    runtime: Duration = 117.minutes,
    releaseDate: Instant = Instant.parse("1979-05-25T00:00:00Z"),
) = Movie(
    id = MetadataId(id),
    title = id,
    overview = "",
    tmdbId = 1,
    imdbId = null,
    runtime = runtime,
    releaseDate = releaseDate,
    createdAt = Instant.fromEpochSeconds(0),
    tmdbRating = tmdbRating,
    contentRating = "R",
)

private fun person(name: String) = Person(TagId(name), name, null)

private fun stream(
    type: StreamEncodingType,
    codec: String,
    file: String = "a",
    width: Int? = null,
    height: Int? = null,
    colorTransfer: String? = null,
    language: String? = null,
    channels: Int? = null,
) = StreamEncoding(
    id = StreamEncodingId("$file-$codec-$language"),
    codecName = codec,
    type = type,
    width = width,
    height = height,
    colorTransfer = colorTransfer,
    language = language,
    channels = channels,
    duration = 45.minutes,
    mediaLinkId = MediaLinkId(file),
    default = false,
)

class MediaDetailsModelTest :
    FunSpec({
        test("a movie of an older server shows only what is known") {
            val details = MovieResponse(movie("Alien", tmdbRating = 0)).toDetails()
            details.facts shouldContainExactly listOf("1979", "1 hr 57 min", "R")
            details.information shouldContainExactly listOf("Release date" to "May 25, 1979")
            details.ratings.shouldBeEmpty()
            details.people.shouldBeEmpty()
            details.files.shouldBeEmpty()
            details.trailerUrl.shouldBeNull()
            details.collection.shouldBeNull()
            details.related.shouldBeNull()
        }

        test("ratings are shown in the scale of their site and TMDB only once") {
            fun ratings(vararg ratings: Rating) =
                MovieResponse(movie("Alien", tmdbRating = 81), extras = MediaExtras(ratings = ratings.toList()))
                    .toDetails()
                    .ratings
                    .map { "${it.source} ${it.value}" }

            ratings() shouldContainExactly listOf("TMDB 81%")
            ratings(
                Rating("imdb", 8.5),
                Rating("tmdb", 8.16),
                Rating("metacritic", 89.0),
                Rating("rottentomatoes", 93.0),
                Rating("letterboxd", 4.3),
                Rating("unrated", 0.0),
            ) shouldContainExactly listOf("IMDb 8.5", "TMDB 82%", "Metacritic 89", "Rotten Tomatoes 93%", "Letterboxd 4.3")
        }

        test("only ids of videos lead to a trailer") {
            fun trailer(id: String) = MovieResponse(movie("Alien"), extras = MediaExtras(trailerId = id)).toDetails().trailerUrl

            trailer("LjLamj-b0I8") shouldBe "https://www.youtube.com/watch?v=LjLamj-b0I8"
            trailer("x&list=1").shouldBeNull()
            trailer("").shouldBeNull()
        }

        test("a title isn't part of its own collection and related titles") {
            val extras = MediaExtras(
                collection = MovieCollection(CollectionId("c"), "Alien Collection", listOf(movie("Alien"), movie("Aliens"))),
                related = RelatedTitles(movies = listOf(movie("Alien"), movie("The Thing")), tvShows = listOf(show("Raised by Wolves"))),
            )
            val details = MovieResponse(movie("Alien"), extras = extras).toDetails()
            details.collection?.titles?.map { it.name } shouldBe listOf("Aliens")
            details.related?.titles?.map { it.name } shouldBe listOf("The Thing", "Raised by Wolves")

            val alone = MediaExtras(collection = MovieCollection(CollectionId("c"), "Alien Collection", listOf(movie("Alien"))))
            MovieResponse(movie("Alien"), extras = alone).toDetails().collection.shouldBeNull()
        }

        test("people are listed once with all their roles") {
            val details = MovieResponse(
                movie("Movie"),
                cast = listOf(
                    CastCredit(person("Second"), "", 2),
                    CastCredit(person("First"), "Twin A", 1),
                    CastCredit(person("First"), "Twin B", 3),
                ),
                crew = listOf(
                    CrewCredit(person("Writer"), CreditJob.WRITER),
                    CrewCredit(person("First"), CreditJob.DIRECTOR),
                    CrewCredit(person("Other"), CreditJob.DIRECTOR),
                ),
            ).toDetails()
            details.people.map { it.person.name to it.role } shouldContainExactly listOf(
                "First" to "Twin A, Twin B, Director",
                "Second" to "",
                "Other" to "Director",
                "Writer" to "Writer",
            )
            details.credits shouldContainExactly listOf("Directed by First & Other")
        }

        fun PersonModel.line() = "${person.name}${language?.let { " (${it.label})" }.orEmpty()}: $role"

        fun cards(vararg cast: CastCredit) = people(cast.toList(), emptyList()).map { it.line() }

        fun voice(
            name: String,
            character: String,
            order: Int,
            language: String,
            vararg ids: Int,
        ) = CastCredit(person(name), character, order, language, ids.map(Int::toString))

        test("the voices of a character are next to each other, the original first") {
            val people = people(
                listOf(
                    CastCredit(person("Narrator"), "Himself", 1),
                    voice("Haru", "Aki", 0, "ja", 1),
                    voice("Dana", "Aki", 0, "en", 1),
                    voice("Yuki", "Ren / Sora", 2, "ko", 2, 3),
                    voice("Marcus", "Ren", 2, "zh", 2),
                    voice("Lena", "Mayor (voice)", 3, "pt"),
                ),
                listOf(CrewCredit(person("Haru"), CreditJob.DIRECTOR)),
            )
            people.map { it.line() } shouldContainExactly listOf(
                "Haru (JP): Aki",
                "Dana (EN): Aki",
                "Narrator: Himself",
                "Yuki (KR): Ren",
                "Marcus (CN): Ren",
                "Yuki (KR): Sora",
                "Lena (PT): Mayor",
                "Haru: Director",
            )
            people.map { it.startsGroup } shouldContainExactly listOf(false, false, true, true, false, true, true, true)
            people.map { it.spokenName }.take(3) shouldContainExactly listOf("Haru, Japanese", "Dana, English", "Narrator")
            people.map { it.key }.distinct().size shouldBe people.size
        }

        test("one person with several characters, and one whose character isn't known") {
            cards(
                voice("Haru", "Aki / Ren", 0, "ja", 1, 2),
                voice("Dana", "", 1, "xx"),
            ) shouldContainExactly listOf("Haru (JP): Aki / Ren", "Dana (XX): ")
        }

        test("characters with the same voices are one pair, others with one of them have their own") {
            cards(
                voice("Haru", "Aki", 0, "ja", 1),
                voice("Haru", "Ren", 1, "ja", 2),
                voice("Haru", "Sora", 2, "ja", 3),
                voice("Dana", "Aki", 0, "en", 1),
                voice("Dana", "Ren", 1, "en", 2),
                voice("Lena", "Sora", 2, "en", 3),
            ) shouldContainExactly listOf("Haru (JP): Aki, Ren", "Dana (EN): Aki, Ren", "Haru (JP): Sora", "Lena (EN): Sora")
        }

        test("a pair has the plain name of the character and who speaks it most of the time, the others come after all pairs") {
            cards(
                voice("Mayumi Tanaka", "Monkey D. Luffy (voice)", 0, "ja", 40),
                voice("Kazuya Nakai", "Roronoa Zoro (voice)", 1, "ja", 62),
                voice("Megumi Urawa", "Roronoa Zoro (Young)", 1, "ja", 62),
                voice("Brina Palencia", "Roronoa Zoro (Young) / Tony Tony Chopper", 1, "en", 62, 309),
                voice("Christopher Sabat", "Roronoa Zoro", 1, "en", 62),
                voice("Hiroaki Hirata", "Sanji (voice)", 4, "ja", 305),
                voice("Ikue Otani", "Tony Tony Chopper (voice)", 5, "ja", 305, 309),
                voice("Kazue Ikura", "Tony Tony Chopper (eps 254-264)", 5, "ja", 309),
                voice("Daisuke Sakaguchi", "Ace Portgas (Young)", 35, "ja", 2072),
                voice("Toshio Furukawa", "Ace Portgas", 35, "ja", 2072),
                voice("Dwayne Tan", "Ace Portgas / Bentham", 7, "en", 2072, 4875),
                voice("Travis Willingham", "Ace Portgas", 35, "en", 2072),
                voice("Nobunaga Shimazaki", "Shanks (Young; eps 959-)", 36, "ja", 727),
            ) shouldContainExactly listOf(
                "Mayumi Tanaka (JP): Monkey D. Luffy",
                "Kazuya Nakai (JP): Roronoa Zoro",
                "Christopher Sabat (EN): Roronoa Zoro",
                "Hiroaki Hirata (JP): Sanji",
                "Ikue Otani (JP): Tony Tony Chopper",
                "Brina Palencia (EN): Tony Tony Chopper",
                "Dwayne Tan (EN): Bentham",
                "Toshio Furukawa (JP): Ace Portgas",
                "Travis Willingham (EN): Ace Portgas",
                "Nobunaga Shimazaki (JP): Shanks",
                "Megumi Urawa (JP): Roronoa Zoro (Young)",
                "Brina Palencia (EN): Roronoa Zoro (Young)",
                "Ikue Otani (JP): Sanji",
                "Kazue Ikura (JP): Tony Tony Chopper (eps 254-264)",
                "Daisuke Sakaguchi (JP): Ace Portgas (Young)",
                "Dwayne Tan (EN): Ace Portgas",
            )
        }

        test("further voices have one card with all of their characters, before those without a language") {
            val cast = listOf(
                voice("Haru", "Aki", 0, "ja", 1),
                voice("Haru", "Aki (Young)", 0, "ja", 1),
                voice("Dana", "Aki", 0, "en", 1),
                voice("Lena", "Aki (eps 1-52)", 0, "en", 1),
                voice("Yuki", "Ren", 2, "ja", 2),
                voice("Marcus", "Ren", 2, "en", 2),
                voice("Lena", "Ren (Young)", 2, "en", 2),
                voice("Lena", "Ren (Young)", 2, "ja", 2),
                CastCredit(person("Early"), "Guest", 1),
                CastCredit(person("Late"), "Guest", 2),
            )
            val people = people(cast, emptyList())
            people.map { it.line() } shouldContainExactly listOf(
                "Haru (JP): Aki",
                "Dana (EN): Aki",
                "Early: Guest",
                "Yuki (JP): Ren",
                "Marcus (EN): Ren",
                "Lena (EN): Aki (eps 1-52), Ren (Young)",
                "Lena (JP): Ren (Young)",
                "Late: Guest",
            )
            people.map { it.startsGroup } shouldContainExactly listOf(false, false, true, true, false, true, true, true)
            people.map { it.key }.distinct().size shouldBe people.size
        }

        test("names in another order than the characters aren't mixed up") {
            // Nothing says who is who.
            cards(
                voice("Mari Natsuki", "Yubaba / Zeniba (voice)", 2, "ja", 8305, 4716),
                voice("Suzanne Pleshette", "Zeniba / Yubaba", 2, "en", 8305, 4716),
            ) shouldContainExactly listOf("Mari Natsuki (JP): Yubaba / Zeniba", "Suzanne Pleshette (EN): Yubaba / Zeniba")
            // Another credit does.
            cards(
                voice("Mari Natsuki", "Yubaba / Zeniba (voice)", 2, "ja", 8305, 4716),
                voice("Somebody", "Zeniba (Young)", 2, "en", 8305),
            ) shouldContainExactly listOf("Mari Natsuki (JP): Zeniba", "Somebody (EN): Zeniba", "Mari Natsuki (JP): Yubaba")
        }

        test("two characters that can't be told apart still have cards of their own") {
            val people = people(
                listOf(
                    voice("Haru", "Aki / Ren", 0, "ja", 1, 2),
                    voice("Dana", "", 0, "en", 1),
                ),
                emptyList(),
            )
            people.map { it.line() } shouldContainExactly listOf("Haru (JP): Aki / Ren", "Dana (EN): Aki / Ren", "Haru (JP): Aki / Ren")
            people.map { it.key }.distinct().size shouldBe people.size
        }

        test("one name tells the next, and so does what credits have in common") {
            cards(
                voice("Ginzou Matsuo", "Smoker (eps 48-77)", 56, "ja", 2753),
                voice("Mahito Ooba", "Smoker (eps 78-) / Narrator", 44, "ja", 36309, 2753),
                voice("Bill Jenkins", "Marco / Narrator", 44, "en", 36309, 9323),
            ) shouldContainExactly listOf(
                "Mahito Ooba (JP): Narrator",
                "Bill Jenkins (EN): Narrator",
                "Mahito Ooba (JP): Smoker",
                "Bill Jenkins (EN): Marco",
                "Ginzou Matsuo (JP): Smoker (eps 48-77)",
            )
            cards(
                voice("Mahito Ooba", "Smoker / Narrator", 1, "ja", 36309, 2753),
                voice("Bill Jenkins", "Narrator / Marco", 1, "en", 9323, 36309),
            ).map { it.substringAfter(": ") } shouldContainExactly listOf("Narrator", "Narrator", "Smoker", "Marco")
        }

        test("a credit with fewer names than characters doesn't name the others") {
            cards(
                voice("Kazuki Yao", "Franky (voice)", 7, "ja", 64, 4875),
                voice("Patrick Seitz", "Franky", 7, "en", 64),
            ) shouldContainExactly listOf("Kazuki Yao (JP): Franky", "Patrick Seitz (EN): Franky")
            cards(
                voice("Tatsuya Gashuin", "Aogaeru (voice)", 5, "ja", 8298, 279064),
                voice("Bob Bergen", "Kaonashi", 5, "en", 8298),
            ) shouldContainExactly listOf(
                "Tatsuya Gashuin (JP): Kaonashi",
                "Bob Bergen (EN): Kaonashi",
                "Tatsuya Gashuin (JP): Aogaeru",
            )
        }

        test("people without a language only have their part between characters") {
            cards(
                voice("Rumi Hiiragi", "Chihiro (voice)", 0, "ja", 384),
                CastCredit(person("Yo Oizumi"), "Bandai Frog (voice)", 8),
                CastCredit(person("Shigeru Wakita"), "(voice)", 13),
            ) shouldContainExactly listOf("Rumi Hiiragi (JP): Chihiro", "Yo Oizumi: Bandai Frog", "Shigeru Wakita: ")
            people(listOf(CastCredit(person("Tom"), "Woody (voice)", 0), CastCredit(person("Tim"), "Buzz", 1)), emptyList()) shouldBe
                listOf(PersonModel(person("Tom"), "Woody (voice)"), PersonModel(person("Tim"), "Buzz"))
        }

        test("show details list every network in order") {
            val details = TvShowResponse(
                show("Show"),
                listOf(season(1)),
                extras = MediaExtras(network = "Max", networks = listOf(TvNetwork("Max"), TvNetwork("HBO"))),
            ).toDetails()
            details.information shouldContainExactly listOf("Networks" to "Max, HBO")
        }

        test("a show counts its regular seasons") {
            val details = TvShowResponse(
                show("Show"),
                listOf(season(0), season(1)),
                extras = MediaExtras(showStatus = ShowStatus.ENDED, network = "HBO", originalTitle = "Show"),
            ).toDetails()
            details.facts shouldContainExactly listOf("1 season")
            details.information shouldContainExactly listOf("Status" to "Ended", "Network" to "HBO")
        }

        test("the source of another episode order is credited on the show and the season") {
            val sources = listOf(
                EpisodeOrderSource("tvdb", "Metadata provided by TheTVDB.", "https://thetvdb.com/series/show"),
                EpisodeOrderSource("tmdb"),
            )
            val credit = listOf("Episode order" to "Metadata provided by TheTVDB.\nthetvdb.com/series/show\nTMDB")
            TvShowResponse(show("Show"), listOf(season(1)), orderSources = sources).toDetails().information shouldBe credit
            SeasonResponse(show("Show"), season(1), orderSources = sources).toDetails().information shouldBe credit
            SeasonResponse(show("Show"), season(1)).toDetails().information.shouldBeEmpty()
        }

        test("the source of voice actors is credited where they are") {
            val voices = listOf(CastCredit(person("Haru"), "Aki", 0, "ja", listOf("1")))
            val credit = listOf("Cast" to "Voice actors from AniList\nanilist.co")
            TvShowResponse(show("Show"), emptyList(), cast = voices).toDetails().information shouldBe credit
            val usual = listOf(CastCredit(person("Haru"), "Aki", 0))
            TvShowResponse(show("Show"), emptyList(), cast = usual).toDetails().information.shouldBeEmpty()
        }

        test("a show and a season tell when the next episode airs") {
            val response = TvShowResponse(show("Show"), emptyList(), nextAirDate = LocalDate(2026, 1, 10))

            fun facts(day: Int) = response.toDetails(LocalDate(2026, 1, day)).facts
            facts(5) shouldContainExactly listOf("Next episode on Jan 10, 2026")
            facts(9) shouldContainExactly listOf("Next episode tomorrow")
            facts(10) shouldContainExactly listOf("Next episode today")
            facts(11).shouldBeEmpty()

            val episodes = listOf(8, 9, 12, 11).mapIndexed { index, day ->
                episode(1, index + 1, airDate = LocalDate(2026, 1, day).atStartOfDayIn(TimeZone.UTC))
            }
            val loaded = SeasonResponse(show("Show"), season(1), episodes, mapOf(episodes[1].id to link(episodes[1])))
            loaded.toDetails(LocalDate(2026, 1, 9)).facts shouldContainExactly listOf("Next episode on Jan 11, 2026")
            loaded.toDetails(LocalDate(2026, 1, 13)).facts.shouldBeEmpty()
        }

        test("what isn't out yet tells when it can be seen") {
            val today = LocalDate(2026, 1, 9)

            fun airDate(day: Int) = LocalDate(2026, 1, day).atStartOfDayIn(TimeZone.UTC)

            fun details(day: Int) = EpisodeResponse(episode(1, 1, airDate = airDate(day)), show("Show")).toDetails(today)
            details(12).upcoming shouldBe "Airs on Jan 12, 2026"
            details(12).facts.shouldBeEmpty()
            details(10).upcoming shouldBe "Airs tomorrow"
            details(9).upcoming shouldBe "Airs today"
            details(8).upcoming.shouldBeNull()
            details(8).facts shouldContainExactly listOf("Jan 8, 2026")

            val early = episode(1, 1, airDate = airDate(12))
            EpisodeResponse(early, show("Show"), mediaLinks = listOf(link(early))).toDetails(today).run {
                upcoming.shouldBeNull()
                facts shouldContainExactly listOf("Jan 12, 2026")
            }
            MovieResponse(movie("Alien", releaseDate = airDate(12))).toDetails(today).upcoming shouldBe "Comes out on Jan 12, 2026"
            val show = TvShow(MetadataId("show"), "Show", tmdbId = 1, overview = "", firstAirDate = airDate(12), createdAt = airDate(1))
            TvShowResponse(show, emptyList(), nextAirDate = LocalDate(2026, 1, 12))
                .toDetails(today)
                .run {
                    upcoming shouldBe "Starts on Jan 12, 2026"
                    facts shouldContainExactly listOf("2026")
                }
        }

        test("tracks show what their title repeats only once") {
            fun track(
                title: String?,
                type: StreamEncodingType = StreamEncodingType.AUDIO,
                isDefault: Boolean = false,
            ) = listOf(stream(type, "dts", language = "eng", channels = 8).copy(title = title, default = isDefault)).toTracks(type).single()
            track(null) shouldBe TrackModel("English", "DTS 7.1")
            track("English", isDefault = true) shouldBe TrackModel("English", "Default · DTS 7.1")
            track("DTS-HD MA 7.1 @ 4600 kbps") shouldBe TrackModel("English", "DTS-HD MA 7.1 @ 4600 kbps")
            track("Commentary") shouldBe TrackModel("English", "DTS 7.1 · Commentary")
            track("SDH", StreamEncodingType.SUBTITLE) shouldBe TrackModel("English", "SDH")

            fun shown(count: Int) = List(count) { TrackModel("$it") }.firstTracks().size
            listOf(3, 5, 6, 30).map(::shown) shouldContainExactly listOf(3, 5, 4, 4)
        }

        test("files tell what sets them apart") {
            val episode = episode(0, 1)
            val details = EpisodeResponse(
                episode = episode,
                show = show("Show"),
                mediaLinks = listOf(
                    link(episode, "a").copy(filePath = "/media/a.mkv", sizeBytes = 12_440_000_000),
                    link(episode, "b").copy(filePath = "C:\\media\\b.mp4", sizeBytes = 0),
                ),
                streamEncodings = mapOf(
                    MediaLinkId("a") to listOf(
                        // Without the bars.
                        stream(StreamEncodingType.VIDEO, "hevc", width = 3840, height = 1600, colorTransfer = "smpte2084"),
                        stream(StreamEncodingType.AUDIO, "eac3", language = "eng", channels = 6),
                        stream(StreamEncodingType.SUBTITLE, "subrip", language = "ger"),
                    ),
                ),
            ).toDetails()
            details.seasonTitle shouldBe "Specials"
            details.episodeLabel shouldBe "Episode 1"
            details.name shouldBe "Episode 1"
            details.facts shouldContainExactly listOf("45 min")
            val (first, second) = details.files
            first.label shouldBe "4K HDR · HEVC · 12.4 GB"
            first.resolution shouldBe "4K HDR"
            first.badges shouldContainExactly listOf("4K", "HDR", "5.1")
            first.video shouldContainExactly listOf(TrackModel("4K HDR", "HEVC · 3840×1600"))
            first.audio.single() shouldBe TrackModel("English", "Dolby Digital Plus 5.1")
            first.subtitles shouldContainExactly listOf(TrackModel("German"))
            second.label shouldBe "b.mp4"
            second.resolution.shouldBeNull()
            second.badges.shouldBeEmpty()
        }

        test("a page is named after its title, season or episode") {
            fun nameOf(name: String): String {
                val episode = Episode(MetadataId("episode"), MetadataId("show"), MetadataId("season"), name, 0, "", null, 2, 1, null)
                return EpisodeResponse(episode, show("Show")).toDetails().name
            }

            nameOf("Pilot") shouldBe "Pilot"
            nameOf(" ") shouldBe "Episode 2"
            seasonResponse(1).toDetails().name shouldBe "Season 1"
            SeasonResponse(show("Show"), season(17, "Blood War")).toDetails().name shouldBe "Season 17 · Blood War"
            MovieResponse(movie("Alien")).toDetails().name shouldBe "Alien"
        }

        test("versions are named by their edition, and extras by their type") {
            val episode = episode(1, 1)
            val files = EpisodeResponse(
                episode = episode,
                show = show("Show"),
                mediaLinks = listOf(
                    link(episode, "a").copy(sizeBytes = 2_000_000_000, versionLabel = "Colorized"),
                    link(episode, "b").copy(sizeBytes = 2_000_000_000, edition = "Director's Cut"),
                ),
            ).toDetails().files
            files.map { it.fullLabel } shouldContainExactly listOf("Colorized · 2 GB", "Director's Cut · 2 GB")
            files.map { it.label } shouldContainExactly listOf("Colorized · 2 GB", "2 GB")

            fun summary(
                title: String,
                type: ExtraType?,
                runtime: Duration? = null,
            ) = BonusFile(MediaLinkId("extra"), title, type, runtime).summary
            summary("The cast", ExtraType.INTERVIEW, 12.minutes) shouldBe "Interview · 12 min"
            summary("Trailer", ExtraType.TRAILER, 30.seconds) shouldBe "Less than a minute"
            summary("New", type = null) shouldBe ""
        }

        test("the chosen file is played from its own position") {
            val episode = episode(1, 1)
            val response = EpisodeResponse(
                episode = episode,
                show = show("Show"),
                mediaLinks = listOf(link(episode, "a"), link(episode, "b")),
                playbackState = watched(episode, 10.minutes, mediaLinkId = MediaLinkId("a")),
            )
            response.toPlayModel()?.resumedId shouldBe episode.id
            val other = response.toPlayModel(fileId = MediaLinkId("b"))
            other?.mediaLinkId shouldBe MediaLinkId("b")
            other?.label shouldBe "Play"
            other?.resumedId.shouldBeNull()
            response.toPlayModel(fileId = MediaLinkId("gone"))?.mediaLinkId shouldBe MediaLinkId("a")
        }

        test("a file with several episodes names the others, and all of them while it is played") {
            val episodes = listOf(episode(1, 1), episode(1, 2), episode(1, 3))
            val response = EpisodeResponse(episodes[1], show("show"), fileEpisodes = episodes)
            response.toDetails().information shouldContainExactly
                listOf("In the same file" to "Episode 1 - Episode 1\nEpisode 3 - Episode 3")
            response.toMediaItem(concise = true).subtitle2 shouldBe "E1-E3 - Episode 1 / Episode 2 / Episode 3"

            val single = EpisodeResponse(episodes[1], show("show"))
            single.toDetails().information.shouldBeEmpty()
            single.toMediaItem(concise = true).subtitle2 shouldBe "E2 - Episode 2"
        }
    })
