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
package anystream.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.downloads.DownloadActionModel
import anystream.presentation.media.FileModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.PersonModel
import anystream.presentation.media.SeasonEpisodesModel
import anystream.presentation.media.TrackModel
import anystream.presentation.media.VoiceLanguage
import anystream.ui.media.MediaScreen
import anystream.ui.settings.pages.textsOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

private val seasons = (1..2).map { number ->
    TvSeason(MetadataId("season $number"), "Season $number", overview = "", seasonNumber = number, airDate = null, tmdbId = null)
}

private val download = DownloadActionModel("Download", isStarted = false, isComplete = false, onClick = {})

private val showModel = (seasonModel.response as SeasonResponse).show.let { show: TvShow ->
    MediaScreenModel.Loaded(
        response = TvShowResponse(show, seasons),
        menuOptions = emptyList(),
        play = seasonModel.play,
        seasons = seasons,
        seasonEpisodes = SeasonEpisodesModel(seasons.first(), seasonModel.episodes),
        isWatched = false,
        onSetWatched = { _, _ -> },
    )
}

private val voices = listOf(
    Triple("Haru Sano", "JP", "Japanese"),
    Triple("Lena Alexandra Montgomery-Ford", "DE", "German"),
).map { (name, label, language) ->
    PersonModel(Person(TagId(name.substringBefore(' ')), name, tmdbId = null), "Aki Morita", VoiceLanguage(label, language))
}

