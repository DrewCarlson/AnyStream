/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.data.CollectionQueries
import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.data.UserSession
import anystream.db.CollectionDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.PlaylistDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.WatchedMediaDao
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_NETWORK
import anystream.json
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.ChannelDefinition
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.models.api.TvPreference
import anystream.models.api.TvRow
import anystream.models.api.TvTune
import anystream.routes.LiveTvRoutes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.time.Duration.Companion.minutes

class LiveDirectoryTest :
    FunSpec({
        val db by bindTestDatabase()

        test("a newer catalog survives restart and a rejected update") {
            val template = """{"id":"featured","name":"Featured","genres":["Drama"]}"""
            val valid = """{"version":1,"templates":[$template]}"""
            val tag = "\"version-1\""
            var calls = 0
            val engine = MockEngine { request ->
                calls++
                if (calls == 1) {
                    respond(valid, headers = headersOf(HttpHeaders.ETag, tag))
                } else {
                    request.headers[HttpHeaders.IfNoneMatch] shouldBe tag
                    respond("""{"version":2,"templates":[]}""")
                }
            }
            HttpClient(engine).use { http ->
                val store = ChannelStore(db, http)
                store
                    .catalog(0)
                    .templates
                    .single()
                    .id shouldBe "featured"
                store
                    .catalog(MINUTE)
                    .templates
                    .single()
                    .id shouldBe "featured"
                calls shouldBe 1
                ChannelStore(db, http)
                    .catalog(DAY)
                    .templates
                    .single()
                    .id shouldBe "featured"
                calls shouldBe 2
            }
        }

        test("mixed lineup isolates outages, preferences and restricted library programs") {
            val fixtures = TestLibrary(db)
            val owner = UserSession(fixtures.addUser("owner"), setOf(Permission.ConfigureSystem, Permission.ViewCollection))
            val child = UserSession(fixtures.addUser("child"), setOf(Permission.ViewCollection))
            val movie = fixtures.addMovie("Movie", hasFile = false, minAge = 16)
            val file = fixtures.addFile(movie)
            MediaLinkDao(db).setLifecycleState(file, anystream.models.LifecycleState.READY) shouldBe true
            val show = fixtures.addShow("Example", mapOf(1 to 1), hasFile = { _, _ -> false }, minAge = 6)
            val episode = MetadataId("Example-s1e1")
            db
                .update(METADATA)
                .set(METADATA.RUNTIME, 20.minutes)
                .where(METADATA.ID.eq(episode))
                .execute()
            val episodeFile = fixtures.addFile(episode, show)
            MediaLinkDao(db).setLifecycleState(episodeFile, anystream.models.LifecycleState.READY) shouldBe true
            db
                .insertInto(METADATA_NETWORK)
                .columns(METADATA_NETWORK.METADATA_ID, METADATA_NETWORK.POSITION, METADATA_NETWORK.TMDB_ID, METADATA_NETWORK.NAME)
                .values(show, 0, 89, "First")
                .values(show, 1, 9123, "Local discovery")
                .execute()
            val access = UserAccessDao(db)
            access.save(child.userId, ContentAccess(maxAge = 12))
            val metadata = MetadataDao(db)
            val playback = PlaybackStatesDao(db)
            val watched = WatchedMediaDao(db)
            val states = UserMediaStateQueries(db, metadata, playback, watched)
            val queries = MetadataDbQueries(db, metadata, TagsDao(db), MediaLinkDao(db), playback, watched, states)
            val collections = CollectionQueries(CollectionDao(db), metadata, PlaylistDao(db), queries, states)
            val library = ChannelLibrary(db, collections)
            val tuner = object : TvProvider {
                var offline = false

                override suspend fun channels(
                    viewer: TvViewer,
                    now: Long,
                ) = listOf(TvChannel("tuner-1", "Local", "5", kind = "tuner", actions = setOf("watch")))

                override suspend fun guide(
                    viewer: TvViewer,
                    channels: List<TvChannel>,
                    from: Long,
                    until: Long,
                    now: Long,
                ): List<TvRow> {
                    check(!offline)
                    return channels.map { TvRow(it) }
                }

                override suspend fun tune(
                    viewer: TvViewer,
                    channel: TvChannel,
                    at: Long,
                    now: Long,
                ): TvPlayback? {
                    if (offline || at != now) return null
                    val current = TvAiring("gap", channel.id, now, now + MINUTE, "No listings")
                    return TvPlayback(channel, current, now, 0, session = "local-test")
                }
            }
            val offline = MockEngine { respond("Offline", HttpStatusCode.ServiceUnavailable) }
            HttpClient(offline).use { http ->
                val store = ChannelStore(db, http)
                val channels = LibraryChannels(store, library)
                val directory = LiveDirectory(setOf(channels, tuner), store, access)

                suspend fun rows(user: UserSession) = directory.guide(user, null, null, 0, emptySet()).rows
                val offlineEditor = channels.editor(owner.userId)
                offlineEditor.templates.any { it.name == "Cartoon Network" } shouldBe false
                offlineEditor.libraries.isNotEmpty() shouldBe true
                val discovered = offlineEditor.templates.single { it.name == "Local discovery" }
                discovered.networks shouldBe setOf(9123)
                val sample = ChannelDefinition(name = discovered.name, template = discovered)
                channels
                    .preview(owner.userId, sample)
                    .matches
                    .single()
                    .id shouldBe show.value
                val personal = channels.save(owner.userId, ChannelDefinition(name = "Cinema", number = "5", include = listOf("Movie")))
                rows(child).single().channel.kind shouldBe "tuner"
                rows(owner).map { it.channel.number } shouldBe listOf("5", "5")
                rows(owner).last().programs shouldBe emptyList()
                directory.preference(owner, personal.id, TvPreference(favorite = true))
                val shared = channels.save(owner.userId, personal.copy(name = "Films", shared = true))
                shouldThrow<StaleChannel> { channels.save(owner.userId, personal) }
                directory.tune(owner, TvTune(shared.id))?.file shouldBe file
                directory.tune(owner, TvTune("tuner-1"))?.session shouldBe "local-test"
                directory.tune(owner, TvTune(shared.id))?.file shouldBe file
                tuner.offline = true
                val mixed = rows(owner)
                mixed.last().channel.unavailable shouldBe "Guide unavailable"
                mixed.first().preference.favorite shouldBe true
                val entry = mixed.first().programs.first()
                entry.title shouldBe "Movie"
                ("record" in entry.actions) shouldBe false
                val playing = checkNotNull(directory.tune(owner, TvTune(shared.id)))
                playing.position shouldBe playing.now - entry.start
                directory.tune(owner, TvTune(shared.id, entry.start))?.position shouldBe 0L
                // Its name could tell what it shows.
                directory.tune(child, TvTune(shared.id)) shouldBe null
                rows(child).single().channel.kind shouldBe "tuner"
                val both = channels.save(owner.userId, shared.copy(include = listOf("Movie", "Example"), order = "In order"))
                val waiting = checkNotNull(directory.tune(child, TvTune(shared.id)))
                waiting.isPlayable shouldBe false
                waiting.airing.title shouldBe "Unavailable"
                waiting.airing.end shouldBe entry.end
                waiting.next?.title shouldBe "Example"
                waiting.next?.start shouldBe entry.end
                directory.tune(child, TvTune(shared.id, playing.now + 60 * MINUTE)) shouldBe null
                val limited = rows(child).first()
                limited.preference.favorite shouldBe false
                limited.programs.first().title shouldBe "Unavailable"
                limited.programs.first().metadataId shouldBe null
                limited.programs.first().actions shouldBe emptySet()
                testApplication {
                    application {
                        install(ContentNegotiation) { json(json) }
                        install(Authentication) {
                            bearer { authenticate { if (it.token == "owner") owner else child } }
                        }
                        install(PermissionAuthorization) {
                            global(Permission.Global)
                            extract { (it as UserSession).permissions }
                        }
                        routing { LiveTvRoutes(directory, channels).init(this) }
                    }
                    client.get("/live-tv/guide").status shouldBe HttpStatusCode.Unauthorized
                    client.get("/live-tv/editor") { bearerAuth("child") }.status shouldBe HttpStatusCode.Forbidden
                    client.get("/live-tv/editor") { bearerAuth("owner") }.status shouldBe HttpStatusCode.OK
                    val guide = client.get("/live-tv/guide") { bearerAuth("child") }
                    guide.status shouldBe HttpStatusCode.OK
                    guide.bodyAsText().contains("Movie") shouldBe false

                    suspend fun tuneAs(
                        name: String,
                        channel: String = shared.id,
                    ) = client.post("/live-tv/tune") {
                        bearerAuth(name)
                        contentType(ContentType.Application.Json)
                        setBody(json.encodeToString(TvTune(channel)))
                    }
                    json.decodeFromString<TvPlayback>(tuneAs("owner").bodyAsText()).file shouldBe file
                    val answer = tuneAs("child")
                    answer.status shouldBe HttpStatusCode.OK
                    answer.bodyAsText().contains("Movie") shouldBe false
                    tuneAs("child", "unknown").status shouldBe HttpStatusCode.NotFound
                    MediaLinkDao(db).setLifecycleState(file, anystream.models.LifecycleState.NEW)
                    json.decodeFromString<TvPlayback>(tuneAs("owner").bodyAsText()).file shouldBe null

                    val refused = client.post("/live-tv/channels") {
                        bearerAuth("owner")
                        contentType(ContentType.Application.Json)
                        setBody(json.encodeToString(ChannelDefinition(include = listOf("Movie"))))
                    }
                    refused.status shouldBe HttpStatusCode.UnprocessableEntity
                    refused.bodyAsText() shouldBe "Enter a name."
                    client.get("/live-tv/reminders") { bearerAuth("child") }.bodyAsText() shouldBe "[]"
                }
                channels.delete(owner.userId, both.id, both.revision)
                rows(owner).single().channel.kind shouldBe "tuner"
            }
        }
    })
