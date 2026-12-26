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

import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobookStateBody
import anystream.models.api.AudiobooksResponse
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** Older servers answer all of this with the web client. */
class AudiobooksApiClient(
    private val core: AnyStreamApiCore,
    private val onChanged: () -> Unit = {},
) {
    suspend fun getBooks(libraryId: LibraryId): AudiobooksResponse =
        core.http.get("/api/audiobooks/library/${libraryId.value}").bodyOrThrow()

    suspend fun getBook(bookId: MetadataId): AudiobookResponse = core.http.get("/api/audiobooks/${bookId.value}").bodyOrThrow()

    /** The speed belongs to this book only. */
    suspend fun setSpeed(
        bookId: MetadataId,
        speed: Float,
    ): AudiobookResponse = saveState(bookId, AudiobookStateBody(speed = speed))

    /** Otherwise the book starts from the beginning. */
    suspend fun setFinished(
        bookId: MetadataId,
        isFinished: Boolean,
    ): AudiobookResponse = saveState(bookId, AudiobookStateBody(isFinished = isFinished)).also { onChanged() }

    private suspend fun saveState(
        bookId: MetadataId,
        state: AudiobookStateBody,
    ): AudiobookResponse =
        core.http
            .put("/api/audiobooks/${bookId.value}/state") {
                contentType(ContentType.Application.Json)
                setBody(state)
            }.bodyOrThrow()
}
