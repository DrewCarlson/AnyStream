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
package anystream.client.api

import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.api.StorageFile
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class StorageApiClientTest :
    FunSpec({
        test("lists are requested by library and page, and files are removed") {
            val urls = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                urls += "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                respondJson(if ("remove" in urls.last()) """{"removedFiles":1}""" else """{"titles":[],"total":3}""")
            }
            val client = StorageApiClient(core)
            client.titles(LibraryId("a"), unwatchedDays = 90, limit = 10).total shouldBe 3
            client.versions(offset = 10, limit = 10).total shouldBe 3
            client.remove(StorageRemovalBody(listOf(StorageFile(MediaLinkId("file"), "/file.mkv", 1)))) shouldBe StorageRemovalResponse(1)
            client.deleteDownloads()
            client.deletePreviews()
            urls shouldBe listOf(
                "GET /api/storage/titles?libraryId=a&unwatchedDays=90&offset=0&limit=10",
                "GET /api/storage/versions?offset=10&limit=10",
                "POST /api/storage/remove?",
                "DELETE /api/storage/downloads?",
                "DELETE /api/storage/previews?",
            )
            engine.close()
        }
    })
