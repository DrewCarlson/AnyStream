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

import anystream.client.api.SettingsConnection
import anystream.models.Episode
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.TagId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.MovieResponse
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.SeasonResponse
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeSection
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.media.EpisodeModel
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.PersonModel
import anystream.presentation.media.PlayModel
import anystream.presentation.media.TitleListModel
import anystream.presentation.media.TitleModel
import anystream.presentation.media.toDetails
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val epoch = Instant.fromEpochSeconds(0)

internal fun movie(id: String) =
    Movie(
        id = MetadataId(id),
        title = "Movie $id",
        overview = "Three friends find a map that leads them through half of the country. ".repeat(6),
        tagline = "Nobody finds it alone",
        tmdbId = 1,
        imdbId = null,
        runtime = 112.minutes,
        releaseDate = epoch,
        createdAt = epoch,
        contentRating = "PG",
    )

internal fun card(name: String) =
    MediaCardModel(
        metadataId = MetadataId(name),
        title = name,
        mediaLinkId = MediaLinkId(name),
        actions = listOf(
            MediaCardAction.Play(MediaLinkId(name), "Play"),
            MediaCardAction.SetWatched(MetadataId(name), isWatched = true),
        ),
    )

private fun cards(name: String) = (1..12).map { card("$name $it") }

internal val homeModel = HomeScreenModel.Loaded(
    libraries = emptyList(),
    recentlyAdded = RecentlyAdded(emptyMap(), emptyList()),
    popular = Popular((1..5).associate { movie("$it") to null }, emptyList()),
    sections = listOf(
        HomeSection("Continue watching", cards("Watching"), isWatching = true),
        HomeSection("New movies", cards("Film"), library = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")),
        HomeSection("New shows", cards("Show"), library = Library(LibraryId("shows"), MediaKind.TV, "Shows")),
    ),
)

/** What was started of an episode is at the top. */
internal val featuredHomeModel = homeModel.copy(
    featured = card("Featured").copy(
        subtitle = "S1 E2 · Pilot",
        showId = MetadataId("show"),
        remaining = 24.minutes,
        state = UserMediaState(progress = 0.4f),
    ),
)

internal val movieModel = MovieResponse(movie("a")).let { response ->
    MediaScreenModel.Loaded(
        response = response,
        menuOptions = emptyList(),
        play = PlayModel(MediaLinkId("file"), "Resume", progress = 0.4f, remaining = 60.minutes),
        details = response.toDetails().copy(
            people = (1..12).map { PersonModel(Person(TagId("$it"), "Actor $it", null), "Role $it") },
            related = TitleListModel("Related", (1..12).map { TitleModel(MetadataId("r$it"), "Related $it", "2020") }),
        ),
        isWatched = false,
        onSetWatched = { _, _ -> },
        onStartOver = {},
    )
}

internal val seasonModel = MediaScreenModel.Loaded(
    response = SeasonResponse(
        show = TvShow(id = MetadataId("show"), name = "The Show", tmdbId = 1, overview = "", firstAirDate = null, createdAt = epoch),
        season = TvSeason(id = MetadataId("season"), name = "Season 1", overview = "", seasonNumber = 1, airDate = null, tmdbId = null),
    ),
    menuOptions = emptyList(),
    play = PlayModel(MediaLinkId("e1"), "Play", progress = null, remaining = null),
    episodes = (1..12).map { number ->
        EpisodeModel(
            episode = Episode(
                id = MetadataId("e$number"),
                showId = MetadataId("show"),
                seasonId = MetadataId("season"),
                name = "Episode name $number",
                tmdbId = number,
                overview = "Something happens. ".repeat(20),
                airDate = null,
                number = number,
                seasonNumber = 1,
                tmdbRating = null,
            ),
            mediaLinkId = MediaLinkId("e$number"),
            runtime = 45.minutes,
            progress = null,
            isWatched = false,
        )
    },
    isWatched = false,
    onSetWatched = { _, _ -> },
)

internal val libraryModel = LibraryScreenModel.Loaded(
    library = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies"),
    mediaItems = emptyList(),
    cards = (1..60).map { card("Film $it") },
    total = 60,
    filters = LibraryFilters(decades = listOf(1990, 2000)),
)

/** The list of the settings, with nothing on its pages. */
internal fun settingsModel(
    vararg pages: Pair<String, String>,
    results: List<SettingResult>? = null,
) = SettingsModel(
    sections = listOf(
        SettingSectionModel(
            id = "personal",
            title = null,
            note = null,
            pages = pages.map { (id, title) ->
                SettingPageModel(id, title, help = null, icon = null, groups = emptyList(), advanced = emptyList())
            },
        ),
    ),
    connection = SettingsConnection.READY,
    problem = null,
    search = SettingSearchModel(query = "", onQuery = {}, isChangedOnly = false, onChangedOnly = {}, results = results),
    isAdvancedShown = false,
    onShowAdvanced = {},
    form = null,
    feedback = null,
    onRetry = {},
)
