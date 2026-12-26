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

import anystream.db.TestLibrary
import anystream.metadata.core.readPicture
import anystream.metadata.testing.testPicture
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.ChooseImageBody
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.models.api.MediaEditBody
import anystream.models.api.MediaEditResponse
import anystream.models.api.MediaField
import anystream.models.api.MovieResponse
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel

class MediaEditIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.addMemento(): MetadataId {
            val id = TestLibrary(db).addMovie("memento")
            db.execute("UPDATE metadata SET title = 'Memento', remote_id = 'wire:movie:77', provider_id = 'wire' WHERE id = 'memento'")
            return id
        }

        suspend fun IntegrationTestScope.send(
            method: HttpMethod,
            path: String,
            session: String,
            block: HttpRequestBuilder.() -> Unit = {},
        ): HttpResponse =
            client.request("/api/$path") {
                this.method = method
                withSession(session)
                block()
            }

        suspend fun IntegrationTestScope.edit(
            session: String,
            vararg changes: Pair<MediaField, String?>,
        ) = send(HttpMethod.Patch, "media/memento/edit", session) {
            contentType(ContentType.Application.Json)
            setBody(MediaEditBody(changes.toMap()))
        }

        test("an edited title survives a refresh until it is unlocked") {
            integrationTest {
                val admin = signupAdmin()
                addMemento()

                suspend fun title() = send(HttpMethod.Get, "media/memento", admin).body<MovieResponse>().movie.title

                suspend fun fields() = send(HttpMethod.Get, "media/memento/edit", admin).body<MediaEditResponse>().fields

                edit(admin, MediaField.TITLE to "Mine", MediaField.OVERVIEW to "Backwards").status shouldBe HttpStatusCode.NoContent
                title() shouldBe "Mine"
                client
                    .post("/api/metadata/memento/refresh") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody("""{"depth":"SELF_ONLY"}""")
                    }.status shouldBe HttpStatusCode.OK
                awaitValue("the refresh") { fields()[MediaField.OVERVIEW]?.original }
                title() shouldBe "Mine"
                fields().getValue(MediaField.ORIGINAL_TITLE).isLocked shouldBe false

                edit(admin, MediaField.TITLE to null).status shouldBe HttpStatusCode.NoContent
                title() shouldBe "Memento"

                edit(admin, MediaField.TITLE to "").run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    body<MediaField>() shouldBe MediaField.TITLE
                }
                send(HttpMethod.Patch, "media/memento/edit", admin) {
                    contentType(ContentType.Application.Json)
                    setBody("""{"fields":{"ID":"other"}}""")
                }.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("only users who manage the collection can edit, and only what exists") {
            integrationTest {
                val admin = signupAdmin()
                addMemento()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val routes = listOf(
                    HttpMethod.Get to "edit",
                    HttpMethod.Patch to "edit",
                    HttpMethod.Get to "images",
                    HttpMethod.Put to "images/poster",
                    HttpMethod.Post to "images/poster",
                    HttpMethod.Delete to "images/poster",
                )
                routes.forEach { (method, path) ->
                    withClue("$method $path") {
                        send(method, "media/memento/$path", viewer).status shouldBe HttpStatusCode.Forbidden
                        client.request("/api/media/memento/$path") { this.method = method }.status shouldBe HttpStatusCode.Unauthorized
                        send(method, "media/unknown/$path", admin) {
                            if (method != HttpMethod.Get) {
                                contentType(ContentType.Application.Json)
                                setBody("""{"fields":{}}""")
                            }
                        }.status shouldBe HttpStatusCode.NotFound
                    }
                }
                send(HttpMethod.Delete, "media/memento/images/logo", admin).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("an uploaded picture is checked, shown and only loaded again when it changes") {
            integrationTest {
                val admin = signupAdmin()
                addMemento()

                suspend fun upload(bytes: ByteArray) = send(HttpMethod.Post, "media/memento/images/poster", admin) { setBody(bytes) }.status

                suspend fun load(
                    etag: String? = null,
                    query: String = "",
                ) = client.get("/api/image/memento/poster.jpg$query") {
                    withSession(admin)
                    etag?.let { header(HttpHeaders.IfNoneMatch, it) }
                    header(HttpHeaders.AcceptEncoding, "gzip")
                }

                upload("<html><script>alert(1)</script></html>".encodeToByteArray()) shouldBe HttpStatusCode.UnsupportedMediaType
                upload(byteArrayOf()) shouldBe HttpStatusCode.UnsupportedMediaType
                val tooLarge = testPicture() + ByteArray(MAX_IMAGE_BYTES)
                // The log would hold the whole body.
                val quietClient = client.config { install(Logging) { level = LogLevel.NONE } }
                listOf(tooLarge, ByteReadChannel(tooLarge)).forEach { body ->
                    quietClient
                        .post("/api/media/memento/images/poster") {
                            withSession(admin)
                            setBody(body)
                        }.status shouldBe HttpStatusCode.PayloadTooLarge
                }
                load().status shouldBe HttpStatusCode.NotFound

                val first = testPicture(1, format = "png")
                val second = testPicture(2)
                upload(first) shouldBe HttpStatusCode.NoContent
                val firstTag = load().run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentType] shouldBe "image/png"
                    headers[HttpHeaders.ContentEncoding].shouldBeNull()
                    headers[HttpHeaders.LastModified].shouldBeNull()
                    bodyAsBytes() shouldBe first
                    headers[HttpHeaders.ETag].shouldNotBeNull()
                }
                load(firstTag).status shouldBe HttpStatusCode.NotModified
                upload(second) shouldBe HttpStatusCode.NoContent
                val secondTag = load(firstTag).run {
                    status shouldBe HttpStatusCode.OK
                    headers[HttpHeaders.ContentType] shouldBe "image/jpeg"
                    headers[HttpHeaders.ETag].shouldNotBeNull()
                }
                secondTag shouldNotBe firstTag

                val options = send(HttpMethod.Get, "media/memento/images", admin).body<ImageOptionsResponse>()
                val older = options.options.filter { it.origin == ImageOrigin.UPLOAD }.single { !it.isShown }
                load(query = "?image=${older.id}").bodyAsBytes() shouldBe first
                load(query = "?image=unknown").status shouldBe HttpStatusCode.NotFound
                send(HttpMethod.Put, "media/memento/images/poster", admin) {
                    contentType(ContentType.Application.Json)
                    setBody(ChooseImageBody(id = older.id))
                }.status shouldBe HttpStatusCode.NoContent
                load(secondTag).bodyAsBytes() shouldBe first
            }
        }

        test("albums, artists and books can have another picture, only books are edited") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addAlbum("album", artist = "artist")
                library.addBook("book")
                listOf("album", "artist", "book").forEach { id ->
                    withClue(id) {
                        send(HttpMethod.Post, "media/$id/images/poster", admin) { setBody(testPicture()) }.status shouldBe
                            HttpStatusCode.NoContent
                        send(HttpMethod.Get, "media/$id/images", admin).body<ImageOptionsResponse>().run {
                            types shouldBe listOf(ImageType.POSTER)
                            options.single().isShown shouldBe true
                        }
                        send(HttpMethod.Get, "image/$id/poster.jpg", admin).status shouldBe HttpStatusCode.OK
                        send(HttpMethod.Get, "image/$id/poster.jpg?file=unknown", admin).status shouldBe HttpStatusCode.NotFound
                        send(HttpMethod.Get, "media/$id/edit", admin).status shouldBe
                            if (id == "book") HttpStatusCode.OK else HttpStatusCode.NotFound
                    }
                }
                send(HttpMethod.Get, "media/album-1/images", admin).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("pictures are sent in the size that is needed, and kept by browsers") {
            integrationTest {
                val admin = signupAdmin()
                addMemento()
                val original = testPicture(width = 1000, height = 1500)
                send(HttpMethod.Post, "media/memento/images/poster", admin) { setBody(original) }.status shouldBe HttpStatusCode.NoContent

                suspend fun load(query: String) = client.get("/api/image/memento/poster.jpg$query") { withSession(admin) }

                val tag = load("").run {
                    bodyAsBytes() shouldBe original
                    headers[HttpHeaders.ETag]
                }
                load("?width=200").run {
                    readPicture(bodyAsBytes())!!.width shouldBe 300
                    headers[HttpHeaders.ETag] shouldNotBe tag
                    headers[HttpHeaders.CacheControl] shouldBe "private, max-age=600, stale-while-revalidate=86400"
                }
                load("?width=1200").bodyAsBytes() shouldBe original
                val id = send(HttpMethod.Get, "media/memento/images", admin)
                    .body<ImageOptionsResponse>()
                    .options
                    .single { it.isShown }
                    .id
                load("?width=300&image=$id").headers[HttpHeaders.CacheControl] shouldBe "private, max-age=31536000, immutable"
            }
        }

        test("a picture of the provider can be chosen, one from elsewhere can't") {
            val opened = mutableListOf<String>()
            integrationTest(
                httpHandler = { request ->
                    opened += request.url.toString()
                    respond(testPicture(), headers = headersOf(HttpHeaders.ContentType, "image/jpeg"))
                },
            ) {
                val admin = signupAdmin()
                addMemento()

                suspend fun choose(url: String) =
                    send(HttpMethod.Put, "media/memento/images/poster", admin) {
                        contentType(ContentType.Application.Json)
                        setBody(ChooseImageBody(url = url))
                    }.status

                choose("http://127.0.0.1/secret.jpg") shouldBe HttpStatusCode.UnprocessableEntity
                opened shouldBe emptyList()
                val options = send(HttpMethod.Get, "media/memento/images", admin).body<ImageOptionsResponse>()
                options.isComplete shouldBe true
                val poster = options.options
                    .filter { it.type == ImageType.POSTER }
                    .shouldNotBeEmpty()
                    .first()
                choose(poster.url.shouldNotBeNull()) shouldBe HttpStatusCode.NoContent
                opened shouldBe listOf(poster.url)
                send(HttpMethod.Get, "media/memento/images", admin).body<ImageOptionsResponse>().chosenTypes shouldBe
                    setOf(ImageType.POSTER)
                send(HttpMethod.Delete, "media/memento/images/poster", admin).run { status to bodyAsText() } shouldBe
                    (HttpStatusCode.NoContent to "")
                send(HttpMethod.Get, "image/memento/poster.jpg", admin).status shouldBe HttpStatusCode.NotFound
            }
        }
    })
