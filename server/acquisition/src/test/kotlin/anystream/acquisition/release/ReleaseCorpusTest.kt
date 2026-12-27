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
package anystream.acquisition.release

import io.kotest.assertions.fail
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.toPath
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTime

/** The names have dates and years, so the day may not change. */
internal val TEST_PARSER = ReleaseParser(
    object : Clock {
        override fun now(): Instant = Instant.parse("2026-12-27T12:00:00Z")
    },
)

private const val COMPLETE = " => "
private const val PARTIAL = " ~> "

class ReleaseCorpusTest :
    FunSpec({
        test("reads all names as expected") {
            val folder = requireNotNull(ReleaseCorpusTest::class.java.getResource("/release-names")).toURI().toPath()
            var count = 0
            val differences = folder.listDirectoryEntries().filter { it.extension == "txt" }.sorted().flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (line.isBlank() || line.startsWith("#")) return@mapIndexedNotNull null
                    count++
                    differenceOf(line)?.let { "${file.name}:${index + 1}\n$it" }
                }
            }
            count shouldBeGreaterThan 1500
            if (differences.isNotEmpty()) fail("${differences.size} of $count names\n\n${differences.joinToString("\n\n")}")
        }

        test("refuses names that are too long") {
            TEST_PARSER.parse("Quiet.River.2020.1080p." + "x264.".repeat(200)).shouldBeNull()
        }

        test("reads strange names without failing") {
            val parts = listOf("[", ")", " - ", ".", "S01", "E02", "05", "(2020)", "1080p", "v2", "Part ı", "Title", "E𝟎𝟓", "Part𝟓")
            val pairs = parts.flatMap { first -> parts.map { first + it } }
            for (name in pairs.flatMap { pair -> parts.map { pair + it } }) {
                TEST_PARSER.parse(name)
                TEST_PARSER.parseFile(name).name shouldBe name
            }
        }

        test("reads names with long separators in no time") {
            val names = listOf("-", " ", ".", "- ", " -", "_.", "(", "[a] ").flatMap { separator ->
                val length = 450 / separator.length
                listOf("Lost" + separator.repeat(length) + "S01E02 1080p", "Lost S01E02" + separator.repeat(length) + "1080p WEB-DL-FOX")
            }
            TEST_PARSER.parse(names.first())
            measureTime { names.forEach { TEST_PARSER.parse(it) } } shouldBeLessThan 5.seconds
        }

        test("reads files without a title") {
            TEST_PARSER.parse("S01E05.1080p.mkv").shouldBeNull()
            TEST_PARSER.parseFile("S01E05.1080p.mkv").describe() shouldBe "title= | episodes=S1E5 | quality=P1080"
        }
    })

/** Null when the parser reads what the [line] says. */
private fun differenceOf(line: String): String? {
    val separator = if (COMPLETE in line) COMPLETE else PARTIAL
    val name = line.substringBeforeLast(separator)
    val actual = TEST_PARSER.parse(name)?.describe() ?: "refused"
    if (separator !in line) return "not checked yet:\n$name$COMPLETE$actual"
    val expected = line.substringAfterLast(separator)
    val isSame = if (separator == COMPLETE) {
        actual == expected
    } else {
        val fields = actual.toFields()
        expected.toFields().all { (field, value) -> fields[field].orEmpty() == value }
    }
    return if (isSame) null else "$name\n  expected: $expected\n  actual:   $actual"
}

private fun String.toFields(): Map<String, String> = split(" | ").associate { it.substringBefore('=') to it.substringAfter('=', "") }

/** In the format of the files, see the README next to them. */
internal fun ReleaseName.describe(): String =
    listOfNotNull(
        "title=" + titles.joinToString(" // "),
        year?.let { "year=$it" },
        episodes?.let { "episodes=" + it.describe() },
        episodeTitle?.let { "named=$it" },
        edition?.let { "edition=$it" },
        listOfNotNull(quality.resolution, quality.source, quality.modifier.takeIf { it != QualityModifier.NONE })
            .joinToString(" ")
            .asField("quality"),
        revision.takeIf { it != Revision() }?.run {
            "revision=$version" + (if (real > 0) " real $real" else "") + (if (isRepack) " repack" else "")
        },
        videoCodec?.let { "codec=$it" },
        bitDepth?.let { "bits=$it" },
        hdr
            .map { it.name }
            .sorted()
            .joinToString("+")
            .asField("hdr"),
        audio
            .joinToString { listOfNotNull(it.codec, it.channels, "ATMOS".takeIf { _ -> it.isAtmos }).joinToString(" ") }
            .asField("audio"),
        languages
            .run {
                listOf(
                    audio.sorted().joinToString("+"),
                    if (hasOriginal) "original" else "",
                    if (hasSeveral) "several" else "",
                ).filter(String::isNotEmpty).joinToString(" ")
            }.asField("languages"),
        languages
            .run {
                listOf(subtitles.sorted().joinToString("+"), if (hasBurnedInSubtitles) "burned" else "")
                    .filter(String::isNotEmpty)
                    .joinToString(" ")
            }.asField("subtitles"),
        "3d".takeIf { is3d },
        "bonus".takeIf { isBonusMaterial },
        service?.let { "service=$it" },
        group?.let { "group=$it" },
        part?.let { "part=$it" },
        imdbId?.let { "imdb=$it" },
        tmdbId?.let { "tmdb=$it" },
        tvdbId?.let { "tvdb=$it" },
        checksum?.let { "checksum=$it" },
        unclear.sorted().joinToString("+").asField("unclear"),
    ).joinToString(" | ")

private fun String.asField(name: String): String? = if (isEmpty()) null else "$name=$this"

private fun ReleaseEpisodes.describe(): String =
    when (this) {
        is ReleaseEpisodes.Numbers -> {
            "S${season}E${episodes.compact()}" + (if (absolute.isEmpty()) "" else " abs ${absolute.compact()}")
        }

        is ReleaseEpisodes.AirDate -> {
            "date $date" + (part?.let { " part $it" } ?: "")
        }

        is ReleaseEpisodes.Absolute -> {
            "abs ${episodes.compact()}" + (if (isPack) " pack" else "")
        }

        is ReleaseEpisodes.Seasons -> {
            "S${seasons.compact()}" + (part?.let { " part $it" } ?: "") + (if (isExtras) " extras" else "")
        }

        ReleaseEpisodes.CompleteSeries -> {
            "series"
        }

        is ReleaseEpisodes.Parts -> {
            "part ${parts.compact()}" + (total?.let { " of $it" } ?: "")
        }

        is ReleaseEpisodes.Special -> {
            "special" + (season?.let { " S$it" } ?: "") + (title?.let { " $it" } ?: "")
        }
    }

private fun List<Int>.compact(): String {
    val isRange = size > 2 && this == (first()..last()).toList()
    return if (isRange) "${first()}-${last()}" else joinToString("+")
}
