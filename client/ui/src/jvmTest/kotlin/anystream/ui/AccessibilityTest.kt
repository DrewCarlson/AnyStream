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
package anystream.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.Genre
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.PlaybackSessionId
import anystream.models.ServerValidation
import anystream.models.TagId
import anystream.models.UserListId
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.models.api.Book
import anystream.models.api.BookAuthor
import anystream.models.api.BookAuthorResponse
import anystream.models.api.BookChapter
import anystream.models.api.BookContentsEntry
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.BookSeries
import anystream.models.api.BooksResponse
import anystream.models.api.HistoryEntry
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.models.api.NewEpisode
import anystream.models.api.OpenBookResponse
import anystream.models.api.Playlist
import anystream.models.api.ProblemReport
import anystream.models.api.ReadingProgress
import anystream.models.api.SearchResponse
import anystream.models.api.SessionGraph
import anystream.models.api.SettingView
import anystream.models.api.UpcomingEpisode
import anystream.models.api.UserDevice
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.presentation.books.BookAuthorScreenModel
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.BookSelection
import anystream.presentation.books.BookSeriesScreenModel
import anystream.presentation.books.ReadingPosition
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.library.WatchlistScreenModel
import anystream.presentation.media.TitleModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.person.PersonTitleModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.profile.ProfileScreenModel
import anystream.presentation.search.BrowsedLibrary
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.AttentionAction
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingDetailsModel
import anystream.presentation.server.PlayingGraph
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.RecentActivity
import anystream.presentation.server.ServerInvite
import anystream.presentation.server.ServerLibrary
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.welcome.WelcomeScreenModel
import anystream.routing.ServerPage
import anystream.ui.audiobook.AudiobookLibraryScreen
import anystream.ui.audiobook.AudiobookScreen
import anystream.ui.books.BookAuthorScreen
import anystream.ui.books.BookLibraryScreen
import anystream.ui.books.BookReaderScreen
import anystream.ui.books.BookScreen
import anystream.ui.books.BookSeriesScreen
import anystream.ui.books.EpubReader
import anystream.ui.collection.CollectionScreen
import anystream.ui.collection.CollectionsScreen
import anystream.ui.home.HomeScreen
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import anystream.ui.login.WelcomeScreen
import anystream.ui.media.LibrariesScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import anystream.ui.media.WatchlistScreen
import anystream.ui.music.AlbumScreen
import anystream.ui.music.ArtistScreen
import anystream.ui.music.MusicLibraryScreen
import anystream.ui.music.MusicPlaylistScreen
import anystream.ui.person.PersonScreen
import anystream.ui.playlist.PlaylistScreen
import anystream.ui.playlist.PlaylistsScreen
import anystream.ui.profile.AccountScreen
import anystream.ui.profile.HistoryScreen
import anystream.ui.profile.NewEpisodesScreen
import anystream.ui.profile.ProblemReportsScreen
import anystream.ui.profile.ProfileScreen
import anystream.ui.search.SearchScreen
import anystream.ui.server.PlayingDetailsScreen
import anystream.ui.server.ServerScreen
import anystream.ui.settings.HomeSettingsScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.datetime.LocalDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val epoch = Instant.fromEpochSeconds(0)

private val collection = MediaCollection(CollectionId("a"), "Best", CollectionType.CUSTOM, "The best films", size = 3)

private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist", 2020)

private val tracks = (1..3).map {
    MusicTrack(
        id = MetadataId("$it"),
        title = "Track $it",
        artist = "Artist",
        albumId = album.id,
        album = album.title,
        number = it,
        duration = 3.minutes,
        mediaLinkId = MediaLinkId("$it"),
    )
}

private val audiobook = Audiobook(
    id = MetadataId("book"),
    title = "Book",
    authors = listOf("Author"),
    narrators = listOf("Narrator"),
    series = "Series",
    seriesPart = "1",
    duration = 60.minutes,
    addedAt = epoch,
)

private val comic = Book(MetadataId("comic"), "Comic", "Author", "Series", "1", progress = ReadingProgress(1, progress = 0.5f))

private val comicFile = BookFile(MediaLinkId("file"), BookFormat.COMIC, "comic.cbz", sizeBytes = 1_000, length = 4)

