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
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.UserPublic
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
import anystream.models.api.Profile
import anystream.models.api.ReadingProgress
import anystream.models.api.SearchResponse
import anystream.models.api.SessionGraph
import anystream.models.api.UpcomingEpisode
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.TwoStepModel
import anystream.presentation.account.TwoStepState
import anystream.presentation.app.MainMenuModel
import anystream.presentation.app.SettingsListScreenModel
import anystream.presentation.app.SettingsPageScreenModel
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
import anystream.presentation.calendar.CalendarView
import anystream.presentation.collection.CollectionScreenModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.downloads.SavedScreenModel
import anystream.presentation.history.HistoryScreenModel
import anystream.presentation.library.WatchlistScreenModel
import anystream.presentation.media.TitleModel
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.ArtistScreenModel
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.MusicPlaylistScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import anystream.presentation.pairing.PairingQuestion
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.person.PersonScreenModel
import anystream.presentation.person.PersonTitleModel
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.problem.ProblemReportsScreenModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.search.BrowsedLibrary
import anystream.presentation.search.SearchScreenModel
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.ActivityModel
import anystream.presentation.server.AttentionAction
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.AttentionItem
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewRow
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingDetailsModel
import anystream.presentation.server.PlayingGraph
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.ProblemsModel
import anystream.presentation.server.RecentActivity
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.presentation.welcome.WelcomeScreenModel
import anystream.routing.OverviewPage
import anystream.routing.Routes
import anystream.ui.audiobook.AudiobookLibraryScreen
import anystream.ui.audiobook.AudiobookScreen
import anystream.ui.books.BookAuthorScreen
import anystream.ui.books.BookLibraryScreen
import anystream.ui.books.BookReaderScreen
import anystream.ui.books.BookScreen
import anystream.ui.books.BookSeriesScreen
import anystream.ui.books.EpubReader
import anystream.ui.calendar.CalendarOnScreen
import anystream.ui.calendar.CalendarScreen
import anystream.ui.calendar.newEpisode
import anystream.ui.collection.CollectionScreen
import anystream.ui.collection.CollectionsScreen
import anystream.ui.components.BottomNavigation
import anystream.ui.components.SideNavigation
import anystream.ui.home.HomeScreen
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import anystream.ui.login.WelcomeScreen
import anystream.ui.media.LibrariesScreen
import anystream.ui.media.LibraryScreen
import anystream.ui.media.MediaScreen
import anystream.ui.media.NewTitleScreen
import anystream.ui.media.WatchlistScreen
import anystream.ui.music.AlbumScreen
import anystream.ui.music.ArtistScreen
import anystream.ui.music.MusicLibraryScreen
import anystream.ui.music.MusicPlaylistScreen
import anystream.ui.person.PersonScreen
import anystream.ui.playlist.PlaylistScreen
import anystream.ui.playlist.PlaylistsScreen
import anystream.ui.policies.PolicyItemFrame
import anystream.ui.policies.PolicyScreen
import anystream.ui.policies.PolicySetupFrame
import anystream.ui.policies.PolicySlot
import anystream.ui.policies.TitlePolicies
import anystream.ui.policies.policyEditor
import anystream.ui.policies.policyItem
import anystream.ui.policies.policyList
import anystream.ui.policies.seasonGroups
import anystream.ui.policies.setupQuestion
import anystream.ui.policies.setupResult
import anystream.ui.policies.titlePolicy
import anystream.ui.profile.DevicePairingScannerScreen
import anystream.ui.profile.HistoryScreen
import anystream.ui.profile.NewEpisodesScreen
import anystream.ui.profile.ProblemReportsScreen
import anystream.ui.profile.ProfilesScreen
import anystream.ui.requests.DenialForm
import anystream.ui.requests.ReleaseListScreen
import anystream.ui.requests.RequestForm
import anystream.ui.requests.RequestReview
import anystream.ui.requests.RequestsScreen
import anystream.ui.requests.RequestsToReviewScreen
import anystream.ui.requests.denial
import anystream.ui.requests.downloading
import anystream.ui.requests.form
import anystream.ui.requests.newTitle
import anystream.ui.requests.newTitles
import anystream.ui.requests.ownRequests
import anystream.ui.requests.releaseList
import anystream.ui.requests.releases
import anystream.ui.requests.requestsToReview
import anystream.ui.requests.review
import anystream.ui.requests.scoredReleases
import anystream.ui.saved.SavedScreen
import anystream.ui.search.SearchScreen
import anystream.ui.server.OverviewPageScreen
import anystream.ui.server.OverviewScreen
import anystream.ui.server.PlayingDetailsScreen
import anystream.ui.settings.pages.SettingsListScreen
import anystream.ui.settings.pages.SettingsPageScreen
import anystream.ui.settings.pages.SettingsSlots
import anystream.ui.settings.pages.page
import anystream.ui.settings.pages.rowGroup
import anystream.ui.settings.pages.screenGroup
import anystream.ui.settings.pages.settings
import anystream.ui.sites.AddSiteScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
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

