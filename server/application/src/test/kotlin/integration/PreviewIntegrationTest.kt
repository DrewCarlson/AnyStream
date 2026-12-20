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
package anystream.integration

import anystream.config.getPath
import anystream.jobs.PreviewStore
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.util.writeBifFile
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

class PreviewIntegrationTest :
    FunSpec({
        test("previews are requested by users who manage the library, and delivered as they are") {
            integrationTest(libraryFileTree = "/media\n└── [Movies]/Memento (2000)/Memento (2000).mkv") {
                val session = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, session)
                val link = client.get("/api/medialink") { withSession(session) }.body<List<MediaLink>>().single()

                val request = "/api/medialink/${link.id}/generate-preview"
                client.post(request).status shouldBe HttpStatusCode.Unauthorized
                client.post(request) { withSession(session) }.status shouldBe HttpStatusCode.OK
                client.get(request) { withSession(session) }.status shouldBe HttpStatusCode.OK
                client.post("/api/medialink/missing/generate-preview") { withSession(session) }.status shouldBe HttpStatusCode.NotFound

                val previews = "/api/image/previews/${link.id}"
                client.get(previews).status shouldBe HttpStatusCode.NotFound
                val content = ByteArray(100_000) { it.toByte() }
                PreviewStore(getPath("/anystream")).prepare(link.id).writeBytes(content)
                // Browsers ask for compression, which is useless for pictures.
                val response = client.get(previews) { header(HttpHeaders.AcceptEncoding, "gzip, deflate") }
                response.headers[HttpHeaders.ContentEncoding] shouldBe null
                response.bodyAsBytes().toList() shouldBe content.toList()

                val file = PreviewStore(getPath("/anystream")).prepare(link.id)
                val frames = listOf("first", "second").map { text -> file.resolveSibling(text).apply { writeText(text) } }
                writeBifFile(file, frames, 10.seconds)
                val picture = client.get("$previews/5000.jpg") { withSession(session) }
                picture.contentType() shouldBe ContentType.Image.JPEG
                picture.bodyAsText() shouldBe "second"
                client.get("$previews/later.jpg") { withSession(session) }.status shouldBe HttpStatusCode.NotFound
                client.get("/api/image/previews/missing/0.jpg") { withSession(session) }.status shouldBe HttpStatusCode.NotFound
            }
        }
    })