private val screens = mapOf<String, @Composable () -> Unit>(
    "home" to { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) },
    "home with a featured title" to { HomeScreen(featuredHomeModel, {}, {}, {}, emptyFlow()) },
    "home screen settings" to {
        val rows = HomeRowType.entries.map { HomeRow(it.id, it.title) }
        HomeSettingsScreen(HomeSettingsScreenModel.Loaded(rows, onReset = {}), {})
    },
    "movie" to { MediaScreen(movieModel, {}, {}, {}, {}) },
    "season" to { MediaScreen(seasonModel, {}, {}, {}, {}) },
    "library" to { LibraryScreen(libraryModel, {}, {}, {}, libraries = otherLibraries + libraryModel.library) },
    "libraries" to { LibrariesScreen(librariesModel, null, {}, emptyFlow()) },
    "only library" to { LibrariesScreen(librariesModel.copy(onlyLibrary = libraryModel), null, {}, emptyFlow()) },
    "watchlist" to { WatchlistScreen(WatchlistScreenModel.Loaded(libraryModel.cards.take(3)), {}, {}, {}) },
    "search start" to {
        val libraries = listOf(BrowsedLibrary(libraryModel.library, listOf(Genre(TagId("drama"), "Drama", null))))
        SearchScreen(SearchScreenModel(recentSearches = listOf("alien"), libraries = libraries), {}, {}, {}, emptyFlow())
    },
    "search" to {
        SearchScreen(
            SearchScreenModel("movie", SearchScreenModel.State.Loaded(SearchResponse((1..4).map { movie("$it") }))),
            {},
            {},
            {},
            emptyFlow(),
        )
    },
    "person" to {
        val titles = (1..4).map { PersonTitleModel(TitleModel(MetadataId("$it"), "Movie $it", "2020"), "Role") }
        PersonScreen(PersonScreenModel.Loaded(Person(TagId("person"), "Actor", null), titles, emptyList(), emptyMap()), {}, {})
    },
    "welcome" to { WelcomeScreen(WelcomeScreenModel({})) },
    "login" to {
        LoginScreen(
            LoginScreenModel(
                serverUrl = "https://test.local",
                supportsPairing = true,
                serverValidation = ServerValidation.VALID,
                hasInternalAuth = true,
            ),
            {},
        )
    },
    "signup" to { SignupScreen(SignupScreenModel(), {}) },
    "profile" to { ProfileScreen(ProfileScreenModel(newEpisodesCount = 3)) },
    "account" to {
        val devices = listOf(UserDevice("1", "Phone", signedInAt = epoch, isCurrent = true), UserDevice("2", "TV", signedInAt = epoch))
        AccountScreen(AccountScreenModel(devices), {})
    },
    "history" to {
        val entry = HistoryEntry(id = 1, title = "Movie", metadataId = MetadataId("1"), startedAt = epoch, watched = 5.minutes)
        HistoryScreen(HistoryScreenModel(listOf(entry)), {}, {})
    },
    "new episodes" to {
        val episode = NewEpisode(MetadataId("1"), "Pilot", MetadataId("show"), "Show", 1, 1, epoch, isNew = true)
        val upcoming = UpcomingEpisode(MetadataId("2"), "Next", MetadataId("show"), "Show", 1, 2, LocalDate(2026, 1, 1))
        NewEpisodesScreen(NewEpisodesScreenModel(listOf(episode), listOf(upcoming)), {}, {})
    },
    "problem reports" to {
        val report = ProblemReport(id = 1, title = "Movie", metadataId = MetadataId("1"), createdAt = epoch)
        ProblemReportsScreen(ProblemReportsScreenModel(listOf(report)), {}, {})
    },
    "server" to {
        val session = PlayingSession(
            id = PlaybackSessionId("a"),
            user = null,
            title = "Movie",
            subtitle = null,
            method = "Direct play",
            isConverted = false,
            runtime = 90.minutes,
        )
        val activity = ActivityCardModel(ActivitySnapshot(revision = 1, attentionCount = 2), attentionReason = "Not matched")
        ServerScreen(ServerScreenModel.Overview(PlayingModel(listOf(session)), ServerPage.entries, activity, openProblemCount = 2), {}, {})
    },
    "playing details" to {
        val session = PlayingSession(
            id = PlaybackSessionId("a"),
            user = null,
            title = "Movie",
            method = "Transcoding",
            isConverted = true,
            reasonTitle = "Bandwidth limit",
            reason = "It's over the bandwidth limit.",
            details = listOf(PlayingDetail("Format", "MKV", "HLS")),
            canControl = true,
        )
        val graph = SessionGraph(5.seconds, listOf(8_000_000, 6_000_000), listOf(2f, .8f))
        PlayingDetailsScreen(
            PlayingDetailsModel(
                session = session,
                others = listOf(session.copy(id = PlaybackSessionId("b"))),
                bandwidth = PlayingGraph.ofBandwidth(graph),
                speed = PlayingGraph.ofSpeed(graph),
                onChangeLimit = {},
            ),
        )
    },
    "server activity" to {
        val task = ActivityTask("previews", ActivityKind.PREVIEWS, ActivityState.RUNNING, done = 1, total = 5, startedAt = epoch)
        val group = AttentionGroup("a", "Show", listOf("2 files not matched"), AttentionAction.CHOOSE_TITLE, "Choose show")
        ServerScreen(
            ServerScreenModel.Activity(
                snapshot = ActivitySnapshot(revision = 1, tasks = listOf(task), attentionCount = 2, isPaused = true),
                attention = listOf(group),
                recent = listOf(RecentActivity(1, "Scanned Movies", "12 added", onShowFailures = {})),
                canPause = true,
            ),
            {},
            {},
        )
    },
    "server libraries" to {
        ServerScreen(ServerScreenModel.Libraries(listOf(ServerLibrary(LibraryId("movies"), "Movies")), scans = emptyList()), {}, {})
    },
    "server problems" to {
        val report = ProblemReport(id = 1, title = "Movie", createdAt = epoch)
        ServerScreen(ServerScreenModel.Problems(listOf(report)), {}, {})
    },
    "server users" to {
        val invite = ServerInvite("code", "https://test.local/signup?inviteCode=code", "Expires in 2 days")
        ServerScreen(ServerScreenModel.Users(users = emptyList(), invites = listOf(invite)), {}, {})
    },
    "server settings" to {
        val settings = listOf("bool" to "true", "int" to "10").map { (type, value) ->
            SettingView("libraries.$type", value, type, "basic", "libraries", "A setting", "What it does", value, null, 0)
        }
        ServerScreen(ServerScreenModel.Settings(settings), {}, {})
    },
    "playlists" to {
        PlaylistsScreen(PlaylistsScreenModel.Loaded(listOf(Playlist(UserListId("a"), "Weekend", 1)), {}), {}, {})
    },
    "playlist" to {
        PlaylistScreen(PlaylistScreenModel.Loaded(UserListId("a"), "Weekend", listOf(card("Film")), play = null), { _, _ -> }, {}, {})
    },
    "collections" to { CollectionsScreen(CollectionsScreenModel.Loaded(listOf(collection), onCreate = { _, _ -> }), {}, {}) },
    "collection" to { CollectionScreen(CollectionScreenModel.Loaded(collection, libraryModel.cards, canEdit = true), {}, {}, {}) },
    "music library" to {
        val listens = MusicListensResponse(recentAlbums = listOf(album), topAlbums = listOf(album), topTracks = tracks)
        MusicLibraryScreen(MusicLibraryScreenModel.Loaded(libraryModel.library, albums = listOf(album), listens = listens), {}, {}, {}, {})
    },
    "music playlist" to {
        val playlist = MusicPlaylistResponse(Playlist(UserListId("a"), "Road trip", tracks.size), tracks)
        MusicPlaylistScreen(MusicPlaylistScreenModel(MusicState.Loaded(playlist)), null, { _, _ -> }, {}, {})
    },
    "album" to {
        AlbumScreen(AlbumScreenModel(MusicState.Loaded(MusicAlbumResponse(album, tracks))), null, { _, _ -> }, {}, {}, {})
    },
    "artist" to {
        val content = MusicArtistResponse(MusicArtist(album.artistId, album.artist, albumCount = 1), listOf(album))
        ArtistScreen(ArtistScreenModel(MusicState.Loaded(content)), {}, {})
    },
    "audiobook library" to {
        val state = MusicState.Loaded(AudiobooksResponse(listOf(audiobook)))
        AudiobookLibraryScreen(AudiobookLibraryScreenModel("Books", LibraryId("books"), state = state), null, {}, {}, {}, {})
    },
    "audiobook" to {
        val content = AudiobookResponse(
            book = audiobook,
            parts = listOf(AudiobookPart(MediaLinkId("a"), Duration.ZERO, 60.minutes)),
            chapters = listOf(
                AudiobookChapter("Start", Duration.ZERO, 30.minutes),
                AudiobookChapter(null, 30.minutes, 30.minutes),
            ),
        )
        AudiobookScreen(AudiobookScreenModel(MusicState.Loaded(content)), false, null, { _, _ -> }, {}, {})
    },
    "book library" to {
        BookLibraryScreen(BookLibraryScreenModel.Loaded(libraryModel.library, books = listOf(comic)), {}, { _, _ -> }, {})
    },
    "book library with series" to {
        val series = listOf(BookSeries("Series", "Author", 2))
        val model = BookLibraryScreenModel.Loaded(libraryModel.library, BookSelection(showsSeries = true), series = series)
        BookLibraryScreen(model, {}, { _, _ -> }, {})
    },
    "book series" to {
        BookSeriesScreen(BookSeriesScreenModel("Series", MusicState.Loaded(BooksResponse(listOf(comic), 1))), {}, {})
    },
    "book" to {
        val files = listOf(comicFile, BookFile(MediaLinkId("pdf"), BookFormat.PDF, "comic.pdf"))
        val series = listOf(comic, comic.copy(id = MetadataId("2")))
        val authors = listOf(BookAuthor(TagId("a"), "Author", "Writes comics.", hasPicture = true))
        val content = BookResponse(comic, files, "About it", libraryId = LibraryId("books"), series = series, aboutAuthors = authors)
        BookScreen(BookScreenModel(MusicState.Loaded(content)), { _, _ -> }, { _, _ -> }, {}, {})
    },
    "book author" to {
        val about = BookAuthor(TagId("a"), "Author", "Writes comics.", hasPicture = true)
        val content = BookAuthorResponse("Author", about, books = listOf(comic), audiobooks = listOf(audiobook))
        BookAuthorScreen(BookAuthorScreenModel("Author", MusicState.Loaded(content)), null, {}, {}, {})
    },
    "book reader" to {
        val opened = OpenBookResponse(comic, comicFile, "file:///missing", pageUrl = "file:///missing/")
        BookReaderScreen(BookReaderScreenModel.Loaded(opened, ReadingPosition(1)), {})
    },
    "EPUB reader" to {
        val url = "https://test.local/api/books/content/t"
        val opened = OpenBookResponse(
            book = comic,
            file = BookFile(MediaLinkId("epub"), BookFormat.EPUB, "book.epub", length = 2),
            fileUrl = "$url/file/book.epub",
            chapters = listOf(BookChapter("$url/epub/1.xhtml"), BookChapter("$url/epub/2.xhtml")),
            contents = listOf(BookContentsEntry("One", chapter = 0)),
        )
        // There is no web view on a desktop.
        EpubReader(BookReaderScreenModel.Loaded(opened, ReadingPosition(1)), { _, modifier -> Box(modifier) }, {})
    },
)

