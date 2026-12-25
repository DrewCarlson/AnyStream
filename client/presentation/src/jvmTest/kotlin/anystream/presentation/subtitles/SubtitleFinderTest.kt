/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.subtitles

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.SubtitleTrack
import anystream.models.api.DownloadedSubtitle
import anystream.models.api.OnlineSubtitle
import anystream.models.api.SubtitleDownloadRequest
import anystream.models.api.SubtitleDownloadResponse
import anystream.models.api.SubtitleDownloads
import anystream.models.api.SubtitleSearchResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Instant

private const val PATH = "/api/subtitles/file"
private val found = OnlineSubtitle("provider", "1", "deu", "Release", downloads = 1)
private val downloaded = DownloadedSubtitle("one", "provider", "1", "deu", createdAt = Instant.fromEpochSeconds(0))

private class Finder(
    val server: FakeServer = FakeServer(),
) {
    val added = mutableListOf<Pair<SubtitleTrack, String?>>()

    fun answer(
        path: String,
        response: String,
    ) {
        server.bodies["$PATH$path"] = { response }
    }

    fun knows(downloads: SubtitleDownloads) = answer("", json.encodeToString(downloads))

    fun finds(response: SubtitleSearchResponse) = answer("/search", json.encodeToString(response))

    suspend fun open(block: suspend (StateFlow<Any>) -> Unit) {
        val client = server.client().subtitles
        present({
            produceSubtitleFinder(client, MediaLinkId("file"), { "token" }) { track, token -> added += track to token }
        }, block)
    }
}

class SubtitleFinderTest :
    FunSpec({
        test("the language of the user is searched, and what is downloaded is given to the player") {
            Finder().run {
                knows(SubtitleDownloads(language = "deu"))
                finds(SubtitleSearchResponse(listOf(found)))
                open { models ->
                    val model = models.awaitModel<SubtitleFinderModel> { it.results != null }
                    model.results shouldBe listOf(found)
                    model.languages.toMap()["deu"] shouldBe "German"
                    server.requests
                        .last()
                        .url.parameters["language"] shouldBe "deu"

                    val answer = CompletableDeferred<Unit>()
                    server.bodies[PATH] = {
                        if (server.requests.last().method == HttpMethod.Post) {
                            answer.await()
                            json.encodeToString(
                                SubtitleDownloadResponse(SubtitleTrack("downloaded-one", "subrip", url = "/api/s?token=token")),
                            )
                        } else {
                            json.encodeToString(SubtitleDownloads(language = "deu", subtitles = listOf(downloaded)))
                        }
                    }
                    model.onDownload(found)
                    // Only once, however often it is pressed.
                    models.awaitModel<SubtitleFinderModel> { it.downloading == found }.onDownload(found)
                    answer.complete(Unit)
                    val done = models.awaitModel<SubtitleFinderModel> { it.downloaded.isNotEmpty() && it.downloading == null }
                    done.isDownloaded(found) shouldBe true
                    done.message.shouldBeNull()
                    val (track, token) = added.single()
                    track.url shouldBe "https://test.local/api/s?token=token"
                    token shouldBe "token"
                    val request = server.requests.single { it.method == HttpMethod.Post }.body as TextContent
                    json.decodeFromString<SubtitleDownloadRequest>(request.text) shouldBe SubtitleDownloadRequest(found, "token")

                    server.bodies["$PATH/one"] = { "" }
                    done.onDelete(downloaded)
                    models.awaitModel<SubtitleFinderModel> { it.downloaded.isEmpty() }
                }
            }
        }

        test("problems are explained, and searching can be repeated or uses another language") {
            Finder().run {
                knows(SubtitleDownloads(language = "deu"))
                finds(SubtitleSearchResponse(problem = "The limit is reached."))
                open { models ->
                    val failed = models.awaitModel<SubtitleFinderModel> { it.message == "The limit is reached." }
                    finds(SubtitleSearchResponse(listOf(found)))
                    failed.onRetry.shouldNotBeNull()()
                    val model = models.awaitModel<SubtitleFinderModel> { it.results?.size == 1 }
                    model.message.shouldBeNull()

                    server.bodies[PATH] = { json.encodeToString(SubtitleDownloadResponse(problem = "No more today.")) }
                    model.onDownload(found)
                    models.awaitModel<SubtitleFinderModel> { it.message == "No more today." }.results?.size shouldBe 1
                    added.size shouldBe 0

                    finds(SubtitleSearchResponse())
                    model.onSelectLanguage("fra")
                    val empty = models.awaitModel<SubtitleFinderModel> { it.results?.isEmpty() == true }
                    empty.language shouldBe "fra"
                    empty.message.shouldNotBeNull() shouldContain "No subtitles found"

                    server.bodies -= "$PATH/search"
                    empty.onSelectLanguage("eng")
                    models.awaitModel<SubtitleFinderModel> { it.onRetry != null && !it.isSearching }
                }
            }
        }

        test("nothing is searched while the key is missing") {
            Finder().run {
                knows(SubtitleDownloads("Enter a key.", "eng", listOf(downloaded)))
                open { models ->
                    val model = models.awaitModel<SubtitleFinderModel> { it.message == "Enter a key." }
                    model.language.shouldBeNull()
                    model.onRetry.shouldBeNull()
                    model.downloaded.size shouldBe 1
                }
            }
        }

        test("an older server is recognized") {
            Finder().run {
                answer("", "<html></html>")
                server.contentTypes[PATH] = "text/html"
                open { models ->
                    models.awaitModel<SubtitleFinderModel> { it.message == "Update your server to search for subtitles." }
                }
            }
        }
    })
