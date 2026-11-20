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
import anystream.db.tables.references.METADATA
import anystream.models.MediaKind
import anystream.models.RefreshDepth
import anystream.models.api.RefreshMetadataRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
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

        test("an imported title is refreshed again later") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                waitForLibrary(MediaKind.MOVIE, signupAdmin())
                val nextRefreshAt = db
                    .select(METADATA.NEXT_REFRESH_AT)
                    .from(METADATA)
                    .fetchSingle()
                    .value1()
                nextRefreshAt.shouldNotBeNull().shouldBeGreaterThan(System.currentTimeMillis())
            }
        }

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

                val response = client.post("/api/metadata/${metadataId.value}/refresh") {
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

        test("POST refresh for unknown id returns 422") {
            // The route now resolves the row by id and reads its mediaType,
            // so a missing row must be rejected rather than passed through.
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

        test("POST refresh accepts both opaque public id and RemoteId form") {
            // Path id may be either the public ObjectId form (typical front-end
            // call) or the internal RemoteId form. Either way, the row must
            // already exist; the route looks it up to derive mediaType.
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, session)
                val library = listLibraries(session).first { it.mediaKind == MediaKind.MOVIE }
                val movies = client
                    .get("/api/library/${library.id.value}") { withSession(session) }
                    .body<anystream.models.api.MoviesResponse>()
                val publicId = movies.movies.first().id

                // Public id form (what the front-end will send).
                val viaPublic = client.post("/api/metadata/${publicId.value}/refresh") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                viaPublic.status shouldBe HttpStatusCode.OK

                // RemoteId form, resolved through metadata.remote_id.
                val viaRemote = client.post("/api/metadata/wire:movie:77/refresh") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(RefreshMetadataRequest(RefreshDepth.SELF_ONLY))
                }
                viaRemote.status shouldBe HttpStatusCode.OK
            }
        }
    })
