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
package anystream.presentation.books

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.BookFormat
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.SaveReadingProgress
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.settings.pages.SettingsPlatform
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

private val SAVE_DEBOUNCE = 1.seconds
private val MAX_RETRY_DELAY = 30.seconds

data class BookReaderScreenProps(
    val bookId: MetadataId,
    /** Null for the file that was read last, or else the best one. */
    val mediaLinkId: MediaLinkId? = null,
)

data class ReadingPosition(
    /** The page or chapter, from 0. */
    val position: Int,
    /** How much of the chapter is read, from 0 to 1. */
    val part: Float = 0f,
)

sealed interface BookReaderScreenModel : ScreenModel {
    data object Loading : BookReaderScreenModel

    data class Loaded(
        val opened: OpenBookResponse,
        /** Where the user goes on. */
        val start: ReadingPosition,
        /** Can be called as often as needed. */
        val onPositionChange: (ReadingPosition) -> Unit = {},
        val isRightToLeft: Boolean = false,
        val onRightToLeftChange: (Boolean) -> Unit = {},
        /** Of the text of an EPUB, and whether two pages are next to each other. */
        val style: ReaderStyle = ReaderStyle(),
        val onStyleChange: (ReaderStyle) -> Unit = {},
        /** Whether pages are as wide as the screen of a TV, which then moves over them. */
        val fitsWidth: Boolean = false,
        val onFitsWidthChange: (Boolean) -> Unit = {},
        /** Whether the user has to be told how to read with a remote control. */
        val showsKeys: Boolean = false,
        val onKeysSeen: () -> Unit = {},
        /** For new addresses, they only work for some hours. */
        val onReopen: () -> Unit = {},
    ) : BookReaderScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
    ) : BookReaderScreenModel
}

@SingleIn(AppScope::class)
@Inject
class BookReaderScreenPresenter(
    private val client: AnyStreamClient,
    private val platform: SettingsPlatform = SettingsPlatform(),
) : Presenter<BookReaderScreenProps, BookReaderScreenModel> {
    @Composable
    override fun model(props: BookReaderScreenProps): BookReaderScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        return key(props, retryTick) { openBook(props, onRetry = { retryTick += 1 }) }
    }

    @Composable
    private fun openBook(
        props: BookReaderScreenProps,
        onRetry: () -> Unit,
    ): BookReaderScreenModel {
        var opened by remember { mutableStateOf<OpenBookResponse?>(null) }
        var failure by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            try {
                opened = client.books.open(props.bookId, props.mediaLinkId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e.unreadableReason ?: "Couldn't open this book."
            }
        }
        val book = opened
            ?: return failure?.let { BookReaderScreenModel.LoadingFailed(it, onRetry) } ?: BookReaderScreenModel.Loading
        val start = remember(book) { book.startPosition() }
        val position = remember(book) { MutableStateFlow(start) }
        LaunchedEffect(book) { savePositions(book, start, position) }
        var isRightToLeft by remember(book) {
            mutableStateOf(client.books.isRightToLeft(props.bookId) ?: book.file.isRightToLeft)
        }
        var style by remember {
            mutableStateOf(client.books.readerStyle(if (platform.isTelevision) ReaderStyle.Television else ReaderStyle()))
        }
        var fitsWidth by remember { mutableStateOf(platform.isTelevision && client.books.fitsWidth) }
        var showsKeys by remember { mutableStateOf(platform.isTelevision && !client.books.hasSeenReaderKeys) }
        return BookReaderScreenModel.Loaded(
            opened = book,
            start = start,
            onPositionChange = { position.value = it },
            isRightToLeft = isRightToLeft,
            onRightToLeftChange = {
                isRightToLeft = it
                client.books.saveRightToLeft(props.bookId, it)
            },
            style = style,
            onStyleChange = {
                style = it
                client.books.saveReaderStyle(it)
            },
            fitsWidth = fitsWidth,
            onFitsWidthChange = {
                fitsWidth = it
                client.books.fitsWidth = it
            },
            showsKeys = showsKeys,
            onKeysSeen = {
                if (showsKeys) {
                    showsKeys = false
                    client.books.hasSeenReaderKeys = true
                }
            },
            onReopen = onRetry,
        )
    }

    /** Also saves the last position when the reader is closed. If that fails, it is saved when the book is opened again. */
    private suspend fun savePositions(
        opened: OpenBookResponse,
        start: ReadingPosition,
        position: MutableStateFlow<ReadingPosition>,
    ) {
        // A page is read as soon as it is open, there is no other position to save in a file with only one.
        val isRead = opened.file.length == 1 && opened.file.format != BookFormat.EPUB
        var saved = start.takeUnless { isRead }
        var progress = opened.book.progress

        suspend fun save(new: ReadingPosition): Boolean {
            if (new == saved) return true
            // The server can have it even when there is no answer.
            saved = null
            return try {
                val body = SaveReadingProgress(opened.file.mediaLinkId, new.position, new.part)
                progress = client.books.saveProgress(opened.book.id, body, previous = progress)
                saved = new
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                false
            }
        }
        try {
            position.collectLatest {
                var retryDelay = SAVE_DEBOUNCE
                do {
                    delay(retryDelay)
                    retryDelay = (retryDelay * 2).coerceAtMost(MAX_RETRY_DELAY)
                } while (!save(it))
            }
        } finally {
            withContext(NonCancellable) { save(position.value) }
        }
    }
}

/** A book that was finished starts again, and another file of the same book at about the same place. */
internal fun OpenBookResponse.startPosition(): ReadingPosition {
    val progress = book.progress?.takeUnless { it.isFinished } ?: return ReadingPosition(0)
    if (progress.mediaLinkId == file.mediaLinkId) return ReadingPosition(progress.position, progress.part)
    return ReadingPosition((progress.progress * file.length).toInt().coerceIn(0, (file.length - 1).coerceAtLeast(0)))
}
