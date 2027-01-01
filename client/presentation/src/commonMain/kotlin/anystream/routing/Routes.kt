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
package anystream.routing

import anystream.models.CollectionId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.TagId
import anystream.models.UserListId
import anystream.models.api.TvPlayback
import anystream.presentation.settings.things.ThingKind
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.time.Duration

@Serializable
sealed class Routes {
    abstract val path: String

    @Serializable
    data object Welcome : Routes() {
        override val path: String = "welcome"
    }

    @Serializable
    data object Login : Routes() {
        override val path: String = "login"
    }

    @Serializable
    data object SignUp : Routes() {
        override val path: String = "signup"
    }

    @Serializable
    data object Home : Routes() {
        override val path: String = "home"
    }

    @Serializable
    data object Search : Routes() {
        override val path: String = "search"
    }

    /** All libraries and the lists of the user. */
    @Serializable
    data object Libraries : Routes() {
        override val path: String = "libraries"
    }

    @Serializable
    data object Watchlist : Routes() {
        override val path: String = "watchlist"
    }

    @Serializable
    class PairingScanner(
        /** What the app was opened with, null to scan a code. It isn't used again after a restart. */
        @Transient
        val link: String? = null,
    ) : Routes() {
        override val path: String = "pairing-scanner"

        // Another link replaces the one that is open.
        override fun equals(other: Any?): Boolean = other is PairingScanner

        override fun hashCode(): Int = path.hashCode()
    }

    @Serializable
    @Poko
    class Library(
        val libraryId: LibraryId,
        /** Opened with this filter, which the library doesn't have when it is opened the next time. */
        val genre: TagId? = null,
    ) : Routes() {
        override val path: String = "library/${libraryId.value}" + genre?.let { "/genre/${it.value}" }.orEmpty()
    }

    @Serializable
    data class Album(
        val albumId: MetadataId,
    ) : Routes() {
        override val path: String = "album/${albumId.value}"
    }

    @Serializable
    data class Artist(
        val artistId: MetadataId,
    ) : Routes() {
        override val path: String = "artist/${artistId.value}"
    }

    @Serializable
    data class Audiobook(
        val bookId: MetadataId,
    ) : Routes() {
        override val path: String = "audiobook/${bookId.value}"
    }

    @Serializable
    data object Podcasts : Routes() {
        override val path: String = "podcasts"
    }

    @Serializable
    data class Podcast(
        val podcastId: MetadataId,
    ) : Routes() {
        override val path: String = "podcasts/${podcastId.value}"
    }

    /** The books of an author or a series. */
    @Serializable
    data class AudiobookGroup(
        val libraryId: LibraryId,
        val name: String,
        val isSeries: Boolean,
    ) : Routes() {
        override val path: String = "library/$libraryId/${if (isSeries) "series" else "authors"}/$name"
    }

    @Serializable
    data class Book(
        val bookId: MetadataId,
    ) : Routes() {
        override val path: String = "book/${bookId.value}"
    }

    /** The name is what books have in common, authors have no page without them. */
    @Serializable
    data class BookAuthor(
        val name: String,
    ) : Routes() {
        override val path: String = "author/$name"
    }

    @Serializable
    data class BookSeries(
        val libraryId: LibraryId,
        val name: String,
    ) : Routes() {
        override val path: String = "library/$libraryId/series/$name"
    }

    @Serializable
    data class ReadBook(
        val bookId: MetadataId,
        /** Null for the file that was read last, or else the best one. */
        val mediaLinkId: MediaLinkId? = null,
    ) : Routes() {
        override val path: String = "read/${bookId.value}" + mediaLinkId?.let { "/${it.value}" }.orEmpty()
    }

    @Serializable
    data class Details(
        val metadataId: MetadataId,
    ) : Routes() {
        override val path: String = "media/${metadataId.value}"
    }

    @Serializable
    data class Person(
        val personId: TagId,
    ) : Routes() {
        override val path: String = "person/${personId.value}"
    }

    @Serializable
    data class Player(
        val mediaLinkId: MediaLinkId,
        /** What goes on after it, else the next episode does. */
        val playlistId: UserListId? = null,
        /** Where to start instead of the last position. */
        val startAt: Duration? = null,
        /** What is on when a channel is played. */
        val airing: TvPlayback? = null,
    ) : Routes() {
        override val path: String = "player/${mediaLinkId.value}"
    }

    @Serializable
    data object Playlists : Routes() {
        override val path: String = "playlists"
    }

    @Serializable
    data class Playlist(
        val playlistId: UserListId,
    ) : Routes() {
        override val path: String = "playlists/$playlistId"
    }

    @Serializable
    data object MusicPlaylists : Routes() {
        override val path: String = "music/playlists"
    }

    @Serializable
    data class MusicPlaylist(
        val playlistId: UserListId,
    ) : Routes() {
        override val path: String = "music/playlists/$playlistId"
    }

    /** Those with titles of the library. */
    @Serializable
    data class Collections(
        val libraryId: LibraryId,
    ) : Routes() {
        override val path: String = "library/$libraryId/collections"
    }

    @Serializable
    data class Collection(
        val collectionId: CollectionId,
    ) : Routes() {
        override val path: String = "collections/$collectionId"
    }

