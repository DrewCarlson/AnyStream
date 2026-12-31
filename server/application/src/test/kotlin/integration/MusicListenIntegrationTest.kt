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

import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicListenDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.HomeResponse
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicMixResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class MusicListenIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.listen(
            user: UserId,
            track: String,
        ) {
            val files = MediaLinkDao(db)
            val file = files.findByMetadataId(MetadataId(track), ContentAccess.All).single().id
            MusicListenDao(db, MusicDao(db, MetadataDao(db), TagsDao(db), files)).insert(user, file, Clock.System.now(), 2.minutes)
        }

        test("users see and delete what they listened to, and nobody else") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addAlbum("album", minAge = 6)
                library.addAlbum("adult", minAge = 18)
                val path = "/api/music/library/${library.libraryId(MediaKind.MUSIC).value}/listens"
                val viewer = signupInvited(admin, "viewer", ContentAccess(maxAge = 12))
                listOf("album-1", "adult-1").forEach { listen(currentUserId(viewer), it) }

                suspend fun read(session: String): MusicListensResponse = client.get(path) { withSession(session) }.body()

                suspend fun continued(session: String) =
                    client
                        .get("/api/home") { withSession(session) }
                        .body<HomeResponse>()
                        .playedAlbums
                        .map { it.id.value }
                continued(admin) shouldBe emptyList()
                continued(viewer) shouldBe listOf("album")
                client.get(path).status shouldBe HttpStatusCode.Unauthorized
                read(admin).isEmpty() shouldBe true
                read(viewer).recentAlbums.map { it.id.value } shouldBe listOf("album")
                read(viewer).topTracks.map { it.id.value } shouldBe listOf("album-1")

                client.delete("/api/music/listens") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                read(viewer).isEmpty() shouldBe false
                client.delete("/api/music/listens") { withSession(viewer) }.status shouldBe HttpStatusCode.OK
                read(viewer).isEmpty() shouldBe true
            }
        }

        test("a mix starts from what the user can see") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addAlbum("album", minAge = 6)
                library.addAlbum("adult", minAge = 18)
                val viewer = signupInvited(admin, "viewer", ContentAccess(maxAge = 12))

                suspend fun mix(query: String) = client.get("/api/music/mix$query") { withSession(viewer) }
                mix("?from=album").body<MusicMixResponse>().tracks.map { it.id.value } shouldBe listOf("album-1")
                listOf("?from=adult", "?from=unknown", "").forEach { mix(it).status shouldBe HttpStatusCode.NotFound }

                val other = signupInvited(admin, "other", ContentAccess(setOf(library.libraryId(MediaKind.MOVIE))))
                val path = "/api/music/library/${library.libraryId(MediaKind.MUSIC).value}/listens"
                client.get(path) { withSession(other) }.status shouldBe HttpStatusCode.NotFound
            }
        }
    })