private fun phone(content: @Composable () -> Unit) =
    ScreenFixture(390, 844, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

class MediaScreenTest :
    FunSpec({
        test("the episodes of a show load once the page is open, and another season is chosen above them") {
            var shown = 0
            val selected = mutableListOf<MetadataId>()
            val loading = SeasonEpisodesModel(seasons.first(), onSelect = { selected += it }, onShown = { shown++ })
            var model by mutableStateOf(showModel.copy(seasonEpisodes = loading))
            phone { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                shown shouldBe 1
                model = showModel.copy(seasonEpisodes = loading.copy(episodes = seasonModel.episodes.take(2)))
                screen.advance(500.milliseconds)
                shown shouldBe 1
                screen.names shouldContain "1. Episode name 1"
                screen.names shouldContain "2 episodes"
                screen.click("Season 1")
                screen.click("Season 2")
                selected shouldBe listOf(MetadataId("season 2"))
            }
        }

        test("the page of a season is opened from its show, also when it is the only one") {
            listOf(seasons, seasons.take(1)).forEach { shown ->
                val opened = mutableListOf<MetadataId>()
                phone { MediaScreen(showModel.copy(seasons = shown), {}, { opened += it }, {}, {}) }.use { screen ->
                    screen.click("Season 1")
                    screen.click("Open season")
                    opened shouldBe listOf(MetadataId("season 1"))
                }
            }
        }

        test("seasons have their number and name") {
            val named = TvSeason(MetadataId("season 2"), "Blood War", overview = "", seasonNumber = 2, airDate = null, tmdbId = null)
            val shown = showModel.copy(
                seasons = listOf(seasons.first(), named),
                seasonEpisodes = SeasonEpisodesModel(named, seasonModel.episodes),
            )
            phone { MediaScreen(shown, {}, {}, {}, {}) }.use { screen ->
                screen.click("Season 2 · Blood War")
                screen.names shouldContain "Season 1"
            }
        }

        test("a season that failed to load can be tried again") {
            var retries = 0
            val failed = SeasonEpisodesModel(seasons.first(), hasFailed = true, onRetry = { retries++ })
            phone { MediaScreen(showModel.copy(seasonEpisodes = failed), {}, {}, {}, {}) }.use { screen ->
                screen.names shouldContain "Couldn't load the episodes."
                screen.click("Try again")
                retries shouldBe 1
            }
        }

        test("keys reach the play button inside of an episode") {
            var played: MediaLinkId? = null
            ScreenFixture(isTelevision = false) { MediaScreen(seasonModel, { played = it }, {}, {}, {}) }.use { screen ->
                screen.moveTo("1. Episode name 1", Key.DirectionDown)
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Play episode 1: Episode name 1"
                screen.press(Key.DirectionCenter)
                played shouldBe MediaLinkId("e1")
                screen.press(Key.DirectionLeft)
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "2. Episode name 2"
            }
        }

        test("only the most important actions have a button, the others are in the menu") {
            val file = FileModel(MediaLinkId("file"), "movie.mkv", "4K", emptyList(), emptyList(), emptyList())
            val model = movieModel.copy(
                isInWatchlist = true,
                download = download,
                details = movieModel.details.copy(files = listOf(file)),
            )
            phone { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.names shouldContain "Remove from watchlist"
                screen.names shouldContain "Download"
                screen.names shouldNotContain "Mark as watched"
                screen.names shouldNotContain "4K"
                screen.click("More")
                screen.names shouldContain "Mark as watched"
                screen.click("File details")
                screen.names shouldContain "4K"
            }
        }

        test("only the first of many tracks are shown until all are asked for") {
            val audio = List(12) { TrackModel("English", "Commentary ${it + 1} · Dolby Digital 2.0") }
            val file = FileModel(MediaLinkId("file"), "movie.mkv", "4K", listOf(TrackModel("4K", "HEVC")), audio, emptyList())
            val model = movieModel.copy(details = movieModel.details.copy(files = listOf(file)))

            fun ScreenFixture.shown() = names.count { it == "English" }
            phone { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.click("More")
                screen.click("File details")
                screen.names shouldContain "Audio · 12"
                screen.shown() shouldBe 4
                screen.click("Show all 12")
                screen.shown() shouldBe 12
                screen.click("Show fewer")
                screen.shown() shouldBe 4
            }
        }

        test("the row of people is as high without a role as with a long one") {
            fun bottomOf(person: PersonModel): Float {
                val model = movieModel.copy(details = movieModel.details.copy(people = listOf(person), collection = null))
                val screens = phone { MediaScreen(model, {}, {}, {}, {}) }
                return screens.use { screen ->
                    val related = checkNotNull(model.details.related).name
                    screen.boundsOf(related).top - screen.boundsOf(person.spokenName).top
                }
            }
            val people = listOf("", "Captain", "The very best friend of the captain, Narrator, Director, Producer").map { role ->
                PersonModel(Person(TagId("person"), "Somebody", tmdbId = null), role)
            }
            (people + voices).map(::bottomOf).distinct().size shouldBe 1
        }

        test("everybody who speaks a character has a card that leads to them") {
            val model = movieModel.copy(details = movieModel.details.copy(people = voices))
            val opened = mutableListOf<TagId>()
            phone { MediaScreen(model, {}, {}, { opened += it }, {}) }.use { screen ->
                screen.textsOf("Haru Sano, Japanese") shouldContain "Aki Morita"
                screen.click("Haru Sano, Japanese")
                screen.click("Lena Alexandra Montgomery-Ford, German")
            }
            opened shouldBe listOf(TagId("Haru"), TagId("Lena"))
        }

        test("a remote control reaches both voices of a character") {
            val model = movieModel.copy(details = movieModel.details.copy(people = voices))
            val opened = mutableListOf<TagId>()
            ScreenFixture { MediaScreen(model, {}, {}, { opened += it }, {}) }.use { screen ->
                screen.moveTo("Haru Sano, Japanese", Key.DirectionDown)
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Lena Alexandra Montgomery-Ford, German"
                screen.press(Key.Enter)
            }
            opened shouldBe listOf(TagId("Lena"))
        }

        test("what airs later says so below its title") {
            val model = movieModel.copy(details = movieModel.details.copy(upcoming = "Airs tomorrow"))
            phone { MediaScreen(model, {}, {}, {}, {}) }.use { it.names shouldContain "Airs tomorrow" }
        }

        test("what was started can be marked both ways") {
            val marks = mutableListOf<Boolean>()
            val model = movieModel.copy(
                userStates = mapOf(movieModel.details.mediaId to UserMediaState(progress = 0.4f)),
                onSetWatched = { _, isWatched -> marks += isWatched },
            )
            phone { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                screen.click("Mark as watched or unwatched")
                screen.click("Mark as unwatched")
                screen.click("Mark as watched or unwatched")
                screen.click("Mark as watched")
                marks shouldBe listOf(false, true)
            }
            phone { MediaScreen(model.copy(isInWatchlist = true, download = download), {}, {}, {}, {}) }.use { screen ->
                screen.click("More")
                screen.names shouldContain "Mark as watched"
                screen.names shouldContain "Mark as unwatched"
            }
        }

        test("the button to go back stays while the page scrolls") {
            phone { MediaScreen(showModel, {}, {}, {}, {}) }.use { screen ->
                val back = screen.boundsOf("Return to previous screen")
                val play = screen.boundsOf("Play").top
                repeat(5) { screen.scrollAt(200f, 600f) }
                ("Play" !in screen.names || screen.boundsOf("Play").top < play).shouldBeTrue()
                screen.boundsOf("Return to previous screen") shouldBe back
            }
        }
    })