    @Serializable
    data object Profiles : Routes() {
        override val path: String = "profiles"
    }

    @Serializable
    data object History : Routes() {
        override val path: String = "history"
    }

    @Serializable
    data object Stats : Routes() {
        override val path: String = "history/stats"
    }

    @Serializable
    data object LiveTv : Routes() {
        override val path = "live-tv"
    }

    @Serializable
    data object NewEpisodes : Routes() {
        override val path: String = "new-episodes"
    }

    @Serializable
    data object ProblemReports : Routes() {
        override val path: String = "problems"
    }

    /** The list of all settings, and the first page of its tab. */
    @Serializable
    data object Settings : Routes() {
        override val path: String = "settings"
    }

    @Serializable
    data class SettingsPage(
        /** The id of a [anystream.models.api.SettingPage]. */
        val page: String,
        @Transient
        val place: PlaceRequest = PlaceRequest(null),
    ) : Routes() {
        override val path: String = "settings/$page"
    }

    /** The page of a thing, below the page of the settings with the list. */
    @Serializable
    data class SettingsThing(
        val page: String,
        val kind: ThingKind,
        val id: String,
    ) : Routes() {
        override val path: String = "settings/$page/${kind.path}/$id"
    }

    /** Below the overview of the server. */
    @Serializable
    data class Overview(
        val page: OverviewPage,
        /** Of the activity, the task that is shown at first. */
        val taskId: String? = null,
    ) : Routes() {
        override val path: String = "settings/overview/${page.path}"
    }

    /** What is saved on this device. */
    @Serializable
    data object Saved : Routes() {
        override val path: String = "saved"
    }

    /** A movie or show that isn't in the library, by its id at the metadata provider. */
    @Serializable
    data class NewTitle(
        val remoteId: String,
    ) : Routes() {
        override val path: String = "title/$remoteId"
    }

    /** Waits for a title that is on its way, and plays it. */
    @Serializable
    data class PlayWhenReady(
        /** Of the server, or of the metadata provider for one that the server doesn't have. */
        val titleId: String,
        val isStored: Boolean,
    ) : Routes() {
        override val path: String = "play-when-ready/$titleId"
    }

    /** What the user has requested. */
    @Serializable
    data object Requests : Routes() {
        override val path: String = "requests"
    }

    /** What all users have requested, for those who manage downloads. */
    @Serializable
    data object RequestsToReview : Routes() {
        override val path: String = "downloads/requests"
    }

    /** What the server downloads. Devices can still have stored a page with the usual name, which was for what they saved. */
    @Serializable
    @SerialName("server-downloads")
    data object Downloads : Routes() {
        override val path: String = "downloads"
    }

    /** For administrators, everything about one stream. */
    @Serializable
    data class PlayingDetails(
        val sessionId: PlaybackSessionId,
    ) : Routes() {
        override val path: String = "settings/overview/playing/${sessionId.value}"
    }

    companion object {
        private const val OVERVIEW = "overview"

        // Neither is made with this class, the routes don't exist before it.
        val LOGIN_STACK: List<Routes> by lazy { listOf(Welcome, Login) }

        /** The first page of each tab in the apps. */
        val TABS: List<Routes> by lazy { listOf(Home, Libraries, Search, Settings) }

        internal fun isFirstPage(route: Routes): Boolean = route in TABS

        /** TVs also have a tab for each library. Elsewhere libraries open on top of one of the [TABS]. */
        fun isTab(route: Routes): Boolean = isFirstPage(route) || (route is Library && route.genre == null)

        /** Whether it fills the screen and plays by itself, now or in a moment. */
        fun isPlayer(route: Routes?): Boolean = route is Player || route is PlayWhenReady

        /** What is open above [Settings] when [route] is shown, it is the last one. Null for one that isn't part of them. */
        fun settingsPath(route: Routes): List<Routes>? =
            when (route) {
                Settings -> emptyList()
                is SettingsPage -> listOf(route)
                is SettingsThing -> listOf(SettingsPage(route.page), route)
                is Overview, is PlayingDetails -> listOf(SettingsPage(OVERVIEW), route)
                else -> null
            }

        fun isOnboardingRoute(route: Routes): Boolean {
            return when (route) {
                Login,
                SignUp,
                Welcome,
                -> true

                is Album,
                is Artist,
                is Audiobook,
                is AudiobookGroup,
                is Book,
                is BookAuthor,
                is BookSeries,
                is Collection,
                is Collections,
                is Details,
                Downloads,
                History,
                Home,
                Libraries,
                is Library,
                is MusicPlaylist,
                MusicPlaylists,
                LiveTv,
                NewEpisodes,
                is NewTitle,
                is Overview,
                is PairingScanner,
                is Person,
                is PlayWhenReady,
                is Player,
                is PlayingDetails,
                is Playlist,
                Playlists,
                is Podcast,
                Podcasts,
                ProblemReports,
                Profiles,
                is ReadBook,
                Requests,
                RequestsToReview,
                Saved,
                Search,
                Settings,
                is SettingsPage,
                is SettingsThing,
                Stats,
                Watchlist,
                -> false
            }
        }
    }
}
