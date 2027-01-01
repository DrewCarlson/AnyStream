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
package anystream.client.api

import anystream.client.SessionDataStore
import anystream.client.json
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookAuthorResponse
import anystream.models.api.BookMatch
import anystream.models.api.BookMatchesResponse
import anystream.models.api.BookResponse
import anystream.models.api.BookSeriesResponse
import anystream.models.api.BooksResponse
import anystream.models.api.ChooseBookMatchBody
import anystream.models.api.MarkBookFinished
import anystream.models.api.OpenBookBody
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReadingProgress
import anystream.models.api.SaveReadingProgress
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlin.time.Instant

private const val DIRECTION_KEY = "book-right-to-left-"
private const val UNSAVED_KEY = "book-unsaved-"

/** Enough to find the one that the server has got last. */
private const val MAX_SENT = 50

/**
 * @param previousUpdate of what the server had before, null when that was nothing.
 * @param sent earlier ones, which the server can have got without its answer arriving here.
 */
@Serializable
private data class UnsavedPosition(
    val progress: SaveReadingProgress,
    val previousUpdate: Instant?,
    val sent: List<SaveReadingProgress> = emptyList(),
)

private const val THEME_KEY = "reader-theme"
private const val TEXT_SIZE_KEY = "reader-text-size"
private const val COLUMNS_KEY = "reader-columns"
private const val FIT_WIDTH_KEY = "reader-fit-width"
private const val KEYS_SEEN_KEY = "reader-keys-seen"

