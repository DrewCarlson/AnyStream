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
package anystream.service.imports.programs

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.json
import anystream.models.ImportProgram
import anystream.models.UserId
import anystream.models.api.PreviewProgramBody
import anystream.service.imports.ImportException
import anystream.service.imports.withPlainServer
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.nio.channels.UnresolvedAddressException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** Everything that is stored, in all tables but those of the search index, which can't be read. */
private fun DSLContext.readAll(): String =
    fetch("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'searchable_content%'")
        .map { "${it[0]}" }
        .joinToString("\n") { table -> "$table ${fetch("SELECT * FROM \"$table\"").map { row -> row.intoList().joinToString() }}" }

class SecretsStayHiddenTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun server(block: suspend ImportServer.() -> Unit) = ImportServer(db, fs).use { it.prepare().block() }

        test("no secret of the programs is stored, logged or answered") {
            val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
            val level = root.level
            val log = ListAppender<ILoggingEvent>().apply { start() }
            // Another thread can still write to it.
            log.list = CopyOnWriteArrayList()
            root.addAppender(log)
            root.level = Level.DEBUG
            val seen = mutableListOf<String>()
            try {
                server {
                    val alien = addMovie(1)
                    addFile("/media/movies/Alien/a.mkv", alien)
                    radarr.movies = listOf(FakeMovie(1, "Alien", file = FakeFile(1, "/movies/Alien/a.mkv")))
                    radarr.events =
                        listOf(FakeEvent(IMPORTED, 1001, "Alien.1979", "hash", 1), FakeEvent(GRABBED, 1001, "Alien.1979", "hash"))
                    radarr.blocked = listOf(1 to 1001)
                    addEpisodeFile("/media/shows/Harbor/a.mkv", addShow(2, season(1, 2)), addedEpisode(2, 1, 1))
                    val harbor = FakeShow(2, "Harbor", season(1, 2), listOf(FakeFile(5, "/tv/Harbor/a.mkv")))
                        .change(1, 1) { it.copy(fileId = 5) }
                    sonarr.shows = listOf(harbor)
                    sonarr.events = listOf(
                        FakeShowEvent(IMPORTED, harbor.idOf(1, 1), "Harbor.S01E01", "show-hash", 5),
                        FakeShowEvent(GRABBED, harbor.idOf(1, 1), "Harbor.S01E01.1080p.WEB-DL.x264-GROUP", "show-hash"),
                        FakeShowEvent(SHOW_FILE_DELETED, harbor.idOf(1, 2), reason = "Manual"),
                    )
                    sonarr.blocked = listOf(1 to harbor.id)
                    prowlarr.sites =
                        listOf(FakeProwlarr.Site(1, "Nyaa", "https://nyaa.si"), FakeProwlarr.Site(2, "Other", "https://other.test"))
                    for (program in ImportProgram.entries) {
                        val info = connect(program)
                        seen += json.encodeToString(info)
                        seen += json.encodeToString(preview(program, connectionId = info.connectionId))
                        seen += "${imports.findPreviewTitles(null, null, null)}"
                        seen += json.encodeToString(store())
                    }
                    seen += json.encodeToString(imports.findSources())
                    sources.findAll().forEach { seen += json.encodeToString(imports.findProblems(it.id)) }
                    hidden shouldContain RADARR_KEY
                    hidden shouldContain SONARR_KEY
                    hidden shouldContain PROWLARR_KEY

                    // Also when something is wrong with the answers.
                    radarr.answers["downloadclient"] =
                        """[{"name":"x","fields":[{"name":"password","value":"client-password"}],"enable":"?"}]"""
                    seen += "${runCatching { connect() }.exceptionOrNull().shouldNotBeNull()}"
                    radarr.answers["downloadclient"] = "[]"
                    radarr.answers["blocklist"] = """{"records":[{"id":1,"date":"site-passkey"}],"totalRecords":1}"""
                    preview().problem shouldBe "This version of Radarr isn't supported yet."
                    sonarr.answers["history"] = """{"records":[{"episodeId":1,"date":"site-passkey"}],"totalRecords":1}"""
                    previewShows().problem.shouldNotBeNull()
                    radarr.status = HttpStatusCode.InternalServerError
                    seen += "${runCatching { connect() }.exceptionOrNull().shouldNotBeNull()}"
                    radarr.isRunning = false
                    seen += "${runCatching { connect() }.exceptionOrNull().shouldNotBeNull()}"
                    seen += db.readAll()
                }
            } finally {
                root.detachAppender(log)
                root.level = level
            }
            // The server removes them as well, but they don't even get there.
            seen += log.list.map { event -> "${event.formattedMessage} ${event.throwableProxy?.let(ThrowableProxyUtil::asString)}" }
            val all = seen.joinToString("\n")
            for (secret in PROGRAM_SECRETS) {
                withClue(secret) { all.lines().filter { secret in it }.shouldBeEmpty() }
            }
        }

        test("Sonarr is connected with its own address and key") {
            server {
                shouldThrow<ImportException> { connect(ImportProgram.SONARR, key = RADARR_KEY) }.message shouldContain
                    "Sonarr rejected the API key"
                shouldThrow<ImportException> { connect(ImportProgram.SONARR, address = RADARR, key = RADARR_KEY) }.message shouldBe
                    "Radarr is at this address, not Sonarr."
                sources.findAll().shouldBeEmpty()
                connect(ImportProgram.SONARR).name shouldBe "Shows"
            }
        }

        test("a connection is only for the person who entered the key, and ends") {
            server {
                val id = connect().connectionId
                val body = PreviewProgramBody(id)
                imports.startPreview(body, UserId("other")) shouldBe PreviewStart.NOT_CONNECTED
                imports.disconnect(id, UserId("other"))
                imports.startPreview(body, userId) shouldBe PreviewStart.STARTED
                awaitPreview()
                imports.disconnect(id, userId)
                imports.startPreview(body, userId) shouldBe PreviewStart.NOT_CONNECTED
            }
            val time = TestTimeSource()
            val connections = ImportConnections(time)
            val person = UserId("admin")
            val http = HttpClient(MockEngine { error("Nothing is sent") })
            val connection = ProgramConnection(http, ImportProgram.RADARR, RADARR, RADARR_KEY)
            val id = connections.add(ImportConnection(person, ImportProgram.RADARR, RADARR, connection))
            time += 59.minutes
            connections.find(id, person).shouldNotBeNull()
            time += 2.minutes
            connections.find(id, person).shouldBeNull()
        }

        test("what is wrong with a connection is explained") {
            server {
                suspend fun fail(block: suspend () -> Unit): String = shouldThrow<ImportException> { block() }.message

                fail { connect(address = "ftp://radarr.test") } shouldContain "Enter a server address like http://192.168.1.10:7878"
                fail { connect(address = "http://user:pass@radarr.test") } shouldContain "Enter a server address"
                fail { connect(key = "too short") } shouldContain "Enter only the API key"
                fail { connect(key = PROWLARR_KEY) } shouldContain "Radarr rejected the API key"
                connect(address = " RADARR.test:7878/ ").name shouldBe "Movies"

                radarr.status = HttpStatusCode.Found
                fail { connect() } shouldContain "redirects to another address"
                radarr.status = null
                radarr.appName = "Sonarr"
                fail { connect() } shouldBe "Sonarr is at this address, not Radarr."
                radarr.appName = "Radarr"
                radarr.version = "3.2.2.5080"
                fail { connect() } shouldBe "This version of Radarr isn't supported yet."
                radarr.version = "6.0.4"
                radarr.answers["movie"] = """[{"id":1,"title":"Alien"}]"""
                fail { connect() } shouldBe "This version of Radarr isn't supported yet."
                radarr.answers["movie"] = """[{"id":1,"title":"Alien","monitored":true,"qualityProfileId":1,
                    "movieFile":{"id":1,"size":1,"dateAdded":"yesterday"}}]"""
                fail { connect() } shouldBe "This version of Radarr isn't supported yet."
                radarr.answers -= "movie"
                radarr.answers["qualityprofile"] = """[{"id":1,"name":"Deep","items":""" + "[{\"items\":".repeat(100_000)
                fail { connect() } shouldBe "The answer of Radarr was incomplete. Try again."
                radarr.answers["system/status"] = "<html></html>"
                fail { connect() } shouldBe "Something else than Radarr is at this address."
                radarr.isRunning = false
                fail { connect() } shouldContain "Couldn't reach Radarr"
                val http = HttpClient(MockEngine { throw UnresolvedAddressException() }).forPrograms()
                val unknown = ProgramConnection(http, ImportProgram.RADARR, RADARR, RADARR_KEY)
                fail { RadarrProgram(unknown).findStatus() } shouldContain "Couldn't reach Radarr"
            }
        }

        test("https:// to a program that doesn't use it is explained") {
            HttpClient(CIO).use { http ->
                withPlainServer { port ->
                    val connection = ProgramConnection(http.forPrograms(), ImportProgram.RADARR, "https://127.0.0.1:$port", RADARR_KEY)
                    shouldThrow<ImportException> { RadarrProgram(connection).findStatus() }.message shouldBe
                        "Couldn't connect to Radarr. Check whether its address starts with http:// or https://."
                }
            }
        }

        test("a preview that breaks off doesn't look like an empty Radarr") {
            server {
                val id = connect().connectionId
                radarr.failure = StackOverflowError()
                preview(connectionId = id).run {
                    problem.shouldNotBeNull() shouldContain "Something went wrong"
                    isRunning shouldBe false
                }
                imports.findPreviewTitles(null, null, null).shouldBeNull()
                // It's reported after the preview has ended.
                eventually(5.seconds) { uncaught.single().shouldBeInstanceOf<StackOverflowError>() }
                uncaught.clear()
            }
        }

        test("Radarr should have a category of its own") {
            server {
                connect().warnings.shouldBeEmpty()
                radarr.category = null
                connect().warnings.single() shouldContain "has no category"
            }
        }
    })
