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
package testplugin

import anystream.plugin.api.AnyStreamPlugin
import anystream.plugin.api.Episode
import anystream.plugin.api.MetadataProvider
import anystream.plugin.api.Notifier
import anystream.plugin.api.Person
import anystream.plugin.api.PersonRole
import anystream.plugin.api.Picture
import anystream.plugin.api.PictureType
import anystream.plugin.api.PluginContext
import anystream.plugin.api.ScheduledTask
import anystream.plugin.api.Season
import anystream.plugin.api.ServerEvent
import anystream.plugin.api.SubtitleMatch
import anystream.plugin.api.SubtitleProvider
import anystream.plugin.api.SubtitleQuery
import anystream.plugin.api.Title
import anystream.plugin.api.TitleKind
import anystream.plugin.api.TitleMatch
import anystream.plugin.api.TitleQuery
import anystream.plugin.api.UserMessageException
import kotlinx.coroutines.delay
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/** Packed into a jar by the tests, and writes what happens to it into the file `log` of its folder. */
class TestPlugin : AnyStreamPlugin() {
    private lateinit var context: PluginContext
    override var metadataProvider: MetadataProvider? = null
    override var subtitleProvider: SubtitleProvider? = null
    override var notifier: Notifier? = null
    override var tasks: List<ScheduledTask> = emptyList()

    override suspend fun start(context: PluginContext) {
        this.context = context
        if (context.settings["greeting"] == "fail") throw NoClassDefFoundError("org/example/Missing")
        write("start ${context.settings["greeting"]}")
        write(if (canLoad("anystream.service.plugins.Plugins")) "sees the server" else "is separate")
        metadataProvider = TestMetadata()
        subtitleProvider = TestSubtitles()
        notifier = object : Notifier {
            override val events = setOf(ServerEvent.TITLES_ADDED)

            override suspend fun send(event: ServerEvent) {
                write("${event.type} ${event.titles.joinToString { it.name }}")
                // Until the test creates this file.
                if (event.titles.any { it.name == "slow" }) {
                    while (!Files.exists(context.dataPath.resolve("continue"))) delay(10)
                }
            }
        }
        tasks = listOf(
            object : ScheduledTask {
                override val id = "work"
                override val name = "Work"
                override val description = "Does nothing useful."
                override val interval: Duration = 1.hours

                override suspend fun run() = write("task")
            },
        )
    }

    override suspend fun stop() = write("stop")

    private fun canLoad(name: String) = runCatching { Class.forName(name, false, javaClass.classLoader) }.isSuccess

    private fun write(line: String) {
        val file: Path = context.dataPath.resolve("log")
        Files.write(file, listOf(line), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }
}

class TestMetadata : MetadataProvider {
    override suspend fun search(query: TitleQuery): List<TitleMatch> =
        when (query.name) {
            "error" -> throw StackOverflowError()
            "cancelled" -> throw CancellationException("Not by the server")
            "wrong id" -> listOf(TitleMatch("a:b", "Wrong"))
            else -> listOf(TitleMatch("other", "Something else"), TitleMatch("home", "Home Movie").apply { year = 2001 })
        }

    override suspend fun load(
        kind: TitleKind,
        id: String,
    ): Title? {
        if (id == "moved") return Title("home", "Home Movie")
        if (id != "home") return null
        return Title(id, "Home Movie").apply {
            sortName = "Movie, Home"
            releaseDate = LocalDate.of(2001, 5, 6)
            tmdbId = 7
            imdbId = "tt0000007"
            genres = listOf("Family")
            people = listOf(Person("Ada", PersonRole.ACTOR).apply { character = "Herself" }, Person("Bob", PersonRole.DIRECTOR))
            pictures = listOf(Picture(PictureType.POSTER, "local:poster"))
            seasons = listOf(Season(1).apply { episodes = listOf(Episode(2, "Second")) })
        }
    }

    override suspend fun loadPicture(address: String): ByteArray? = if (address == "local:text") "text".encodeToByteArray() else null
}

class TestSubtitles : SubtitleProvider {
    override suspend fun search(query: SubtitleQuery): List<SubtitleMatch> =
        when (query.name) {
            "limit" -> throw UserMessageException("Try again tomorrow.")
            "error" -> error("secret path")
            else -> listOf(SubtitleMatch("1").apply { isExactMatch = true })
        }

    override suspend fun download(id: String): ByteArray = "subtitle $id".encodeToByteArray()
}