/** Older servers answer all of this with the web client. */
class BookApiClient(
    private val core: AnyStreamApiCore,
    private val dataStore: SessionDataStore,
) {
    private val mutableRevision = MutableStateFlow(0)

    /** Another one after each change of what the user has read, heard or thinks of a book. */
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    /** Has to be called when a book was changed in another way than here. */
    fun onChanged() = mutableRevision.update { it + 1 }

    /** @param series lists only its books, in their order instead of the one of [query]. */
    suspend fun getBooks(
        libraryId: LibraryId,
        offset: Int = 0,
        limit: Int = 0,
        query: LibraryQuery = LibraryQuery(),
        series: String? = null,
    ): BooksResponse =
        core.http
            .get("/api/books/library/${libraryId.value}") {
                parameter("offset", offset)
                parameter("limit", limit)
                parameter("series", series)
                query(query)
            }.bodyOrThrow()

    suspend fun getSeries(
        libraryId: LibraryId,
        offset: Int,
        limit: Int,
        isDescending: Boolean = false,
    ): BookSeriesResponse =
        core.http
            .get("/api/books/library/${libraryId.value}/series") {
                parameter("offset", offset)
                parameter("limit", limit)
                parameter("descending", isDescending)
            }.bodyOrThrow()

    suspend fun getBook(bookId: MetadataId): BookResponse = core.http.get("/api/books/${bookId.value}").bodyOrThrow()

    /** Also with their audiobooks. */
    suspend fun getAuthor(name: String): BookAuthorResponse = core.http.get("/api/books/author") { parameter("name", name) }.bodyOrThrow()

    /**
     * What a book or audiobook could be.
     *
     * @param author can be empty.
     */
    suspend fun findMatches(
        bookId: MetadataId,
        title: String,
        author: String,
    ): BookMatchesResponse =
        core.http
            .get("/api/media/${bookId.value}/book-matches") {
                parameter("title", title)
                parameter("author", author)
            }.bodyOrThrow()

    /**
     * @param match null to find it without help again.
     * @return false when the details follow later, because nobody could answer.
     */
    suspend fun chooseMatch(
        bookId: MetadataId,
        match: BookMatch?,
    ): Boolean {
        val response = core.http
            .put("/api/media/${bookId.value}/book-matches") {
                contentType(ContentType.Application.Json)
                setBody(ChooseBookMatchBody(match))
            }
        response.orThrow()
        onChanged()
        return response.status != HttpStatusCode.Accepted
    }

    /** With absolute addresses, which work without the session of the user. Also sends a position that couldn't be saved before. */
    suspend fun open(
        bookId: MetadataId,
        mediaLinkId: MediaLinkId? = null,
    ): OpenBookResponse {
        val response = core.http
            .post("/api/books/${bookId.value}/open") {
                contentType(ContentType.Application.Json)
                setBody(OpenBookBody(mediaLinkId))
            }.bodyOrThrow<OpenBookResponse>()
        return response.copy(
            book = response.book.copy(progress = sendUnsaved(response.book)),
            fileUrl = core.absoluteUrl(response.fileUrl),
            pageUrl = response.pageUrl?.let(core::absoluteUrl),
            chapters = response.chapters.map { it.copy(url = core.absoluteUrl(it.url)) },
        )
    }

    /**
     * When this fails, [open] tries it again.
     *
     * @param previous what the server had until now.
     */
    suspend fun saveProgress(
        bookId: MetadataId,
        progress: SaveReadingProgress,
        previous: ReadingProgress?,
    ): ReadingProgress {
        val key = unsavedKey(bookId)
        val former = readUnsaved(key)
        val sent = (former?.sent.orEmpty() + listOfNotNull(former?.progress)).distinct().takeLast(MAX_SENT)
        val unsaved = json.encodeToString(UnsavedPosition(progress, previous?.updatedAt, sent))
        // Before the request, as the app can be closed while it waits for the connection.
        dataStore.write(key, unsaved)
        val saved = core.http
            .put("/api/books/${bookId.value}/progress") {
                contentType(ContentType.Application.Json)
                setBody(progress)
            }.bodyOrThrow<ReadingProgress>()
        if (dataStore.read(key) == unsaved) dataStore.remove(key)
        onChanged()
        return saved
    }

    /** Returns where the user continues, which another device can have changed since. */
    private suspend fun sendUnsaved(book: Book): ReadingProgress? {
        val key = unsavedKey(book.id)
        val unsaved = readUnsaved(key) ?: return book.progress
        val isFromHere = unsaved.sent.any { it.isAt(book.progress) }
        if (unsaved.previousUpdate != book.progress?.updatedAt && !isFromHere) {
            dataStore.remove(key)
            return book.progress
        }
        return try {
            saveProgress(book.id, unsaved.progress, book.progress)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // It is still newer, and what the server has is needed to send it later.
            val known = book.progress?.takeUnless { it.isFinished } ?: ReadingProgress(updatedAt = book.progress?.updatedAt)
            unsaved.progress.run { known.copy(position = position, part = part, mediaLinkId = mediaLinkId) }
        }
    }

    private fun readUnsaved(key: String): UnsavedPosition? =
        dataStore.read(key)?.let { runCatching { json.decodeFromString<UnsavedPosition>(it) }.getOrNull() }

    private fun SaveReadingProgress.isAt(progress: ReadingProgress?): Boolean =
        progress != null && progress.mediaLinkId == mediaLinkId && progress.position == position && progress.part == part

    private fun unsavedKey(bookId: MetadataId) = "$UNSAVED_KEY${core.sessionManager.fetchUser()?.id?.value}-${bookId.value}"

    /** False forgets where the user was. */
    suspend fun setFinished(
        bookId: MetadataId,
        isFinished: Boolean,
    ) {
        core.http
            .put("/api/books/${bookId.value}/finished") {
                contentType(ContentType.Application.Json)
                setBody(MarkBookFinished(isFinished))
            }.orThrow()
        onChanged()
    }

    /** What the user chose on this device, null to follow the file. */
    fun isRightToLeft(bookId: MetadataId): Boolean? = dataStore.read(DIRECTION_KEY + bookId.value)?.toBooleanStrictOrNull()

    fun saveRightToLeft(
        bookId: MetadataId,
        isRightToLeft: Boolean,
    ) = dataStore.write(DIRECTION_KEY + bookId.value, isRightToLeft.toString())

    /** What the user chose on this device for all books, or else the [default]. */
    fun readerStyle(default: ReaderStyle = ReaderStyle()): ReaderStyle =
        ReaderStyle.parse(dataStore.read(THEME_KEY), dataStore.read(TEXT_SIZE_KEY), dataStore.read(COLUMNS_KEY)) ?: default

    /** Whether pages are as wide as the screen instead of being seen as a whole. */
    var fitsWidth: Boolean
        get() = dataStore.read(FIT_WIDTH_KEY) == "true"
        set(value) = dataStore.write(FIT_WIDTH_KEY, value.toString())

    /** Whether the user knows how to read with a remote control. */
    var hasSeenReaderKeys: Boolean
        get() = dataStore.read(KEYS_SEEN_KEY) == "true"
        set(value) = dataStore.write(KEYS_SEEN_KEY, value.toString())

    fun saveReaderStyle(style: ReaderStyle) {
        dataStore.write(THEME_KEY, style.theme.name)
        dataStore.write(TEXT_SIZE_KEY, style.textSize.toString())
        dataStore.write(COLUMNS_KEY, if (style.hasTwoPages) "2" else "1")
    }
}
