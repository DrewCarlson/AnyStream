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
import anystream.models.TagId
import anystream.models.UserListId
import dev.drewhamilton.poko.Poko
import kotlin.time.Duration

sealed class Routes {
    abstract val path: String

    data object Welcome : Routes() {
        override val path: String = "welcome"
    }

    data object Login : Routes() {
        override val path: String = "login"
    }

    data object SignUp : Routes() {
        override val path: String = "signup"
    }

    data object Home : Routes() {
        override val path: String = "home"
    }

    data object Search : Routes() {
        override val path: String = "search"
    }

    data object PairingScanner : Routes() {
        override val path: String = "pairing-scanner"
    }

    @Poko
    class Library(
        val libraryId: LibraryId,
    ) : Routes() {
        override val path: String = "library/${libraryId.value}"
    }

    data class Album(
        val albumId: MetadataId,
    ) : Routes() {
        override val path: String = "album/${albumId.value}"
    }

    data class Artist(
        val artistId: MetadataId,
    ) : Routes() {
        override val path: String = "artist/${artistId.value}"
    }

    data class Audiobook(
        val bookId: MetadataId,
    ) : Routes() {
        override val path: String = "audiobook/${bookId.value}"
    }

    /** The books of an author or a series. */
    data class AudiobookGroup(
        val libraryId: LibraryId,
        val name: String,
        val isSeries: Boolean,
    ) : Routes() {
        override val path: String = "library/$libraryId/${if (isSeries) "series" else "authors"}/$name"
    }

    data class Book(
        val bookId: MetadataId,
    ) : Routes() {
        override val path: String = "book/${bookId.value}"
    }

    data class BookSeries(
        val libraryId: LibraryId,
        val name: String,
    ) : Routes() {
        override val path: String = "library/$libraryId/series/$name"
    }

    data class ReadBook(
        val bookId: MetadataId,
        /** Null for the file that was read last, or else the best one. */
        val mediaLinkId: MediaLinkId? = null,
    ) : Routes() {
        override val path: String = "read/${bookId.value}" + mediaLinkId?.let { "/${it.value}" }.orEmpty()
    }

    data class Details(
        val metadataId: MetadataId,
    ) : Routes() {
        override val path: String = "media/${metadataId.value}"
    }

    data class Person(
        val personId: TagId,
    ) : Routes() {
        override val path: String = "person/${personId.value}"
    }

    data class Player(
        val mediaLinkId: MediaLinkId,
        /** What goes on after it, else the next episode does. */
        val playlistId: UserListId? = null,
        /** Where to start instead of the last position. */
        val startAt: Duration? = null,
    ) : Routes() {
        override val path: String = "player/${mediaLinkId.value}"
    }

    data object Playlists : Routes() {
        override val path: String = "playlists"
    }

    data class Playlist(
        val playlistId: UserListId,
    ) : Routes() {
        override val path: String = "playlists/$playlistId"
    }

    data object MusicPlaylists : Routes() {
        override val path: String = "music/playlists"
    }

    data class MusicPlaylist(
        val playlistId: UserListId,
    ) : Routes() {
        override val path: String = "music/playlists/$playlistId"
    }

    /** Those with titles of the library. */
    data class Collections(
        val libraryId: LibraryId,
    ) : Routes() {
        override val path: String = "library/$libraryId/collections"
    }

    data class Collection(
        val collectionId: CollectionId,
    ) : Routes() {
        override val path: String = "collections/$collectionId"
    }

    data object Profile : Routes() {
        override val path: String = "profile"
    }

    data object Profiles : Routes() {
        override val path: String = "profiles"
    }

    data object Account : Routes() {
        override val path: String = "settings/account"
    }

    data object History : Routes() {
        override val path: String = "history"
    }

    data object Stats : Routes() {
        override val path: String = "history/stats"
    }

    data object Downloads : Routes() {
        override val path: String = "downloads"
    }

    data object NewEpisodes : Routes() {
        override val path: String = "new-episodes"
    }

    data object ProblemReports : Routes() {
        override val path: String = "problems"
    }

    data object PlaybackSettings : Routes() {
        override val path: String = "settings/playback"
    }

    data object HomeSettings : Routes() {
        override val path: String = "settings/home"
    }

    data object SubtitleSettings : Routes() {
        override val path: String = "settings/subtitles"
    }

    /** For administrators, null for the overview. */
    data class Server(
        val page: ServerPage? = null,
    ) : Routes() {
        override val path: String = "server" + page?.let { "/${it.name.lowercase()}" }.orEmpty()
    }

    companion object {
        val LOGIN_STACK = listOf(Welcome, Login)

        fun isOnboardingRoute(route: Routes): Boolean {
            return when (route) {
                Login,
                SignUp,
                Welcome,
                -> true

                Account,
                is Album,
                is Artist,
                is Audiobook,
                is AudiobookGroup,
                is Book,
                is BookSeries,
                is Collection,
                is Collections,
                is Details,
                Downloads,
                History,
                Home,
                HomeSettings,
                is Library,
                is MusicPlaylist,
                MusicPlaylists,
                NewEpisodes,
                PairingScanner,
                is Person,
                PlaybackSettings,
                is Player,
                is Playlist,
                Playlists,
                ProblemReports,
                Profile,
                Profiles,
                is ReadBook,
                Search,
                is Server,
                SubtitleSettings,
                Stats,
                -> false
            }
        }
    }
}
