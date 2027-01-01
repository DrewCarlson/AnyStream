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
package anystream.client

import anystream.client.api.AcquisitionsApiClient
import anystream.client.api.ActivityApiClient
import anystream.client.api.ActivityStatus
import anystream.client.api.AdminApiClient
import anystream.client.api.AnyStreamApiCore
import anystream.client.api.AudiobooksApiClient
import anystream.client.api.AutomationApiClient
import anystream.client.api.BookApiClient
import anystream.client.api.BulkApiClient
import anystream.client.api.CalendarApiClient
import anystream.client.api.CinemaApiClient
import anystream.client.api.CollectionsApiClient
import anystream.client.api.DownloadsApiClient
import anystream.client.api.HouseholdApiClient
import anystream.client.api.ImagesApiClient
import anystream.client.api.ImportApiClient
import anystream.client.api.LibraryApiClient
import anystream.client.api.LiveTvApiClient
import anystream.client.api.MediaEditApiClient
import anystream.client.api.MetadataRefreshApiClient
import anystream.client.api.MusicApiClient
import anystream.client.api.MusicListensApiClient
import anystream.client.api.MusicPlaylistsApiClient
import anystream.client.api.NewEpisodesApiClient
import anystream.client.api.NotificationsClient
import anystream.client.api.PlaylistPeopleApiClient
import anystream.client.api.PlaylistsApiClient
import anystream.client.api.PodcastsApiClient
import anystream.client.api.PoliciesApiClient
import anystream.client.api.PreparedVersionsApiClient
import anystream.client.api.ProblemsApiClient
import anystream.client.api.ProgramImportsApiClient
import anystream.client.api.ReleaseProvidersApiClient
import anystream.client.api.RenameApiClient
import anystream.client.api.RequestsApiClient
import anystream.client.api.SceneApiClient
import anystream.client.api.ScrobblingApiClient
import anystream.client.api.ServerDownloadsApiClient
import anystream.client.api.SettingsApiClient
import anystream.client.api.StatisticsApiClient
import anystream.client.api.StorageApiClient
import anystream.client.api.StreamApiClient
import anystream.client.api.SubtitlesApiClient
import anystream.client.api.ThemeApiClient
import anystream.client.api.TvReminders
import anystream.client.api.TwoStepApiClient
import anystream.client.api.UserApiClient
import anystream.client.together.TogetherClient
import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json

val json = Json {
    isLenient = true
    encodeDefaults = true
    ignoreUnknownKeys = true
    allowStructuredMapKeys = true
    useAlternativeNames = false
}

class AnyStreamClient(
    /** The AnyStream server URL, ex. `http://localhost:3000`. */
    serverUrl: String?,
    httpClient: HttpClient,
    private val sessionManager: SessionManager,
    private val dataStore: SessionDataStore,
    /** For what the client loads by itself. */
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    isLoggingRequests: Boolean = false,
) {
    val core = AnyStreamApiCore(
        serverUrl = serverUrl,
        httpClient = httpClient,
        sessionManager = sessionManager,
        dispatcher = dispatcher,
        isLoggingRequests = isLoggingRequests,
    )

    val user = UserApiClient(core = core)
    val twoStep = TwoStepApiClient(core = core)
    val stream = StreamApiClient(core = core)
    val downloads = DownloadsApiClient(core = core)
    val subtitles = SubtitlesApiClient(core = core)
    val playbackPreferences = PlaybackPreferences(dataStore = dataStore)
    val librarySelections = LibrarySelections(dataStore = dataStore)
    val recentSearches = RecentSearches(dataStore = dataStore, sessionManager = sessionManager)
    val shownRequestNews = ShownNews(dataStore = dataStore, key = "SHOWN_REQUEST_NEWS")
    val shownHouseholdNews = ShownNews(dataStore = dataStore, key = "SHOWN_HOUSEHOLD_NEWS")
    val notifications = NotificationsClient(core = core)
    val admin = AdminApiClient(core = core, notifications = notifications)
    val serverImport = ImportApiClient(core = core)
    val serverDownloads = ServerDownloadsApiClient(core = core)
    val releaseProviders = ReleaseProvidersApiClient(core = core)
    val acquisitions = AcquisitionsApiClient(core = core, notifications = notifications.notifications)
    val automation = AutomationApiClient(core = core)
    val policies = PoliciesApiClient(core = core)
    val programImports = ProgramImportsApiClient(core = core)
    val images = ImagesApiClient(core = core)
    val themes = ThemeApiClient(core = core)
    val scenes = SceneApiClient(core = core)
    val cinema = CinemaApiClient(core = core)
    val library = LibraryApiClient(core = core, dataStore = dataStore)
    val music = MusicApiClient(core = core)
    val musicListens = MusicListensApiClient(core = core)
    val musicQueue = MusicQueueStore(dataStore = dataStore, sessionManager = sessionManager)
    val podcasts = PodcastsApiClient(core = core)
    val books = BookApiClient(core = core, dataStore = dataStore)
    val audiobooks = AudiobooksApiClient(core = core, onChanged = books::onChanged)
    val together = TogetherClient(core = core)
    val playlists = PlaylistsApiClient(core = core)
    val musicPlaylists = MusicPlaylistsApiClient(core = core)
    val playlistPeople = PlaylistPeopleApiClient(core = core)
    val mediaEdit = MediaEditApiClient(core = core)
    val collections = CollectionsApiClient(core = core)
    val bulk = BulkApiClient(core = core)
    val preparedVersions = PreparedVersionsApiClient(core = core)
    val renames = RenameApiClient(core)
    val storage = StorageApiClient(core = core)
    val newEpisodes = NewEpisodesApiClient(core = core, notifications = notifications)
    val household = HouseholdApiClient(core = core, notifications = notifications.notifications)
    val liveTv = LiveTvApiClient(core)
    val tvReminders = TvReminders(liveTv, sessionManager, dataStore, notifications.notifications)
    val calendar = CalendarApiClient(core = core)
    val calendarPreferences = CalendarPreferences(dataStore = dataStore, sessionManager = sessionManager)
    val requests = RequestsApiClient(core = core, notifications = notifications.notifications)
    val problems = ProblemsApiClient(core = core)
    val metadataRefresh = MetadataRefreshApiClient(core = core)
    val settings = SettingsApiClient(core = core)
    val settingsPreferences = SettingsPreferences(dataStore = dataStore)
    val scrobbling = ScrobblingApiClient(core = core)
    val activity = ActivityApiClient(core = core)
    val statistics = StatisticsApiClient(core = core)
    val activityStatus = ActivityStatus(core, notifications.notifications)
    val activityStore = anystream.client.api.ActivityStore(core, notifications.notifications, activityStatus.snapshot)

    init {
        core.cache.follow(notifications.notifications)
    }
}
