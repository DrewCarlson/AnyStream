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

import anystream.commands.CommandAcceptance
import anystream.models.MediaKind
import anystream.models.RefreshDepth
import anystream.models.api.RefreshMetadataRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private val MEMENTO_LAYOUT =
    """
    /media
    └── [Movies]/Memento (2000)/Memento (2000).mkv
    """.trimIndent()

class MetadataRefreshIntegrationTest :
    FunSpec({

        test("POST /api/metadata/{id}/refresh returns CommandAcceptance") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, session)

                val library = listLibraries(session).first { it.mediaKind == MediaKind.MOVIE }
                val movies = client
                    .get("/api/library/${library.id.value}") { withSession(session) }
                    .body<anystream.models.api.MoviesResponse>()
                check(movies.movies.isNotEmpty()) { "no imported movies" }
                val metadataId = movies.movies.first().id

                val response = client.post("/api/metadata/${metadataId.value}/refresh?mediaType=movie") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                response.status shouldBe HttpStatusCode.OK
                val acceptance = response.body<CommandAcceptance>()
                check(
                    acceptance is CommandAcceptance.Accepted ||
                        acceptance is CommandAcceptance.Coalesced ||
                        acceptance is CommandAcceptance.Replaced ||
                        acceptance is CommandAcceptance.Rejected,
                )
            }
        }

        test("POST refresh without mediaType returns 422") {
            integrationTest {
                val session = signupAdmin()
                val response = client.post("/api/metadata/abc/refresh") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                response.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("POST refresh accepts every supported mediaType (movie, show, season, episode)") {
            // Pin the contract the menu wiring depends on. Each variant must
            // reach the route as a valid CommandAcceptance instead of 422.
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, session)
                val library = listLibraries(session).first { it.mediaKind == MediaKind.MOVIE }
                val movies = client
                    .get("/api/library/${library.id.value}") { withSession(session) }
                    .body<anystream.models.api.MoviesResponse>()
                val metadataId = movies.movies.first().id

                listOf("movie", "show", "season", "episode").forEach { kind ->
                    val response = client.post("/api/metadata/${metadataId.value}/refresh?mediaType=$kind") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(RefreshMetadataRequest(RefreshDepth.SELF_AND_DESCENDANTS))
                    }
                    response.status shouldBe HttpStatusCode.OK
                    response.body<CommandAcceptance>() // deserialises cleanly
                }
            }
        }

        test("POST refresh rejects unknown mediaType with 422") {
            integrationTest {
                val session = signupAdmin()
                val response = client.post("/api/metadata/abc/refresh?mediaType=collection") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                response.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("POST refresh accepts both opaque public id and RemoteId form") {
            // Path id may be either the public ObjectId form (typical front-end
            // call) or the internal RemoteId form (server-internal callers,
            // and on-demand imports of rows that may not exist yet).
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, session)
                val library = listLibraries(session).first { it.mediaKind == MediaKind.MOVIE }
                val movies = client
                    .get("/api/library/${library.id.value}") { withSession(session) }
                    .body<anystream.models.api.MoviesResponse>()
                val publicId = movies.movies.first().id

                // Public id form (what the front-end will send).
                val viaPublic = client.post("/api/metadata/${publicId.value}/refresh?mediaType=movie") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                viaPublic.status shouldBe HttpStatusCode.OK

                // RemoteId form (still valid for internal callers and on-demand imports).
                val viaRemote = client.post("/api/metadata/wire:movie:77/refresh?mediaType=movie") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                viaRemote.status shouldBe HttpStatusCode.OK
            }
        }
    })
