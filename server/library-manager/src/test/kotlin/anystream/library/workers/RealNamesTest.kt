/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.library.workers

import anystream.media.file.TvFileNameParser
import anystream.media.file.episodeTitle
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Clock

/**
 * Names of real files with the episodes that the metadata service has, in `real-names.txt`. Below the name of a show are its
 * episodes and then the files with the expected ones, with "?" when they have to be checked and "-" for none.
 */
class RealNamesTest :
    FunSpec({
        val parser = TvFileNameParser()
        val now = Clock.System.now()
        val shows = RealNamesTest::class.java
            .getResource("/matching/real-names.txt")!!
            .readText()
            .trim()
            .split("\n\n")
            .map(String::lines)

        shows.forEachIndexed { index, lines ->
            val title = lines.first().removePrefix("# ")
            val (files, episodes) = lines.drop(1).map { it.split('\t') }.partition { (_, name) -> FILE.containsMatchIn(name) }

            test("$index $title") {
                val metadata = episodes.map { (number, name) ->
                    val (season, episode) = number.split('x').map(String::toInt)
                    Metadata(
                        id = MetadataId(number),
                        title = name.ifEmpty { null },
                        index = episode,
                        parentIndex = season,
                        mediaKind = MediaKind.TV,
                        mediaType = MediaType.TV_EPISODE,
                        createdAt = now,
                        updatedAt = now,
                    )
                }
                val named = files.map { (_, file) ->
                    val name = file.substringBeforeLast('.')
                    val episode = parser.parseFile(name)!!
                    NamedEpisode(file, "Season ${episode.seasonNumber}", episode, parser.episodeTitle(name))
                }
                val order = EpisodeOrder(named, metadata, listOf(title))
                val found = named.map { file ->
                    val episode = order[file]
                    val isCertain = episode?.isCertain == true && order.isConfirmed(file)
                    val number = episode?.episodes?.joinToString("+") { it.id.value } ?: "-"
                    number + (if (isCertain || episode == null) "" else "?") + "\t" + file.path
                }
                found.joinToString("\n") shouldBe files.joinToString("\n") { it.joinToString("\t") }
            }
        }
    })

private val FILE = Regex("""\.(mkv|avi|mp4|m4v)$""")
