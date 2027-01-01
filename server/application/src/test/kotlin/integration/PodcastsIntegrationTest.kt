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
package anystream.integration

import anystream.db.PodcastDao
import anystream.json
import anystream.models.ContentAccess
import anystream.models.PlaybackRequest
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobookStateBody
import anystream.models.api.ImportPodcastsResponse
import anystream.models.api.PodcastProblem
import anystream.models.api.PodcastResponse
import anystream.models.api.PodcastsResponse
import anystream.models.api.SubscribeToPodcastBody
import anystream.models.api.SubscribeToPodcastResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val FEED = """
    <rss version="2.0" xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
      <title>Tea and Trains</title>
      <itunes:image href="https://podcast.test/cover.jpg"/>
      <item>
        <title>First</title>
        <itunes:duration>30:00</itunes:duration>
        <enclosure url="https://podcast.test/1.mp3" type="audio/mpeg"/>
      </item>
    </channel></rss>
"""

class PodcastsIntegrationTest :
    FunSpec({
        /** What was asked with If-None-Match. */
        val knownTags = CopyOnWriteArrayList<String?>()
        val podcast: ExternalHttpHandler = { request ->
            val path = request.url.encodedPath
            when {
                request.url.host != "podcast.test" -> {
                    null
                }

                path == "/feed.xml" -> {
                    val tag = request.headers[HttpHeaders.IfNoneMatch]
                    knownTags += tag
                    if (tag == "\"1\"") {
                        respond("", HttpStatusCode.NotModified)
                    } else {
                        respond(FEED, headers = headersOf(HttpHeaders.ETag, "\"1\""))
                    }
                }

                path == "/cover.jpg" -> {
                    respond("picture", headers = headersOf(HttpHeaders.ContentType, "image/jpeg"))
                }

                path == "/1.mp3" -> {
                    val headers = headersOf(HttpHeaders.ContentRange to listOf("bytes 2-4/5"), HttpHeaders.ContentLength to listOf("3"))
                    if (request.headers[HttpHeaders.Range] == "bytes=2-") {
                        respond("dio", HttpStatusCode.PartialContent, headers)
                    } else {
                        respond("audio", headers = headersOf(HttpHeaders.ContentLength, "5"))
                    }
                }

                path == "/page" -> {
                    respond("<html></html>")
                }

                else -> {
                    respond("", HttpStatusCode.NotFound)
                }
            }
        }

        suspend fun IntegrationTestScope.subscribe(
            session: String,
            url: String = "podcast.test/feed.xml",
        ): SubscribeToPodcastResponse =
            client
                .post("/api/podcasts") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SubscribeToPodcastBody(url))
                }.body()

        suspend fun IntegrationTestScope.podcasts(session: String): PodcastsResponse =
            client.get("/api/podcasts") { withSession(session) }.body()

        beforeTest { knownTags.clear() }

        test("a user subscribes to a podcast, plays it and leaves it again") {
            integrationTest(httpHandler = podcast) {
                val admin = signupAdmin()
                val other = signupInvited(admin, "other", ContentAccess.All)
                val id = subscribe(admin).podcast.shouldNotBeNull().id
                podcasts(admin).podcasts.single().title shouldBe "Tea and Trains"
                podcasts(other).podcasts shouldBe emptyList()
                client.get("/api/podcasts/$id") { withSession(other) }.status shouldBe HttpStatusCode.NotFound
                client.get("/api/image/$id/poster.jpg") { withSession(admin) }.bodyAsText() shouldBe "picture"

                val episode = client
                    .get("/api/podcasts/$id") { withSession(admin) }
                    .body<PodcastResponse>()
                    .episodes
                    .single()
                episode.duration shouldBe 30.minutes

                suspend fun read(session: String) = client.get("/api/audiobooks/${episode.id}") { withSession(session) }
                read(other).status shouldBe HttpStatusCode.NotFound
                val part = read(admin).body<AudiobookResponse>().parts.single()

                val socket = app.createClient { install(WebSockets) }.webSocketSession("/api/ws/stream/${part.mediaLinkId}/state")
                socket.send(admin)
                socket.send(json.encodeToString(PlaybackRequest()))
                val answer = withTimeout(5.seconds) { socket.incoming.receive() as Frame.Text }.readText()
                val state = json.decodeFromString<PlaybackState>(answer)
                val source = json.decodeFromJsonElement<PlaybackSource>(json.parseToJsonElement(answer).jsonObject.getValue("source"))
                client.get(source.url).bodyAsText() shouldBe "audio"
                client.get(source.url) { header(HttpHeaders.Range, "bytes=2-") }.run {
                    status shouldBe HttpStatusCode.PartialContent
                    headers[HttpHeaders.ContentRange] shouldBe "bytes 2-4/5"
                    headers[HttpHeaders.ContentType] shouldBe "audio/mpeg"
                    bodyAsText() shouldBe "dio"
                }
                client.get(source.url.substringBefore('?') + "?token=wrong").status shouldBe HttpStatusCode.NotFound

                socket.send(json.encodeToString(state.copy(position = 10.minutes)))
                awaitValue("the position") { podcasts(admin).nextEpisodes.singleOrNull()?.progress }.position shouldBe 10.minutes
                socket.close()
                // The answer is cut off if the session ends in the middle of it.
                awaitValue("the end") {
                    runCatching { client.get(source.url).status }.getOrNull()?.takeIf { it == HttpStatusCode.NotFound }
                }

                client
                    .put("/api/audiobooks/${episode.id}/state") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(AudiobookStateBody(speed = 1.5f, isFinished = true))
                    }.body<AudiobookResponse>()
                    .run {
                        speed shouldBe 1.5f
                        book.progress?.isFinished shouldBe true
                    }

                client.delete("/api/podcasts/$id") { withSession(other) }.status shouldBe HttpStatusCode.NotFound
                client.delete("/api/podcasts/$id") { withSession(admin) }.status shouldBe HttpStatusCode.NoContent
                read(admin).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a feed that hasn't changed isn't sent again") {
            integrationTest(httpHandler = podcast) {
                val admin = signupAdmin()
                val id = subscribe(admin).podcast.shouldNotBeNull().id
                client.post("/api/admin/tasks/podcasts/start") { withSession(admin) }.status shouldBe HttpStatusCode.Accepted
                awaitValue("the refresh") { knownTags.toList().takeIf { it.size > 1 } } shouldBe listOf(null, "\"1\"")
                client.get("/api/podcasts/$id") { withSession(admin) }.body<PodcastResponse>().run {
                    episodes.size shouldBe 1
                    hasFailed shouldBe false
                }
            }
        }

        test("the user is told why an address doesn't work") {
            integrationTest(httpHandler = podcast) {
                val admin = signupAdmin()
                subscribe(admin, "file:///etc/passwd").problem shouldBe PodcastProblem.INVALID_ADDRESS
                subscribe(admin, "https://podcast.test/missing").problem shouldBe PodcastProblem.UNREACHABLE
                subscribe(admin, "https://podcast.test/page").problem shouldBe PodcastProblem.NO_PODCAST
                val child = signupInvited(admin, "child", ContentAccess(maxAge = 12))
                subscribe(child).problem shouldBe PodcastProblem.NOT_ALLOWED
                podcasts(admin).podcasts shouldBe emptyList()
            }
        }

        test("podcasts are exchanged with other apps") {
            integrationTest(httpHandler = podcast) {
                val admin = signupAdmin()

                suspend fun import(opml: String) =
                    client.post("/api/podcasts/opml") {
                        withSession(admin)
                        contentType(ContentType.Text.Xml)
                        setBody(opml)
                    }
                val opml = """<opml><body><outline text="Tea" xmlUrl="https://podcast.test/feed.xml"/></body></opml>"""
                import(opml).body<ImportPodcastsResponse>().added shouldBe 1
                import(opml).body<ImportPodcastsResponse>().added shouldBe 0
                import("something else").status shouldBe HttpStatusCode.UnprocessableEntity
                awaitValue("the feed") { podcasts(admin).podcasts.firstOrNull { it.title == "Tea and Trains" } }
                client.get("/api/podcasts/opml") { withSession(admin) }.bodyAsText() shouldContain "https://podcast.test/feed.xml"
            }
        }

        test("an import tells how many podcasts are too many") {
            integrationTest(httpHandler = podcast) {
                val admin = signupAdmin()
                val dao = PodcastDao(db)
                val user = currentUserId(admin)
                repeat(499) { dao.subscribe(user, "https://podcast.test/$it", "$it") }

                suspend fun import() =
                    client
                        .post("/api/podcasts/opml") {
                            withSession(admin)
                            contentType(ContentType.Text.Xml)
                            setBody(
                                """<opml><body><outline text="Known" xmlUrl="https://podcast.test/1"/>""" +
                                    """<outline text="Tea" xmlUrl="https://podcast.test/feed.xml"/>""" +
                                    """<outline text="Other" xmlUrl="https://podcast.test/missing"/></body></opml>""",
                            )
                        }.body<ImportPodcastsResponse>()
                import() shouldBe ImportPodcastsResponse(added = 1, omitted = 1)
                import() shouldBe ImportPodcastsResponse(added = 0, omitted = 1)
            }
        }
    })
