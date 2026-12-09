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
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.BookResponse
import anystream.models.api.BookSeriesResponse
import anystream.models.api.BooksResponse
import anystream.models.api.MarkBookFinished
import anystream.models.api.OpenBookBody
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReadingProgress
import anystream.models.api.SaveReadingProgress
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val DIRECTION_KEY = "book-right-to-left-"

/** Older servers answer all of this with the web client. */
class BookApiClient(
    private val core: AnyStreamApiCore,
    private val dataStore: SessionDataStore,
) {
    private val mutableRevision = MutableStateFlow(0)

    /** Another one after each change of what the user has read. */
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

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
                parameter("sort", query.sort.name)
                parameter("descending", query.descending)
                parameter("genre", query.genre?.value)
                parameter("decade", query.decade)
                parameter("series", series)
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

    /** With absolute addresses, which work without the session of the user. */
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
            fileUrl = core.absoluteUrl(response.fileUrl),
            pageUrl = response.pageUrl?.let(core::absoluteUrl),
            chapters = response.chapters.map { it.copy(url = core.absoluteUrl(it.url)) },
        )
    }

    suspend fun saveProgress(
        bookId: MetadataId,
        progress: SaveReadingProgress,
    ): ReadingProgress =
        core.http
            .put("/api/books/${bookId.value}/progress") {
                contentType(ContentType.Application.Json)
                setBody(progress)
            }.bodyOrThrow<ReadingProgress>()
            .also { mutableRevision.update { it + 1 } }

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
        mutableRevision.update { it + 1 }
    }

    /** What the user chose on this device, null to follow the file. */
    fun isRightToLeft(bookId: MetadataId): Boolean? = dataStore.read(DIRECTION_KEY + bookId.value)?.toBooleanStrictOrNull()

    fun saveRightToLeft(
        bookId: MetadataId,
        isRightToLeft: Boolean,
    ) = dataStore.write(DIRECTION_KEY + bookId.value, isRightToLeft.toString())
}
