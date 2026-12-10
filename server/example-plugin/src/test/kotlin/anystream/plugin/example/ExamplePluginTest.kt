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
package anystream.plugin.example

import anystream.plugin.api.PluginContext
import anystream.plugin.api.PluginLog
import anystream.plugin.api.ServerEvent
import anystream.plugin.api.SubtitleQuery
import anystream.plugin.api.TitleKind
import anystream.plugin.api.TitleQuery
import anystream.plugin.api.UserMessageException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readLines
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class ExamplePluginTest :
    FunSpec({
        val folder = tempdir().toPath()

        suspend fun start(changes: Map<String, String> = emptyMap()): ExamplePlugin {
            val context = object : PluginContext {
                override val settings = mapOf("keptDays" to "30", "subtitleFolder" to "") + changes
                override val dataPath: Path = folder
                override val scope = CoroutineScope(Job())
                override val log = mockk<PluginLog>(relaxed = true)
            }
            return ExamplePlugin().apply { start(context) }
        }

        test("what was watched is logged for some days") {
            val plugin = start()
            val now = Clock.System.now()
            listOf(now - 40.days, now).forEach { time ->
                val event = ServerEvent(ServerEvent.PLAYBACK_WATCHED, "id", time).apply {
                    user = ServerEvent.User("id", "Lea")
                    title = ServerEvent.Title("id", "TV_EPISODE", "Pilot\tagain").apply { show = "The Show" }
                }
                plugin.notifier.shouldNotBeNull().send(event)
            }
            val log = folder.resolve("watched.tsv")
            log.readLines().last() shouldBe "$now\tLea\tThe Show: Pilot again"
            plugin.tasks.single().run()
            log.readLines().map { it.substringBefore('\t') } shouldBe listOf("$now")
        }

        test("movies are read from text files") {
            val titles = folder.resolve("titles").createDirectories()
            val provider = start().metadataProvider.shouldNotBeNull()
            titles.resolve("birthday.properties").writeText("name=The Birthday\nyear=2024\ngenres=Family, Party\n")
            titles.resolve("birthday.jpg").writeBytes(byteArrayOf(1, 2))
            titles.resolve("old birthday.properties").writeText("name=The Old Birthday")
            folder.resolve("private.properties").writeText("name=Private")

            val match = provider.search(TitleQuery(TitleKind.MOVIE, "birthday")).single()
            val title = provider.load(TitleKind.MOVIE, match.id).shouldNotBeNull()
            title.year shouldBe 2024
            title.genres shouldBe listOf("Family", "Party")
            provider.loadPicture(title.pictures.single().address) shouldBe byteArrayOf(1, 2)
            provider.load(TitleKind.MOVIE, "../private").shouldBeNull()
            provider.search(TitleQuery(TitleKind.MOVIE, "unknown")).shouldBeEmpty()
        }

        test("subtitles are only found in their folder") {
            start().subtitleProvider.shouldBeNull()
            val subtitles = folder.resolve("subtitles").createDirectories()
            subtitles.resolve("Movie.eng.srt").writeText("subtitle")
            folder.resolve("private.srt").writeText("private")
            val provider = start(mapOf("subtitleFolder" to "$subtitles")).subtitleProvider.shouldNotBeNull()

            val match = provider.search(SubtitleQuery("eng", "Movie.mkv", "Movie")).single()
            provider.download(match.id).decodeToString() shouldBe "subtitle"
            provider.search(SubtitleQuery("deu", "Movie.mkv", "Movie")).shouldBeEmpty()
            shouldThrow<UserMessageException> { provider.download("../private.srt") }
        }
    })