@Composable
private fun SettingsPage(
    page: SettingPageModel,
    slots: SettingsSlots = SettingsSlots(),
    things: Map<ThingKind, ThingsModel> = emptyMap(),
) = SettingsPageScreen(SettingsPageScreenModel(page.id, things), settings(listOf(page)), {}, onBackClick = {}, slots = slots)

@Composable
private fun SitesPage(sites: ThingsModel) =
    SettingsPage(page("downloads", "Downloads", screenGroup("downloads.sites", "Sites")), things = mapOf(ThingKind.SEARCH_SITE to sites))

private val screens = mapOf<String, @Composable () -> Unit>(
    "home" to { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) },
    "home with a featured title" to { HomeScreen(featuredHomeModel, {}, {}, {}, emptyFlow()) },
    "home screen settings" to {
        val rows = HomeRowType.entries.map { HomeRow(it.id, it.title) }
        val page = page("home", "Home screen", screenGroup("home.rows", "Rows"))
        SettingsPage(page, SettingsSlots(home = HomeSettingsScreenModel.Loaded(rows, onReset = {})))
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
    "search with new titles" to {
        val state = SearchScreenModel.State.NoResults("dune")
        SearchScreen(SearchScreenModel("dune", state, newTitles = newTitles), {}, {}, {}, emptyFlow())
    },
    "new title" to { NewTitleScreen(newTitle, {}, {}) },
    "new title on its way" to { NewTitleScreen(newTitle.copy(status = downloading), {}, {}) },
    "movie on its way" to {
        MediaScreen(movieModel.copy(play = null, status = downloading.copy(requestedBy = "Requested by Anna")), {}, {}, {}, {})
    },
    "request form" to { RequestForm(form) },
    "requests" to { RequestsScreen(ownRequests, {}, {}, {}) },
    "requests to review" to { RequestsToReviewScreen(requestsToReview, {}, {}) },
    "review of a request" to { RequestReview(review) },
    "denial of a request" to { DenialForm(denial) },
    "releases for a request" to { ReleaseListScreen(releases) },
    "files of a release" to { ReleaseListScreen(releases.copy(releases = releaseList(fileChoice = FakeSites.fileChoice()))) },
    "no sites" to { SitesPage(FakeSites.emptyList) },
    "sites" to { SitesPage(FakeSites.list) },
    "search for a site" to { AddSiteScreen(FakeSites.model()) },
    "form of a site" to { AddSiteScreen(FakeSites.model(form = FakeSites.refusedForm)) },
    "releases with a policy" to { ReleaseListScreen(releases.copy(releases = scoredReleases)) },
    "policies" to
        {
            SettingsPage(
                page("downloads", "Downloads", screenGroup("downloads.quality")),
                SettingsSlots(policies = PolicySlot(policyList())),
            )
        },
    "policy" to { PolicyScreen(policyEditor(hasChanges = true), onBackClick = {}) },
    "item of a policy" to { PolicyItemFrame(policyItem(), onClose = {}) },
    "question about policies" to { PolicySetupFrame(setupQuestion(), onClose = {}) },
    "result of the questions" to { PolicySetupFrame(setupResult(), onClose = {}) },
    "season with a group" to { MediaScreen(seasonModel, {}, {}, {}, {}, policies = TitlePolicies(titlePolicy(), seasonGroups())) },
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
    "question about another device" to {
        val question = PairingQuestion("Living Room TV", "Android TV", true, "https://test.local", "Drew", false, {}, {})
        DevicePairingScannerScreen(PairingScannerScreenModel(PairingScannerScreenModel.State.Asking(question)))
    },
    "device near you" to { DevicePairingScannerScreen(PairingScannerScreenModel(PairingScannerScreenModel.State.FoundNearby {})) },
    "signup" to { SignupScreen(SignupScreenModel(), {}) },
    "profiles" to {
        val lea = Profile(UserPublic(UserId("lea"), "lea", "Lea"), hasPin = true)
        ProfilesScreen(ProfilesScreenModel.Loaded(listOf(lea), lea.user.id, onManage = {}), {})
    },
    "settings" to {
        val settings = settingsModel("account" to "Account", "playback" to "Playback")
        SettingsListScreen(settings, SettingsListScreenModel("Nothing is playing", "2 downloading, 43%"), menu, user = null, onOpen = {})
    },
    "account" to {
        val page = page("account", "Account", screenGroup("account.sign-in", "Sign-in"))
        SettingsPage(page, SettingsSlots(account = AccountScreenModel(twoStep = TwoStepModel(TwoStepState.Off))))
    },
    "settings of every kind" to { SettingsPage(page("downloads", "Downloads", rowGroup("general", *FakeThings.rows.toTypedArray()))) },
    "saved" to { SavedScreen(SavedScreenModel(emptyList(), emptyList(), onSettingsClicked = {}), {}) },
    "history" to {
        val entry = HistoryEntry(id = 1, title = "Movie", metadataId = MetadataId("1"), startedAt = epoch, watched = 5.minutes)
        HistoryScreen(HistoryScreenModel(listOf(entry)), {}, {})
    },
    "new episodes" to {
        val episode = NewEpisode(MetadataId("1"), "Pilot", MetadataId("show"), "Show", 1, 1, epoch, isNew = true)
        val upcoming = UpcomingEpisode(MetadataId("2"), "Next", MetadataId("show"), "Show", 1, 2, LocalDate(2026, 1, 1))
        NewEpisodesScreen(NewEpisodesScreenModel(listOf(episode), listOf(upcoming)), upcoming.airDate, {}, {})
    },
    "calendar agenda" to { CalendarScreen(CalendarOnScreen(CalendarView.AGENDA, listOf(newEpisode(1))).model, {}, {}) },
    "calendar week" to { CalendarScreen(CalendarOnScreen(CalendarView.WEEK).model, {}, {}) },
    "calendar month" to { CalendarScreen(CalendarOnScreen(CalendarView.MONTH).model, {}, {}) },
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
        val attention = listOf(AttentionItem(OverviewPage.FILES, 3, "3 files need attention"))
        val pages = listOf(OverviewRow(OverviewPage.FILES, badge = 3), OverviewRow(OverviewPage.STORAGE, "4.2 TB free"))
        OverviewScreen(OverviewModel(PlayingModel(listOf(session)), activity, pages, attention), {})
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
        OverviewPageScreen(
            ActivityModel(
                snapshot = ActivitySnapshot(revision = 1, tasks = listOf(task), attentionCount = 2, isPaused = true),
                attention = listOf(group),
                recent = listOf(RecentActivity(1, "Scanned Movies", "12 added", onShowFailures = {})),
                canPause = true,
            ),
            {},
            {},
        )
    },
    "server problems" to {
        val report = ProblemReport(id = 1, title = "Movie", createdAt = epoch)
        OverviewPageScreen(ProblemsModel(listOf(report)), {}, {})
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

private val menu = MainMenuModel(
    onServerClicked = {},
    attentionCount = 2,
    activity = ActivitySnapshot(
        revision = 1,
        tasks = listOf(ActivityTask("previews", ActivityKind.PREVIEWS, ActivityState.RUNNING, done = 1, total = 5, startedAt = epoch)),
    ),
    onDownloadsClicked = {},
)

class AccessibilityTest :
    FunSpec({
        test("the badges of the menu say what they count") {
            fun ScreenFixture.badge(name: String) = node(name).config.getOrNull(SemanticsProperties.StateDescription)

            fun menu(
                isListBeside: Boolean,
                menu: MainMenuModel,
            ) = ScreenFixture(
                navigation = { SideNavigation(Routes.Home, it, newEpisodesCount = 3, menu = menu, isListBeside = isListBeside) },
                screens = mapOf("screen" to {}),
            )
            menu(isListBeside = true, menu).use { screen ->
                screen.badge("Library") shouldBe "New episodes: 3"
                screen.badge("Server") shouldBe "Needs attention: 2"
                screen.badge("Settings").shouldBeNull()
                screen.names.any { it.startsWith("Activity: ") }.shouldBeTrue()
                screen.names shouldContain "Downloads"
            }
            // There is only room for the tabs in low windows.
            menu(isListBeside = false, menu).use { screen ->
                screen.badge("Settings") shouldBe "Needs attention: 2"
                screen.names shouldNotContain "Server"
            }
            menu(isListBeside = true, MainMenuModel()).use { screen ->
                listOf("Server", "Downloads").forEach { screen.names shouldNotContain it }
            }
            ScreenFixture(hasTabs = false) { BottomNavigation(Routes.Home, {}, newEpisodesCount = 3, attentionCount = 2) }.use { screen ->
                screen.badge("Library") shouldBe "New episodes: 3"
                screen.badge("Settings") shouldBe "Needs attention: 2"
                screen.badge("Home").shouldBeNull()
            }
        }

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
