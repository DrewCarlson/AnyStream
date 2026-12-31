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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.Genre
import anystream.models.LibraryFilters
import anystream.models.LibrarySort
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.Book
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.languageName
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.library.label
import anystream.presentation.manage.TitleOptions
import anystream.presentation.manage.produceTitleOptions
import anystream.presentation.music.ALBUM_SORTS
import anystream.presentation.music.MusicState
import anystream.presentation.music.loadDetails
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class BookScreenProps(
    val bookId: MetadataId,
    val lastLoaded: LastLoaded = LastLoaded(),
)

data class BookScreenModel(
    val state: MusicState<BookResponse>,
    /** False forgets where the user was. */
    val onFinishedChange: (isFinished: Boolean) -> Unit = {},
    /** For files that another app has to show, which calls back with an address that needs no login. */
    val onOpenFile: (MediaLinkId, open: (url: String) -> Unit) -> Unit = { _, _ -> },
    val options: TitleOptions = TitleOptions(),
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class BookScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<BookScreenProps, BookScreenModel> {
    @Composable
    override fun model(props: BookScreenProps): BookScreenModel {
        val scope = rememberCoroutineScope()
        val revision by client.books.revision.collectAsState()
        var message by remember { mutableStateOf<String?>(null) }

        fun launch(
            failure: String,
            block: suspend () -> Unit,
        ) {
            scope.launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    message = e.unreadableReason ?: failure
                }
            }
        }
        val state = loadDetails(client, props.bookId, props.lastLoaded, BookResponse::libraryId, revision) {
            client.books.getBook(props.bookId)
        }
        val content = (state as? MusicState.Loaded)?.content
        return BookScreenModel(
            state = state,
            options = produceTitleOptions(
                client = client,
                id = props.bookId,
                page = Routes.Book(props.bookId),
                rating = content?.personalRating,
                averageRating = content?.averageRating,
                isManaged = content?.personalRating != null,
                onChange = client.books::onChanged,
            ),
            onFinishedChange = { launch("Couldn't save your change. Try again.") { client.books.setFinished(props.bookId, it) } },
            onOpenFile = { mediaLinkId, open ->
                launch("Couldn't open the book.") { open(client.books.open(props.bookId, mediaLinkId).fileUrl) }
            },
            message = message,
            onMessageShown = { message = null },
        )
    }
}

/** What the server says about a file that it can't read. */
internal val Throwable.unreadableReason: String?
    get() = message?.takeIf {
        it.isNotBlank() && (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.UnprocessableEntity
    }

fun bookCountLabel(count: Int): String = if (count == 1) "1 book" else "$count books"

/** [LibrarySort.ARTIST] is for whoever made it. */
val LibrarySort.bookLabel: String
    get() = when (this) {
        LibrarySort.ARTIST -> "Author"
        LibrarySort.LAST_WATCHED -> "Last read"
        else -> label
    }

/** What books can be sorted by, older servers know less. */
fun LibraryFilters.bookSorts(): List<LibrarySort> =
    ALBUM_SORTS + listOfNotNull(
        LibrarySort.MY_RATING.takeIf { hasCollections },
        LibrarySort.LAST_WATCHED.takeIf { hasMoreFilters },
    )

/** Like "Saga, 3". */
val Book.seriesLabel: String?
    get() = series?.let { name -> number?.let { "$name, $it" } ?: name }

/** For screen readers, null when there is nothing to tell. */
val Book.progressLabel: String?
    get() = progress?.run { if (isFinished) "Finished" else "${(progress * 100).roundToInt()}% read" }

/** For the same marks as on the posters of movies. */
val Book.mediaState: UserMediaState?
    get() = progress?.run { UserMediaState(watchedAt = updatedAt.takeIf { isFinished }, progress = progress.takeUnless { isFinished }) }

/** Like "Comic · 24 pages". */
fun BookFile.summary(): String {
    val noun = if (format == BookFormat.EPUB) "chapter" else "page"
    return listOfNotNull(
        label,
        length.takeIf { it > 0 }?.let { if (it == 1) "1 $noun" else "$it ${noun}s" },
    ).joinToString(" · ")
}

/** What a page tells besides the [summary], like the publisher. */
fun BookResponse.facts(): List<Pair<String, String>> = bookFacts(publisher, language, isbn)

internal fun bookFacts(
    publisher: String?,
    language: String?,
    isbn: String?,
): List<Pair<String, String>> =
    listOfNotNull(
        publisher?.let { "Publisher" to it },
        language?.let { "Language" to languageName(it) },
        isbn?.let { "ISBN" to it },
    )

fun BookResponse.summary(): String =
    listOfNotNull(
        book.year?.toString(),
        files.firstOrNull()?.summary(),
        genres.joinToString(transform = Genre::name).ifEmpty { null },
    ).joinToString(" · ")
