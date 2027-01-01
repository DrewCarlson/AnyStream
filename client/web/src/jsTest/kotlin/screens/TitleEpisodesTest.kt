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
package anystream.screens

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.Episode
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Permission
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.EpisodeGroup
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrderSource
import anystream.models.api.EpisodeOrdersResponse
import anystream.models.api.FileDownloadResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.SeasonGroup
import anystream.models.api.SeasonGroupVersion
import anystream.models.api.SeasonGroupsResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.SeasonWanted
import anystream.models.api.TitlePolicy
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.playerMediaLinkId
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TitleEpisodesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val epoch = Instant.fromEpochSeconds(0)
    private val show = TvShow(MetadataId("show"), "Show", 1, "", firstAirDate = null, createdAt = epoch)
    private val seasons = (1..2).map { TvSeason(MetadataId("s$it"), "Season $it", "", it, airDate = null, tmdbId = null) }
    private var composition: Composition? = null

    @BeforeTest
    fun addShow() {
        server.bodies["/api/media/show"] = json.encodeToString<MediaLookupResponse>(TvShowResponse(show, seasons))
        addSeason(seasons[0], episodeCount = 14)
        addSeason(seasons[1], episodeCount = 1)
    }

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        playerMediaLinkId.value = null
    }

    /** Only the first episode has a file. */
    private fun addSeason(
        season: TvSeason,
        episodeCount: Int,
    ) {
        val episodes = (1..episodeCount).map { number ->
            Episode(
                id = MetadataId("${season.id}e$number"),
                showId = show.id,
                seasonId = season.id,
                name = "Part $number",
                tmdbId = number,
                overview = "",
                airDate = null,
                number = number,
                seasonNumber = season.seasonNumber,
                tmdbRating = null,
            )
        }
        val file = MediaLink(
            id = MediaLinkId("file-${season.id}"),
            metadataId = episodes.first().id,
            directoryId = DirectoryId("shows"),
            filePath = "/shows/${season.id}.mkv",
            descriptor = Descriptor.VIDEO,
            mediaKind = MediaKind.TV,
            type = MediaLinkType.LOCAL,
            lifecycleState = "READY",
            createdAt = epoch,
            updatedAt = epoch,
        )
        server.bodies["/api/media/${season.id}"] = json.encodeToString<MediaLookupResponse>(
            SeasonResponse(show, season, episodes, mediaLinkMap = mapOf(episodes.first().id to file)),
        )
    }

    private suspend fun open() {
        val presenter = MediaScreenPresenter(server.client)
        val props = MediaScreenProps(show.id, WatchedChanges(server.client, MainScope()))
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { MediaScreen(presenter.model(props)) } }
        waitUntil { episodes().isNotEmpty() }
        settle()
    }

    private fun episodes() = root.all("article h3").map { it.textContent }

    @Test
    fun aLongSeasonIsShortAtFirst() =
        runTest {
            open()
            assertEquals(10, episodes().size)
            assertContains(root.textContent!!, "14 episodes · 13 not in your library")
            val button = root.all("button").single { it.textContent == "Show all 14 episodes" }
            button.click()
            waitUntil { episodes().size == 14 }
            assertEquals(14, episodes().size)
            assertEquals("true", button.getAttribute("aria-expanded"))
        }

    @Test
    fun theSeasonIsSwitchedAndPlayedFromItsPicture() =
        runTest {
            open()
            val select = root.querySelector("[aria-label='Season']") as HTMLSelectElement
            assertEquals("s1", select.value)
            select.value = "s2"
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { episodes().size == 1 }
            assertEquals(listOf<String?>("1. Part 1"), episodes())
            assertEquals(1, root.all("[aria-label='Mark Season 2 as watched']").size)
            root.all("[aria-label='Play episode 1: Part 1']").single().click()
            assertEquals(MediaLinkId("file-s2"), playerMediaLinkId.value)
        }

    @Test
    fun aSeasonHasItsNumberAndName() =
        runTest {
            val named = TvSeason(MetadataId("s2"), "Blood War", "", 2, airDate = null, tmdbId = null)
            addSeason(named, episodeCount = 1)
            server.bodies["/api/media/show"] = json.encodeToString<MediaLookupResponse>(TvShowResponse(show, listOf(seasons[0], named)))
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            open()
            val select = root.querySelector("[aria-label='Season']") as HTMLSelectElement
            assertEquals(
                listOf<String?>("Season 1", "Season 2 · Blood War"),
                root.all("[aria-label='Season'] option").map { it.textContent },
            )
            select.value = "s2"
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { root.querySelector("[aria-label='More for Season 2 · Blood War']") != null }
            assertEquals(1, root.all("[aria-label='Mark Season 2 · Blood War as watched']").size)
        }

    @Test
    fun theOnlySeasonIsTheHeading() =
        runTest {
            val named = TvSeason(MetadataId("s2"), "Blood War", "", 2, airDate = null, tmdbId = null)
            addSeason(named, episodeCount = 1)
            server.bodies["/api/media/show"] = json.encodeToString<MediaLookupResponse>(TvShowResponse(show, listOf(named)))
            open()
            assertEquals("Season 2 · Blood War", root.querySelector("#media-episodes")?.textContent)
        }

    private suspend fun openMenu(permission: Permission) {
        server.session.writePermissions(setOf(permission))
        open()
        root.all("[aria-label='More']").single().click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
    }

    @Test
    fun aSeasonAndAnEpisodeAreChangedInTheirMenus() =
        runTest {
            val versions = listOf(WantedVersion(WantedVersionId("v"), LibraryId("shows"), isMonitored = true))
            val wanted = WantedTitleInfo(show.id, rule = MonitoringRule.ALL, versions = versions)
            server.bodies["/api/wanted/show"] = json.encodeToString(wanted)
            val season = json.decodeFromString<MediaLookupResponse>(server.bodies.getValue("/api/media/s1")) as SeasonResponse
            val statuses = mapOf(season.episodes[2].id to WantedStatus(WantedState.MISSING))
            server.bodies["/api/media/s1"] = json.encodeToString<MediaLookupResponse>(
                SeasonResponse(
                    show = show,
                    season = season.season,
                    episodes = season.episodes,
                    mediaLinkMap = season.mediaLinkMap,
                    wanted = SeasonWanted(statuses, isMonitored = true, goneCount = 2),
                ),
            )
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            open()
            assertContains(root.textContent!!, "Not found yet")
            waitUntil { root.querySelector("[aria-label='More for Season 1']") != null }
            // Others have nothing that could be changed.
            assertEquals(1, root.all("[aria-label^='More for episode']").size)

            server.results["/api/wanted/search"] = "{}"
            root.all("[aria-label='More for Season 1']").single().click()
            waitUntil { root.all("[role=menuitem]").isNotEmpty() }
            root.all("[role=menuitem]").single { it.textContent == "Download deleted episodes again" }.click()
            waitUntil { "Download 2 deleted episodes again?" in root.textContent!! }
            assertTrue(server.changes.isEmpty())
            root.all("dialog button").single { it.textContent == "Search and download" }.click()
            waitUntil { server.changes.isNotEmpty() }
            assertContains(server.changes.single(), "\"downloadsAgain\":true")
        }

    @Test
    fun onlyAdministratorsDownloadAFile() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageCollection))
            open()
            assertTrue(root.all("[aria-label^='More for episode']").isEmpty())
            composition?.dispose()
            server.session.writePermissions(setOf(Permission.Global))
            server.results["/api/medialink/file-s1/download"] = json.encodeToString(FileDownloadResponse("/api/medialink/downloads/abc"))
            val opened = mutableListOf<String>()
            val links = js("HTMLAnchorElement.prototype")
            val click = links.click
            links.click = js("(function(open) { return function() { open(this.href) } })")({ url: String -> opened.add(url) })
            try {
                open()
                // The others have no file.
                root.all("[aria-label='More for episode 1']").single().click()
                waitUntil { root.all("[role=menuitem]").isNotEmpty() }
                root.all("[role=menuitem]").single { it.textContent == "Download file" }.click()
                waitUntil { opened.isNotEmpty() }
            } finally {
                links.click = click
            }
            assertEquals(listOf("https://test.invalid/api/medialink/downloads/abc"), opened)
        }

    private suspend fun openWithGroup(labels: List<String?> = listOf(null)) {
        val versions = listOf(WantedVersion(WantedVersionId("v"), LibraryId("shows"), isMonitored = true))
        server.bodies["/api/wanted/show"] = json.encodeToString(WantedTitleInfo(show.id, rule = MonitoringRule.ALL, versions = versions))
        val season = json.decodeFromString<MediaLookupResponse>(server.bodies.getValue("/api/media/s1")) as SeasonResponse
        val group = SeasonGroup(
            season = 1,
            group = "FOX",
            labels = listOf("1080p WEB"),
            learnedFromEpisode = 1,
            episodes = listOf(
                EpisodeGroup(season.episodes[0].id, "FOX"),
                EpisodeGroup(season.episodes[1].id, "LYNX", searchesUntil = Clock.System.now() + 5.days),
                EpisodeGroup(season.episodes[2].id, null, waitsForGroup = true),
            ),
            otherGroups = listOf("LYNX", "HERON"),
        )
        val groups = SeasonGroupsResponse(
            labels.mapIndexed {
                index,
                label,
                ->
                SeasonGroupVersion(WantedVersionId("v".repeat(index + 1)), LibraryId("shows"), label, group)
            },
        )
        val waiting = WantedStatus(WantedState.WAITING, waitsUntil = Clock.System.now() + 5.minutes + 30.seconds)
        server.bodies["/api/media/s1"] = json.encodeToString<MediaLookupResponse>(
            SeasonResponse(
                show = show,
                season = season.season,
                episodes = season.episodes,
                mediaLinkMap = season.mediaLinkMap,
                wanted = SeasonWanted(mapOf(season.episodes[2].id to waiting), isMonitored = true),
            ),
        )
        server.bodies["/api/wanted/show/groups"] = json.encodeToString(groups)
        server.session.writePermissions(setOf(Permission.ManageTorrents))
        open()
        waitUntil { root.querySelector(".as-season-group") != null }
    }

    @Test
    fun aSeasonFollowsAnotherGroup() =
        runTest {
            openWithGroup()
            assertContains(root.querySelector(".as-season-group")?.textContent.orEmpty(), "FOX")
            assertEquals(listOf<String?>("FOX", "LYNX"), root.all(".as-media-episode-actions .as-label").map { it.textContent })
            // Only what is still expected stands out.
            assertEquals(2, root.all("article .as-text-warning").size)
            assertEquals("Waiting for FOX, 6 minutes left.", root.all("article .as-text-warning").last().textContent)

            val path = "/api/wanted/versions/v/seasons/1/group"
            server.results[path] = ""
            groupButtons().single().click()
            waitUntil { root.all("dialog .as-option").isNotEmpty() }
            assertContains(root.all("dialog").single().textContent!!, "1080p WEB. Learned from episode 1.")
            assertEquals(1, root.all("dialog [aria-pressed=true]").size)
            root.all("dialog .as-option").single { it.textContent == "HERON" }.click()
            waitUntil { "PUT $path" in server.requests }
            assertContains(server.changes.single(), "HERON")
            assertTrue(root.all("dialog").isEmpty())
        }

    private fun groupButtons() = root.all("button.as-season-group")

    private fun button(name: String) = root.all("button").single { it.textContent == name }

    @Test
    fun aGroupIsEnteredByHand() =
        runTest {
            openWithGroup()
            val path = "/api/wanted/versions/v/seasons/1/group"
            server.results[path] = ""
            groupButtons().single().click()
            waitUntil { root.all("dialog input[type=text]").isNotEmpty() }
            assertTrue(button("Follow this group").hasAttribute("disabled"))
            val field = root.all("dialog input[type=text]").single()
            field.asDynamic().value = " OTTER "
            field.dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { !button("Follow this group").hasAttribute("disabled") }
            button("Follow this group").click()
            waitUntil { "PUT $path" in server.requests }
            assertContains(server.changes.single(), "\"OTTER\"")
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun otherEpisodesAreReplacedAfterAQuestion() =
        runTest {
            openWithGroup()
            val path = "/api/wanted/versions/v/seasons/1/group/replace"
            groupButtons().single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            button("Replace other episodes").click()
            waitUntil { "Replace 1 episode of another group?" in root.textContent!! }
            assertContains(root.all("dialog").single().textContent!!, "Replace 1 episode of another group?")
            button("Cancel").click()
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(server.changes.isEmpty())
            server.results[path] = ""
            groupButtons().single().click()
            waitUntil { root.all("dialog").isNotEmpty() }
            button("Replace other episodes").click()
            waitUntil { root.all("button").any { it.textContent == "Replace 1 episode" } }
            button("Replace 1 episode").click()
            waitUntil { "POST $path" in server.requests && root.all("dialog").isEmpty() }
            assertEquals(1, server.requests.count { it == "POST $path" })
        }

    @Test
    fun aGroupThatIsNotSavedStays() =
        runTest {
            openWithGroup()
            val path = "/api/wanted/versions/v/seasons/1/group"
            server.refused = setOf(path)
            groupButtons().single().click()
            waitUntil { root.all("dialog .as-option").isNotEmpty() }
            root.all("dialog .as-option").single { it.textContent == "HERON" }.click()
            waitUntil { "PUT $path" in server.requests }
            settle()
            assertContains(document.body!!.textContent!!, "Couldn't change the group")
            assertContains(root.querySelector(".as-season-group")?.textContent.orEmpty(), "FOX")
        }

    @Test
    fun eachVersionFollowsItsOwnGroup() =
        runTest {
            openWithGroup(listOf("HD", "4K"))
            assertEquals(listOf<String?>("HD · FOX", "4K · FOX"), groupButtons().map { it.textContent })
            assertEquals(
                listOf<String?>("HD · FOX", "4K · FOX", "HD · LYNX", "4K · LYNX"),
                root.all(".as-media-episode-actions .as-label").map { it.textContent },
            )
            assertEquals("4K: Waiting for FOX, 6 minutes left.", root.all("article .as-text-warning").last().textContent)
            val path = "/api/wanted/versions/vv/seasons/1/group"
            server.results[path] = ""
            groupButtons().last().click()
            waitUntil { root.all("dialog .as-option").isNotEmpty() }
            root.all("dialog .as-option").single { it.textContent == "LYNX" }.click()
            waitUntil { "PUT $path" in server.requests }
            assertContains(server.changes.single(), "LYNX")
        }

    @Test
    fun anOptionThatIsNotSavedSaysSo() =
        runTest {
            val path = "/api/wanted/show/policy"
            server.bodies[path] = json.encodeToString(TitlePolicy())
            server.refused = setOf(path)
            openWithGroup()
            root.all("[aria-label='More']").single().click()
            waitUntil { root.all("[role=menuitem]").any { it.textContent == "Download options" } }
            root.all("[role=menuitem]").single { it.textContent == "Download options" }.click()
            waitUntil { root.all("dialog input[type=checkbox]").isNotEmpty() }
            root.all("dialog input[type=checkbox]").single().click()
            waitUntil { "Couldn't save this" in root.textContent!! }
            assertEquals(
                false,
                root
                    .all("dialog input[type=checkbox]")
                    .single()
                    .asDynamic()
                    .checked as Boolean,
            )
        }

    @Test
    fun aTitleHasItsOwnDownloadOptions() =
        runTest {
            val path = "/api/wanted/show/policy"
            server.bodies[path] = json.encodeToString(TitlePolicy(isAnimeByMetadata = true))
            server.results[path] = ""
            openWithGroup()
            root.all("[aria-label='More']").single().click()
            waitUntil { root.all("[role=menuitem]").any { it.textContent == "Download options" } }
            root.all("[role=menuitem]").single { it.textContent == "Download options" }.click()
            waitUntil { root.all("dialog select").isNotEmpty() }
            root.all("dialog input[type=checkbox]").single().click()
            waitUntil { "PUT $path" in server.requests }
            assertContains(server.changes.single(), "\"replacesOwnFiles\":true")
        }

    @Test
    fun severalEpisodesAreMonitoredAtOnce() =
        runTest {
            val versions = listOf(WantedVersion(WantedVersionId("v"), LibraryId("shows"), isMonitored = true))
            val wanted = WantedTitleInfo(show.id, rule = MonitoringRule.ALL, versions = versions)
            server.bodies["/api/wanted/show"] = json.encodeToString(wanted)
            val season = json.decodeFromString<MediaLookupResponse>(server.bodies.getValue("/api/media/s1")) as SeasonResponse
            val chosen = season.episodes.subList(2, 4)
            val statuses = chosen.associate { it.id to WantedStatus(WantedState.NOT_MONITORED) }
            server.bodies["/api/media/s1"] = json.encodeToString<MediaLookupResponse>(
                SeasonResponse(
                    show = show,
                    season = season.season,
                    episodes = season.episodes,
                    mediaLinkMap = season.mediaLinkMap,
                    wanted = SeasonWanted(statuses, isMonitored = true),
                ),
            )
            val path = "/api/wanted/show/episodes"
            server.results["$path/preview"] = json.encodeToString(MonitoringPreview())
            server.results[path] = ""
            server.session.writePermissions(setOf(Permission.ManageTorrents))
            // The second one is chosen while the first one is still checked.
            server.beforeChange = { settle(300) }
            open()
            waitUntil { root.all("[aria-label^='More for episode']").size == 2 }
            for (index in 0..1) {
                root.all("[aria-label^='More for episode']")[index].click()
                waitUntil { root.all("[role=menuitem]").any { it.textContent == "Monitor" } }
                root.all("[role=menuitem]").single { it.textContent == "Monitor" }.click()
                waitUntil { root.all("[role=menuitem]").isEmpty() }
            }
            waitUntil { server.requests.count { it == "PUT $path" } == 2 }
            assertEquals(2, server.requests.count { it == "PUT $path" })
            chosen.forEach { episode -> assertTrue(server.changes.any { "\"${episode.id}\"" in it }) }
        }

    @Test
    fun whatManagersCanDoIsLastInTheMenu() =
        runTest {
            openMenu(Permission.ManageCollection)
            val entries = root.all("[role=menu] [role]").map { it.textContent.orEmpty() }
            assertEquals(listOf("Edit details", "Change artwork"), entries.drop(entries.lastIndexOf("") + 1).take(2))
        }

    @Test
    fun aShowIsMovedToAnotherOrder() =
        runTest {
            fun option(
                id: String,
                name: String,
            ) = EpisodeOrderOption(id, name, EpisodeOrderKind.OTHER, "tvdb", seasonCount = 1, episodeCount = 3)
            val path = "/api/media/show/episode-order"
            val source = EpisodeOrderSource("tvdb", "Thanks", "https://thetvdb.com/series/show")
            val orders = EpisodeOrdersResponse(listOf(option("default", "Default"), option("dvd", "DVD")), sources = listOf(source))
            server.bodies[path] = json.encodeToString(orders)
            openMenu(Permission.ManageCollection)
            waitUntil { root.all("[role=menuitem]").any { it.textContent == "Change episode order" } }
            root.all("[role=menuitem]").single { it.textContent == "Change episode order" }.click()
            waitUntil { root.all("dialog .as-playlist-choice").size == 3 }
            assertEquals(listOf("true", "false", "false"), root.all("dialog [aria-pressed]").map { it.getAttribute("aria-pressed") })
            assertEquals(source.url, root.all("dialog a").single { it.textContent == "Thanks" }.getAttribute("href"))

            // The season that was open is gone afterwards.
            server.bodies[path] = json.encodeToString(orders.copy(current = "dvd", isChosen = true))
            val changed = TvShowResponse(show, listOf(seasons[1]), orderSources = listOf(source))
            server.bodies["/api/media/show"] = json.encodeToString<MediaLookupResponse>(changed)
            server.bodies -= "/api/media/s1"
            root.all("dialog .as-playlist-choice").single { "DVD" in it.textContent!! }.click()
            waitUntil { episodes().size == 1 }
            assertContains(server.requests, "PUT $path")
            assertContains(server.changes.single(), "\"dvd\"")
            assertEquals(listOf<String?>("1. Part 1"), episodes())
            assertEquals(1, root.all(".as-media-facts a").count { it.textContent == "Thanks" })

            // It stays, or the focus would be lost.
            server.bodies[path] = json.encodeToString(orders.copy(current = "dvd", fileOrder = "dvd", isChosen = true))

            fun matchFiles() = root.all("dialog button").single { "Match files again" in it.textContent!! }
            matchFiles().click()
            waitUntil { root.all("dialog [role=status]").single().textContent == "The files were matched again." }
            assertEquals("true", matchFiles().getAttribute("aria-disabled"))
        }

    @Test
    fun viewersCannotChangeTheTitle() =
        runTest {
            openMenu(Permission.ViewCollection)
            assertEquals(listOf("Add to playlist", "Share", "Report a problem"), root.all("[role=menuitem]").map { it.textContent })
        }
}
