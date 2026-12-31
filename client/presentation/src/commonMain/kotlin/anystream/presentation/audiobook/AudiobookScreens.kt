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
package anystream.presentation.audiobook

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.client.downloads.toAudioDownload
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.presentation.books.BookMarks
import anystream.presentation.books.produceBookMarks
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.downloads.AudioDownloadModel
import anystream.presentation.downloads.produceAudioDownload
import anystream.presentation.manage.TitleOptions
import anystream.presentation.manage.produceTitleOptions
import anystream.presentation.music.MusicState
import anystream.presentation.music.loadDetails
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** The player sends its last position while it closes. */
private val RELOAD_DELAY = 1.seconds

/** How the user browses audiobooks, kept while other screens are open. */
@Stable
class AudiobookSessions {
    private class Session {
        var selection by mutableStateOf(AudiobookSelection())
    }

    private val sessions = mutableMapOf<LibraryId, Session>()

    private fun session(libraryId: LibraryId) = sessions.getOrPut(libraryId, ::Session)

    internal operator fun get(libraryId: LibraryId): AudiobookSelection = session(libraryId).selection

    internal operator fun set(
        libraryId: LibraryId,
        selection: AudiobookSelection,
    ) {
        session(libraryId).selection = selection
    }
}

data class AudiobookLibraryScreenProps(
    val libraryId: LibraryId,
    /** Null for all books. */
    val group: AudiobookGroupKey? = null,
    val sessions: AudiobookSessions,
    val lastLoaded: LastLoaded = LastLoaded(),
)

data class AudiobookLibraryScreenModel(
    /** Of the author or series if there is a [group], else of the library. */
    val title: String,
    val libraryId: LibraryId,
    val group: AudiobookGroupKey? = null,
    /** All books of the library. */
    val state: MusicState<AudiobooksResponse>,
    val selection: AudiobookSelection = AudiobookSelection(),
    val onSelectionChange: (AudiobookSelection) -> Unit = {},
    val marks: BookMarks = BookMarks(),
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class AudiobookLibraryScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<AudiobookLibraryScreenProps, AudiobookLibraryScreenModel> {
    @Composable
    override fun model(props: AudiobookLibraryScreenProps): AudiobookLibraryScreenModel {
        val libraryId = props.libraryId
        val libraries by client.library.libraries.collectAsState()
        val revision by client.books.revision.collectAsState()
        return AudiobookLibraryScreenModel(
            title = props.group?.name ?: libraries.firstOrNull { it.id == libraryId }?.name.orEmpty(),
            libraryId = libraryId,
            group = props.group,
            state = loadDetails(client, libraryId, props.lastLoaded, { libraryId }, revision) { client.audiobooks.getBooks(libraryId) },
            selection = props.sessions[libraryId],
            onSelectionChange = { props.sessions[libraryId] = it },
            marks = produceBookMarks(client),
        )
    }
}

data class AudiobookScreenProps(
    val bookId: MetadataId,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onDownloadsClicked: () -> Unit = {},
)

data class AudiobookScreenModel(
    val state: MusicState<AudiobookResponse>,
    /** False starts the book from the beginning. */
    val onFinishedChange: (isFinished: Boolean) -> Unit = {},
    /** The player has changed the position or the speed. */
    val onPlayed: () -> Unit = {},
    /** Null when it can't be downloaded. */
    val download: AudioDownloadModel? = null,
    val options: TitleOptions = TitleOptions(),
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class AudiobookScreenPresenter(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) : Presenter<AudiobookScreenProps, AudiobookScreenModel> {
    @Composable
    override fun model(props: AudiobookScreenProps): AudiobookScreenModel {
        val scope = rememberCoroutineScope()
        val revision by client.books.revision.collectAsState()
        var message by remember { mutableStateOf<String?>(null) }
        val state = loadDetails(client, props.bookId, props.lastLoaded, AudiobookResponse::libraryId, revision) {
            client.audiobooks.getBook(props.bookId)
        }
        val content = (state as? MusicState.Loaded)?.content
        return AudiobookScreenModel(
            state = state,
            options = produceTitleOptions(
                client = client,
                id = props.bookId,
                page = Routes.Audiobook(props.bookId),
                rating = content?.personalRating,
                averageRating = content?.averageRating,
                isManaged = content?.personalRating != null,
                onChange = client.books::onChanged,
            ),
            download = produceAudioDownload(downloads, content?.toAudioDownload(), props.onDownloadsClicked),
            onFinishedChange = { isFinished ->
                scope.launch {
                    try {
                        client.audiobooks.setFinished(props.bookId, isFinished)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        message = "Couldn't save your change. Try again."
                    }
                }
            },
            onPlayed = client.books::onChanged,
            message = message,
            onMessageShown = { message = null },
        )
    }
}

/** Calls [onReload] once the book on the page has left the player. */
@Composable
fun ReloadAfterPlaying(
    isInPlayer: Boolean,
    onReload: () -> Unit,
) {
    val currentOnReload by rememberUpdatedState(onReload)
    var wasInPlayer by remember { mutableStateOf(false) }
    LaunchedEffect(isInPlayer) {
        if (isInPlayer) {
            wasInPlayer = true
        } else if (wasInPlayer) {
            delay(RELOAD_DELAY)
            wasInPlayer = false
            currentOnReload()
        }
    }
}