class AccessibilityTest :
    FunSpec({
        screens.forEach { (name, content) ->
            listOf(390 to 844, 1194 to 834).forEach { (width, height) ->
                test("$name has a heading, and names and large enough touch areas for its controls in $width x $height") {
                    checkAccessibility(width, height, content)
                }
            }
        }
    })

internal fun checkAccessibility(
    width: Int,
    height: Int,
    content: @Composable () -> Unit,
) = ScreenFixture(width, height, isTelevision = false, hasTabs = width >= 600, screens = mapOf("screen" to content)).use { screen ->
    screen.nodes.any { SemanticsProperties.Heading in it.config }.shouldBeTrue()
    val controls = screen.nodes.filter { SemanticsActions.OnClick in it.config && it.isFullyVisible }
    controls.isNotEmpty().shouldBeTrue()
    controls.filter { it.label.isBlank() }.map { it.boundsInRoot }.shouldBeEmpty()
    controls
        .filter { it.touchBoundsInRoot.run { this.width < 48 || this.height < 48 } }
        .map { it.label to it.touchBoundsInRoot }
        .shouldBeEmpty()
}

private val SemanticsNode.isFullyVisible: Boolean
    get() = !boundsInRoot.isEmpty && boundsInRoot.run { width.toInt() >= size.width && height.toInt() >= size.height }

private val SemanticsNode.label: String
    get() = (
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    ).joinToString()
