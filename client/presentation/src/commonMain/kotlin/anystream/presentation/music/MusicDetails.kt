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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.downloads.Downloads
import anystream.client.downloads.toAudioDownload
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicTrack
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.AudioDownloadModel
import anystream.presentation.downloads.produceAudioDownload
import anystream.presentation.manage.TitleOptions
import anystream.presentation.manage.produceTitleOptions
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlin.time.Duration.Companion.milliseconds

internal val REFETCH_DEBOUNCE = 500.milliseconds

sealed interface MusicState<out T> {
    data object Loading : MusicState<Nothing>

    data class Loaded<T>(
        val content: T,
    ) : MusicState<T>

    /** Also when the server is too old for music. */
    data object NotFound : MusicState<Nothing>

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : MusicState<Nothing>
}

data class MusicDetailsProps(
    val id: MetadataId,
    val lastLoaded: LastLoaded = LastLoaded(),
    /** Only albums can be downloaded. */
    val onDownloadsClicked: () -> Unit = {},
)

data class AlbumScreenModel(
    val state: MusicState<MusicAlbumResponse>,
    val adding: AddToMusicPlaylistModel = AddToMusicPlaylistModel(),
    val mix: MusicMixModel = MusicMixModel(),
    /** Null when it can't be downloaded. */
    val download: AudioDownloadModel? = null,
    /** Also of its tracks. */
    val options: TitleOptions = TitleOptions(),
) : ScreenModel

data class ArtistScreenModel(
    val state: MusicState<MusicArtistResponse>,
    val adding: AddToMusicPlaylistModel = AddToMusicPlaylistModel(),
    val mix: MusicMixModel = MusicMixModel(),
    val options: TitleOptions = TitleOptions(),
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class AlbumScreenPresenter(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) : Presenter<MusicDetailsProps, AlbumScreenModel> {
    @Composable
    override fun model(props: MusicDetailsProps): AlbumScreenModel {
        var revision by remember { mutableIntStateOf(0) }
        val state = loadDetails(client, props.id, props.lastLoaded, MusicAlbumResponse::libraryId, revision) {
            client.music.getAlbum(props.id)
        }
        val content = (state as? MusicState.Loaded)?.content
        return AlbumScreenModel(
            state,
            produceAddToMusicPlaylist(client),
            produceMusicMix(client),
            produceAudioDownload(downloads, content?.toAudioDownload(), props.onDownloadsClicked),
            produceTitleOptions(
                client = client,
                id = props.id,
                page = Routes.Album(props.id),
                rating = content?.personalRating,
                averageRating = content?.averageRating,
                onChange = { revision += 1 },
            ),
        )
    }
}

@SingleIn(AppScope::class)
@Inject
class ArtistScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<MusicDetailsProps, ArtistScreenModel> {
    @Composable
    override fun model(props: MusicDetailsProps): ArtistScreenModel {
        var revision by remember { mutableIntStateOf(0) }
        return ArtistScreenModel(
            loadDetails(client, props.id, props.lastLoaded, MusicArtistResponse::libraryId, revision) { client.music.getArtist(props.id) },
            produceAddToMusicPlaylist(client),
            produceMusicMix(client),
            produceTitleOptions(client, props.id, Routes.Artist(props.id), onChange = { revision += 1 }),
        )
    }
}

/** Tracks on several discs are shown under the number of their disc, it is null when there is only one. */
fun MusicAlbumResponse.discs(): List<Pair<Int?, List<MusicTrack>>> {
    val discs = tracks.groupBy(MusicTrack::disc).toList()
    return if (discs.size == 1) listOf(null to tracks) else discs
}

/**
 * Follows changes in the library without going back to a spinner.
 *
 * @param revision loads the content again when it changes.
 */
@Composable
internal fun <T : Any> loadDetails(
    client: AnyStreamClient,
    id: Any,
    lastLoaded: LastLoaded,
    libraryId: (T) -> LibraryId?,
    revision: Int = 0,
    load: suspend () -> T,
): MusicState<T> {
    val currentLibraryId by rememberUpdatedState(libraryId)
    val currentLoad by rememberUpdatedState(load)
    var retryTick by remember { mutableIntStateOf(0) }
    return key(id, retryTick) {
        @Suppress("UNCHECKED_CAST")
        var state by remember { mutableStateOf(lastLoaded.content as? MusicState<T> ?: MusicState.Loading) }
        var refetchTick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            client.notifications.notifications
                .filter { change ->
                    val shown = (state as? MusicState.Loaded)?.content?.let(currentLibraryId)
                    change is Notification.SessionReady ||
                        (change is Notification.MediaChanged && (shown == null || change.libraryId == shown))
                }.debounce(REFETCH_DEBOUNCE)
                .collect { refetchTick += 1 }
        }
        LaunchedEffect(refetchTick, revision) {
            val loaded = try {
                MusicState.Loaded(currentLoad())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Only older servers don't know the address, and they wouldn't have sent what is shown.
                val isUnexpected = e is NoTransformationFoundException && state is MusicState.Loaded
                if (e.isNotFound && !isUnexpected) MusicState.NotFound else MusicState.LoadingFailed(onRetry = { retryTick += 1 })
            }
            // What was shown before is better than an error.
            if (loaded is MusicState.LoadingFailed && state is MusicState.Loaded) return@LaunchedEffect
            state = loaded
            lastLoaded.content = loaded as? MusicState.Loaded
        }
        state
    }
}

private val Throwable.isNotFound: Boolean
    get() = this is NoTransformationFoundException || (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
