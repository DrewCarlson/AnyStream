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
package anystream.presentation.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Permission
import anystream.models.TvShow
import anystream.models.api.Audiobook
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.savedSummary
import anystream.presentation.music.REFETCH_DEBOUNCE
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** How many covers a tile shows. */
private const val COVERS = 3

private val NEWEST = LibraryQuery(LibrarySort.ADDED)

data class LibrariesScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    /** Produces the screen of a library, which replaces the tiles when it is the only one. Without it there is always a tile. */
    val libraryModel: (@Composable (LibraryId, LastLoaded) -> ScreenModel)? = null,
)

@SingleIn(AppScope::class)
@Inject
class LibrariesScreenPresenter(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) : Presenter<LibrariesScreenProps, LibrariesScreenModel> {
    private data class Preview(
        val count: Int,
        val coverIds: List<MetadataId>,
    )

    /** Stays while other screens are open. */
    @Stable
    private class Content {
        var previews by mutableStateOf(emptyMap<LibraryId, Preview>())

        /** Whether the server has told the libraries, else they are the stored ones. */
        var isLoaded by mutableStateOf(false)

        private val screens = mutableMapOf<LibraryId, LastLoaded>()

        fun lastLoadedOf(libraryId: LibraryId): LastLoaded = screens.getOrPut(libraryId, ::LastLoaded)
    }

    @Composable
    override fun model(props: LibrariesScreenProps): LibrariesScreenModel {
        val libraries by client.library.libraries.collectAsState()
        val newEpisodes by client.newEpisodes.unseenCount.collectAsState()
        val hasLiveTv by client.tvReminders.isSupported.collectAsState()
        val requests = requestsBadge()
        val saved by remember {
            downloads?.run { combine(items, audio) { videos, audio -> savedSummary(videos.orEmpty(), audio.orEmpty()) } } ?: flowOf(null)
        }.collectAsState(null)
        val content = remember(props.lastLoaded) {
            props.lastLoaded.content as? Content ?: Content().also { props.lastLoaded.content = it }
        }
        var loads by remember { mutableIntStateOf(0) }
        var hasFailed by remember { mutableStateOf(false) }
        var isRefreshing by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            client.notifications.notifications
                .filter { it is Notification.MediaChanged || it is Notification.SessionReady }
                .debounce(REFETCH_DEBOUNCE)
                .collect { loads += 1 }
        }
        LaunchedEffect(content, loads) {
            try {
                client.library.getLibraries()
                content.isLoaded = true
                hasFailed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
                // Without any library the screen says so in their place.
                if (isRefreshing && libraries.isNotEmpty()) message = "Couldn't refresh."
            }
            isRefreshing = false
        }

        val libraryModel = props.libraryModel
        val onlyLibrary = libraries.singleOrNull().takeIf { libraryModel != null }
        // The stored libraries don't wait for the server.
        LaunchedEffect(content, libraries, loads, onlyLibrary) {
            if (onlyLibrary == null) loadPreviews(libraries, content)
        }

        val previews = content.previews
        return LibrariesScreenModel(
            libraries = remember(libraries, previews, content.isLoaded) {
                libraries
                    .map { library -> previews[library.id].let { LibraryTileModel(library, it?.count, it?.coverIds.orEmpty()) } }
                    .takeIf { it.isNotEmpty() || content.isLoaded }
            },
            lists = remember(libraries, newEpisodes, saved, requests, hasLiveTv) {
                libraryLists(libraries, newEpisodes, canSave = downloads != null, saved, requests, hasLiveTv == true)
            },
            onlyLibrary = if (onlyLibrary == null || libraryModel == null) {
                null
            } else {
                key(onlyLibrary.id) { libraryModel(onlyLibrary.id, content.lastLoadedOf(onlyLibrary.id)) }
            },
            hasFailed = hasFailed,
            isRefreshing = isRefreshing,
            onRefresh = {
                isRefreshing = true
                loads += 1
            },
            message = message,
            onMessageShown = { message = null },
        )
    }

    /** Null for users without requests who can't have any, or who have better ways to get something. */
    @Composable
    private fun requestsBadge(): Int? {
        val own by client.requests.own.collectAsState()
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val asks = own?.canRequest == true && !Permission.check(Permission.ManageTorrents, permissions.orEmpty())
        return own?.takeIf { asks || it.latest.isNotEmpty() }?.news?.size
    }

    private suspend fun loadPreviews(
        libraries: List<Library>,
        content: Content,
    ) = coroutineScope {
        libraries.forEach { library ->
            launch {
                try {
                    loadPreview(library)?.let { content.previews += library.id to it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // The library can be opened without it.
                }
            }
        }
    }

    private suspend fun loadPreview(library: Library): Preview? =
        when (library.mediaKind) {
            MediaKind.MOVIE -> {
                val response = client.library.getMovies(library.id, offset = 0, limit = COVERS, query = NEWEST)
                Preview(response.total, response.movies.take(COVERS).map(Movie::id))
            }

            MediaKind.TV -> {
                val response = client.library.getTvShows(library.id, offset = 0, limit = COVERS, query = NEWEST)
                Preview(response.total ?: response.tvShows.size, response.tvShows.take(COVERS).map(TvShow::id))
            }

            MediaKind.MUSIC -> {
                val response = client.music.getAlbums(library.id, offset = 0, limit = COVERS, query = NEWEST)
                Preview(response.total, response.albums.map { it.coverId ?: it.id })
            }

            MediaKind.BOOK -> {
                val response = client.books.getBooks(library.id, offset = 0, limit = COVERS, query = NEWEST)
                Preview(response.total, response.books.map { it.coverId ?: it.id })
            }

            MediaKind.AUDIOBOOK -> {
                val books = client.audiobooks.getBooks(library.id).books
                Preview(books.size, books.sortedByDescending(Audiobook::addedAt).take(COVERS).map { it.coverId ?: it.id })
            }

            else -> {
                null
            }
        }
}
