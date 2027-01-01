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
package anystream.service.plugins

import anystream.commands.WorkerOutcome
import anystream.db.ServerPluginDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.RemoteId
import anystream.models.ServerPlugin
import anystream.models.api.PluginBody
import anystream.models.api.PluginFeature
import anystream.models.api.WebhookEvent
import anystream.service.subtitles.SubtitleProviderException
import anystream.service.subtitles.SubtitleQuery
import anystream.service.webhook.WebhookMessage
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

private val ON = PluginBody(isEnabled = true)
private val OFF = PluginBody(isEnabled = false)

class PluginsTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val dao by bindForTest({ ServerPluginDao(db) })
        val plugins by bindForTest(
            { Plugins(dao, fs.getPath("/data"), HttpClient(MockEngine { respond("no picture") })) },
            { runBlocking { it.stop() } },
        )

        fun file(name: String) = fs.getPath("/data/plugins", name)

        fun log() = file("data").resolve(TEST_PLUGIN).resolve("log").let { if (it.exists()) it.readLines() else emptyList() }

        suspend fun find() = plugins.find().plugins

        test("nothing of a plugin runs until it is enabled, and again after a restart") {
            file("test.jar").writePlugin()
            plugins.start()
            val found = find().single()
            listOf(found.isEnabled, found.isRunning, found.isUsable) shouldBe listOf(false, false, true)
            found.settings.map { it.value } shouldBe listOf("hello", "", "")
            log().shouldBeEmpty()

            val enabled = plugins.update(TEST_PLUGIN, ON)
            enabled?.isRunning shouldBe true
            enabled?.features shouldBe PluginFeature.entries.toSet()
            log() shouldBe listOf("start hello", "is separate")
            plugins.tasks.map { it.id } shouldBe listOf("plugin.$TEST_PLUGIN.work")

            plugins.stop()
            log().last() shouldBe "stop"
            plugins.findProviders().shouldBeEmpty()
            plugins.start()
            find().single().isRunning shouldBe true

            plugins.update(TEST_PLUGIN, OFF)?.isRunning shouldBe false
            plugins.subtitleProviders.shouldBeEmpty()
            plugins.stop()
            plugins.start()
            find().single().isRunning shouldBe false
        }

        test("settings start it again, and secrets are never shown") {
            file("test.jar").writePlugin()
            plugins.start()
            plugins.update(TEST_PLUGIN, PluginBody(true, mapOf("greeting" to " hi ", "token" to "s3cret", "unknown" to "x")))
            log().last { it.startsWith("start") } shouldBe "start hi"
            val (greeting, token) = find().single().settings
            greeting.value shouldBe "hi"
            token.value shouldBe ""
            token.hasValue shouldBe true
            dao.find(TEST_PLUGIN)?.settings.orEmpty() shouldNotContain "unknown"

            // Others stay as they are.
            plugins.update(TEST_PLUGIN, PluginBody(true, mapOf("greeting" to "")))
            find().single().settings.map { it.value to it.hasValue } shouldBe listOf("hello" to true, "" to true, "" to false)

            shouldThrow<PluginChangeException> { plugins.update(TEST_PLUGIN, PluginBody(true, mapOf("count" to "many"))) }
            find().single().isRunning shouldBe true
        }

        test("one that doesn't start tells why, and works after a change") {
            file("test.jar").writePlugin()
            plugins.start()
            val failed = plugins.update(TEST_PLUGIN, PluginBody(true, mapOf("greeting" to "fail")))
            failed?.isRunning shouldBe false
            failed?.isEnabled shouldBe true
            failed?.problem.orEmpty() shouldContain "org/example/Missing"
            plugins.update(TEST_PLUGIN, PluginBody(true, mapOf("greeting" to "")))?.problem.shouldBeNull()
        }

        test("files can be replaced, removed and wrong") {
            file("test.jar").writePlugin()
            file("text.jar").writeText("text")
            file("readme.txt").writeText("is ignored")
            plugins.start()
            plugins.update(TEST_PLUGIN, PluginBody(true, mapOf("token" to "s3cret")))
            find().map { it.name to it.isUsable } shouldBe listOf("Test" to true, "text.jar" to false)
            file("text.jar").deleteExisting()

            plugins.reload()
            log().count { it.startsWith("start") } shouldBe 1

            file("test.jar").writePlugin(testManifest(version = "2.0"))
            val updated = plugins.reload().plugins.single()
            updated.version shouldBe "2.0"
            updated.isRunning shouldBe true
            log().count { it.startsWith("start") } shouldBe 2

            file("copy.jar").writePlugin()
            val both = plugins.reload().plugins
            both.map { it.isRunning } shouldBe listOf(false, false)
            both.forEach { it.problem.orEmpty() shouldContain "Several files contain this plugin" }
            shouldThrow<PluginChangeException> { plugins.update(TEST_PLUGIN, ON) }
            plugins.update(TEST_PLUGIN, OFF)
            dao.find(TEST_PLUGIN)?.settings.orEmpty() shouldContain "s3cret"
            dao.save(ServerPlugin(TEST_PLUGIN, isEnabled = true, settings = "{}"))

            file("test.jar").deleteExisting()
            file("copy.jar").deleteExisting()
            val gone = plugins.reload().plugins.single()
            listOf(gone.id, gone.fileName, gone.isRunning) shouldBe listOf(TEST_PLUGIN, null, false)
            shouldThrow<PluginChangeException> { plugins.update(TEST_PLUGIN, ON) }
            plugins.update(TEST_PLUGIN, OFF)
            find().shouldBeEmpty()
            dao.findAll().shouldBeEmpty()
            plugins.update(TEST_PLUGIN, OFF).shouldBeNull()
        }

        test("one for a newer server is never started") {
            file("test.jar").writePlugin(testManifest(apiVersion = 2))
            dao.save(ServerPlugin(TEST_PLUGIN, isEnabled = true, settings = "{}"))
            plugins.start()
            val found = find().single()
            found.isRunning shouldBe false
            found.problem.orEmpty() shouldContain "newer version"
            log().shouldBeEmpty()
        }

        test("only wanted events are sent") {
            file("test.jar").writePlugin()
            plugins.start()
            plugins.wants(WebhookEvent.TITLES_ADDED) shouldBe false
            plugins.update(TEST_PLUGIN, ON)
            plugins.wants(WebhookEvent.TITLES_ADDED) shouldBe true
            plugins.wants(WebhookEvent.JOB_FAILED) shouldBe false
            val title = WebhookMessage.Title("id", "MOVIE", "Memento", null, null, null)
            plugins.send(WebhookMessage(WebhookEvent.JOB_FAILED.id))
            plugins.send(WebhookMessage(WebhookEvent.TITLES_ADDED.id, titles = listOf(title), count = 1))
            eventually(5.seconds) { log() shouldContain "titles.added Memento" }
            log().none { "job.failed" in it } shouldBe true
        }

        test("a slow plugin gets the newest events, and the log tells how many it missed") {
            val messages = ListAppender<ILoggingEvent>().apply { start() }
            val logger = LoggerFactory.getLogger("plugin.$TEST_PLUGIN") as Logger
            logger.addAppender(messages)
            try {
                file("test.jar").writePlugin()
                plugins.start()
                plugins.update(TEST_PLUGIN, ON)

                fun send(name: String) {
                    val title = WebhookMessage.Title("id", "MOVIE", name, null, null, null)
                    plugins.send(WebhookMessage(WebhookEvent.TITLES_ADDED.id, titles = listOf(title), count = 1))
                }
                send("slow")
                eventually(5.seconds) { log() shouldContain "titles.added slow" }
                (1..103).forEach { send("$it") }
                file("data").resolve(TEST_PLUGIN).resolve("continue").writeText("")
                eventually(10.seconds) { log().last() shouldBe "titles.added 103" }
                log().filter { it.startsWith("titles.added") }.drop(1) shouldBe (4..103).map { "titles.added $it" }
                messages.list.map { it.formattedMessage }.filter { "missed" in it } shouldBe
                    listOf("The plugin 'Test' is too slow and missed 3 notifications")
            } finally {
                logger.detachAppender(messages)
            }
        }

        test("titles are found and loaded") {
            file("test.jar").writePlugin()
            plugins.start()
            plugins.update(TEST_PLUGIN, ON)
            val provider = plugins.findProviders().single()
            val query = ProviderQuery(MediaKind.MOVIE, text = "home movie", year = 2001)
            provider
                .search(query)
                .shouldBeInstanceOf<WorkerOutcome.Success<List<*>>>()
                .value.size shouldBe 2
            val best = (provider.search(query.copy(firstResultOnly = true)) as WorkerOutcome.Success).value.single()
            best.remoteId.canonical shouldBe "$TEST_PLUGIN:movie:home"

            // Those of an NFO file, which must not lead to another title with a similar name.
            suspend fun findByIds(ids: ExternalIds) =
                (provider.search(query.copy(externalIds = ids)) as WorkerOutcome.Success).value.map { it.remoteId }
            findByIds(ExternalIds(tmdb = 7)) shouldBe listOf(best.remoteId)
            findByIds(ExternalIds(imdb = "tt0000007")) shouldBe listOf(best.remoteId)
            findByIds(ExternalIds(tmdb = 8, imdb = "tt0000008")).shouldBeEmpty()

            val movie = (provider.fetch(best.remoteId) as WorkerOutcome.Success).value.shouldBeInstanceOf<ProviderRecord.Movie>()
            movie.year shouldBe 2001
            movie.sortTitle shouldBe "Movie, Home"
            movie.releaseDate.toString() shouldBe "2001-05-06T00:00:00Z"
            movie.credits.map { it.job } shouldBe listOf(null, "DIRECTOR")
            movie.images.single().hint shouldBe TEST_PLUGIN

            val showId = RemoteId.parseOrThrow("$TEST_PLUGIN:tv:home")
            val show = (provider.fetch(showId) as WorkerOutcome.Success).value.shouldBeInstanceOf<ProviderRecord.TvShow>()
            show.seasons
                .single()
                .episodes
                .single()
                .remoteId.canonical shouldBe "$TEST_PLUGIN:tv:home-1-2"

            provider
                .fetch(RemoteId.parseOrThrow("$TEST_PLUGIN:movie:unknown"))
                .shouldBeInstanceOf<WorkerOutcome.Failure.ParserFailure>()
            val moved = provider.fetch(RemoteId.parseOrThrow("$TEST_PLUGIN:movie:moved"))
            moved.shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>().cause?.message shouldBe
                "The plugin Test failed. See Settings > Integrations."
            listOf("error", "cancelled", "wrong id").forEach { text ->
                provider.search(query.copy(text = text)).shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
            }
            find()
                .single()
                .lastFailure
                ?.message
                .orEmpty() shouldContain "Title search"
            // Neither the text of the plugin nor the one from the web is a picture, and other addresses are unknown.
            listOf("local:text", "https://image.invalid/a.jpg", "file:///etc/passwd").forEach { address ->
                provider.fetchImageBytes(ProviderImageSource(address, ImageType.POSTER)).shouldBeInstanceOf<WorkerOutcome.Failure>()
            }
        }

        test("subtitles are found, and users only see messages that are for them") {
            file("test.jar").writePlugin()
            plugins.start()
            plugins.update(TEST_PLUGIN, ON)
            val provider = plugins.subtitleProviders.single()
            val query = SubtitleQuery("eng", "file.mkv", "Memento")
            val subtitle = provider.search(query).single()
            subtitle.provider shouldBe TEST_PLUGIN
            subtitle.isExactMatch shouldBe true
            provider.download(subtitle.fileId).decodeToString() shouldBe "subtitle 1"
            shouldThrow<SubtitleProviderException> { provider.search(query.copy(title = "limit")) }.message shouldBe "Try again tomorrow."
            shouldThrow<SubtitleProviderException> { provider.search(query.copy(title = "error")) }.message shouldNotContain "secret"
        }
    })
