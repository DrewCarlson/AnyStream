/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.presentation.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.Library
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.library.LibraryPage
import anystream.presentation.library.LibraryPages
import anystream.presentation.library.filterCount
import anystream.presentation.library.loadPages
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

data class MusicLibraryScreenProps(
    val library: Library,
    val session: MusicLibrarySession,
    val lastLoaded: LastLoaded = LastLoaded(),
)

@SingleIn(AppScope::class)
@Inject
class MusicLibraryScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<MusicLibraryScreenProps, MusicLibraryScreenModel> {
    @Composable
    override fun model(props: MusicLibraryScreenProps): MusicLibraryScreenModel {
        val libraryId = props.library.id
        val pages = client.loadPages<MusicSelection, Any>(
            libraryId = libraryId,
            session = props.session,
            lastLoaded = props.lastLoaded,
            id = { if (it is MusicAlbum) it.id else (it as MusicArtist).id },
            queryOf = { selection -> selection.query.takeIf { !selection.showsArtists } },
        ) { selection, offset, limit ->
            if (selection.showsArtists) {
                client.music.getArtists(libraryId, offset, limit, selection.isArtistsDescending).run { LibraryPage(artists, total) }
            } else {
                client.music.getAlbums(libraryId, offset, limit, selection.query).run { LibraryPage(albums, total) }
            }
        }
        val listens = props.session.listens
        var refreshes by remember { mutableIntStateOf(0) }
        LaunchedEffect(libraryId, refreshes) { listens.refresh(client, libraryId) }
        return when (pages) {
            LibraryPages.Loading -> MusicLibraryScreenModel.Loading

            is LibraryPages.LoadingFailed -> MusicLibraryScreenModel.LoadingFailed(pages.onRetry)

            is LibraryPages.Loaded -> MusicLibraryScreenModel.Loaded(
                library = props.library,
                selection = pages.selection,
                loadedSelection = pages.loadedSelection,
                onSelectionChange = { props.session.selection = it },
                albums = remember(pages.items) { pages.items.filterIsInstance<MusicAlbum>() },
                artists = remember(pages.items) { pages.items.filterIsInstance<MusicArtist>() },
                listens = listens.content.takeIf { pages.loadedSelection.run { !showsArtists && query.filterCount == 0 } },
                total = pages.total,
                filters = pages.filters,
                paging = pages.paging,
                onLoadMore = pages.onLoadMore,
                letters = pages.letters,
                onJumpTo = pages.onJumpTo,
                isRefreshing = pages.isRefreshing,
                onRefresh = {
                    refreshes += 1
                    pages.onRefresh()
                },
                message = pages.message,
                onMessageShown = pages.onMessageShown,
            )
        }
    }
}
