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
package anystream.media.file

import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import kotlinx.datetime.LocalDate
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/** More than any file has, everything above is a number of something else. */
private const val MAX_EPISODES = 10

private const val WORD_START = """(?<![\p{L}\d])"""
private const val EPISODE_WORDS = "episode|épisode|episodio|episódio|folge|capitulo|capítulo|серия"

/** Like `S01E02`, `S01E02E03`, `S01E02-E03`, `S01E02-03-04`, `s01.e02` and `S2024E05`. */
private val SEASON_EPISODE = Regex(
    WORD_START + """s(\d{1,2}|(?:19|20)\d{2})[\s._-]*e(\d{1,4})(?!\d)""" +
        """((?:[\s._+&-]*(?:s\d{1,4}[\s._-]*)?e\d{1,4}(?!\d))+|(?:-\d{1,4}(?![\p{L}\d]))+)?""",
    RegexOption.IGNORE_CASE,
)
private val NEXT_EPISODE = Regex("""(?:s(\d{1,4})[\s._-]*)?e(\d{1,4})""", RegexOption.IGNORE_CASE)

/** Like `1x02`, `1x02-03-04` and `1x02-1x03`, but not the end of `DDP5.1x264`. */
private val SEASON_X_EPISODE = Regex(
    WORD_START + """(?<!\d\.)(\d{1,2})x(\d{1,3})(?!\d)""" +
        """((?:[\s._+&-]*(?:\d{1,2})?x\d{1,3}(?!\d))+|(?:-\d{1,3}(?![\p{L}\d]))+)?""",
    RegexOption.IGNORE_CASE,
)
private val NEXT_X_EPISODE = Regex("""(\d{1,2})?x(\d{1,3})""", RegexOption.IGNORE_CASE)

/** Like `Season 1 Episode 2`, and `S2 - 05` or `2nd Season - 05` in names of anime. */
private val SEASON_WORD_EPISODE = Regex(
    WORD_START + """(?:$SEASON_PATTERN)[\s._-]*(\d{1,2})[\s._,-]*(?:$EPISODE_WORDS)[\s._-]*(\d{1,4})(?!\d)""",
    RegexOption.IGNORE_CASE,
)
private const val DASH_EPISODE = """\s+-\s+(\d{1,4})(?:v\d)?(?=\s*(?:$|[\[(]|-\s))"""
private val SEASON_DASH_EPISODE = Regex(
    WORD_START + """(?:s|(?:$SEASON_PATTERN)\s*)(\d{1,2})$DASH_EPISODE""",
    RegexOption.IGNORE_CASE,
)
private val SEASON_ORDINAL_EPISODE = Regex(
    WORD_START + """(\d{1,2})(?:st|nd|rd|th)\s+season$DASH_EPISODE""",
    RegexOption.IGNORE_CASE,
)
private val DATE = Regex("""(?<!\d)((?:19|20)\d{2})([.\-_ ])(\d{2})\2(\d{2})(?!\d)""")

private val BRACKETS = Regex("""\[[^]]*]|\([^)]*\)|\{[^}]*\}""")
private val BRACKETED_NUMBER = Regex("""\[\d{1,4}(?:v\d)?]""")

/** Where the description of a file starts, whose numbers have nothing to do with episodes. */
private val DESCRIPTION = Regex(
    """(?<=[\s-])(?:\d{3,4}[pi]|\d{3,4}x\d{3,4}|4k|uhd|[xh] ?26[45]|hevc|avc|xvid|""" +
        """\d{1,2}-?bit|hi10p?|blu-?ray|b[dr]-?rip|bd|dvd(?:-?rip)?|""" +
        """web(?:-?dl|-?rip)?|hdtv|remux|(?:aac|e?ac3|ddp?|dts|flac|opus|truehd)[\d. ]*|proper|repack|s\d{1,2}(?:-?s?\d{1,2})?)(?![\p{L}\d]).*$""",
    RegexOption.IGNORE_CASE,
)

/** Of "01+03", only the first one is known, as a file can't have a gap. */
private const val NUMBER = """(\d{1,4})(-\d{1,4})?(?:\+\d{1,4})*(?:v\d)?"""
private const val PADDED_NUMBER = """(0\d{1,3})(-\d{1,4})?(?:v\d)?"""

/** Numbers without a season, the least ambiguous first. */
private val NUMBERS = listOf(
    // "Episode 05", "Ep. 5" and "E05".
    Regex("""$WORD_START(?:(?:$EPISODE_WORDS|eps?)[\s.#-]*|e)$NUMBER(?![\p{L}\d]|\.\d)""", RegexOption.IGNORE_CASE),
    // "05 - Title", "05. Title" and "05 Title".
    Regex("""^\s*$PADDED_NUMBER(?=\s|\.\s|$)"""),
    // "Show - 05" and "Show - 05 - Title".
    Regex("""\s-\s+#?$NUMBER(?=\s*$|\s+-\s)"""),
    Regex("""\s-\s+#?$PADDED_NUMBER(?=\s)"""),
    // "5 - Title", "5. Title" and "5".
    Regex("""^\s*$NUMBER(?=\s*$|\s+-\s|\.\s)"""),
    // "Show 05" and "Show-05".
    Regex("""(?:\s|(?<=\p{L})-)(\d{2,4})(-\d{1,4})?(?:v\d)?\s*$"""),
)

/** What else is numbered next to the episodes. */
private val OTHER_NUMBERED = Regex(
    WORD_START +
        """(?:ova|oad|nc ?op|nc ?ed|op|ed|opening|ending|specials?|sp|movie|film|trailer|teaser|pv|cm|menu|extras?|bonus|preview|""" +
        """part|season|disc|disk|cd|dvd|volume|vol|cour|book|chapter)[\s.#-]*$""",
    RegexOption.IGNORE_CASE,
)

class TvFileNameParser : FileNameParser {
    override fun parseFileName(path: Path): ParsedFileNameResult {
        val isDirectory = path.isDirectory() || path.extension.isEmpty()
        val name = if (isDirectory) path.name else path.nameWithoutExtension
        if (isDirectory) folderLabel(name, season = null)?.season?.let { return ParsedFileNameResult.Tv.SeasonFolder(it) }
        return (if (isDirectory) parseEpisode(name) else parseFile(name))
            ?: parseReleaseName(name).let { (title, year) -> ParsedFileNameResult.Tv.ShowFolder(title, year) }
    }

    /** Reads the [name] of a file without its extension, null when it isn't the one of an episode. */
    internal fun parseFile(name: String): EpisodeFile? = findInFile(name)?.episode

    /** Reads the [name] of anything. Without a season or date it isn't an episode, folders can have numbers too. */
    internal fun parseEpisode(name: String): EpisodeFile? = findEpisode(name)?.episode

    /** Null when [name] isn't the one of an episode file. */
    internal fun textBeforeFileEpisode(name: String): String? = findInFile(name)?.let { name.take(it.start) }

    /** Null when [name] isn't the one of an episode file. */
    internal fun textBehindFileEpisode(name: String): String? = findInFile(name)?.let { name.drop(it.end) }

    /** Null when [name] doesn't have a season or date. */
    internal fun textBeforeEpisode(name: String): String? = findEpisode(name)?.let { name.take(it.start) }

    private class Match(
        val start: Int,
        val end: Int,
        val episode: EpisodeFile,
    )

    private fun findInFile(name: String): Match? = findEpisode(name) ?: findNumber(name)

    private fun findEpisode(name: String): Match? =
        SEASON_EPISODE.find(name)?.toMatch(NEXT_EPISODE)
            ?: SEASON_WORD_EPISODE.find(name)?.toMatch()
            ?: SEASON_DASH_EPISODE.find(name)?.toMatch()
            ?: SEASON_ORDINAL_EPISODE.find(name)?.toMatch()
            ?: SEASON_X_EPISODE.find(name)?.toMatch(NEXT_X_EPISODE)
            ?: findDate(name)

    private fun MatchResult.toMatch(next: Regex? = null): Match {
        val season = groupValues[1].toInt()
        val first = groupValues[2]
        val others = if (next == null) "" else groupValues[3]
        val named = next?.findAll(others)?.toList().orEmpty()
        val last = when {
            named.isEmpty() -> readLastOfAll(first, others)

            // "S01E10-S02E01" is no range of a season.
            named.any { it.groupValues[1].run { isNotEmpty() && toInt() != season } } -> null

            else -> readLastOfNamed(first.toInt(), others, named)
        }
        return Match(range.first, range.last + 1, EpisodeFile(season, first.toInt(), last?.takeIf { isRange(first.toInt(), it) }))
    }

    private fun findDate(name: String): Match? =
        DATE.findAll(name).firstNotNullOfOrNull { match ->
            val (year, _, month, day) = match.destructured
            val date = runCatching { LocalDate(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
            date?.let { Match(match.range.first, match.range.last + 1, EpisodeFile(airDate = it)) }
        }

    private fun findNumber(name: String): Match? {
        // Everything keeps its position.
        val isScene = ' ' !in name.trim()
        val text = BRACKETS
            .replace(name) { match ->
                val content = match.value.drop(1).dropLast(1)
                if (BRACKETED_NUMBER.matches(match.value)) " $content " else " ".repeat(match.value.length)
            }.replace('_', ' ')
            .let { if (isScene) it.replace('.', ' ') else it }
            .replace(DESCRIPTION, "")
            .trimEnd(' ', '-')
        val match = NUMBERS.firstNotNullOfOrNull { pattern ->
            pattern.findAll(text).firstOrNull { !isYear(it.groupValues[1]) }
        } ?: return null
        if (OTHER_NUMBERED.containsMatchIn(text.take(match.groups[1]!!.range.first))) return null
        val first = match.groupValues[1]
        val last = readLast(first, match.groupValues[2])?.takeIf { isRange(first.toInt(), it) }
        return Match(match.range.first, match.range.last + 1, EpisodeFile(absoluteNumber = first.toInt(), lastEpisodeNumber = last))
    }

    /** The end of "E01E02" and "E01-E03". "E01E03" doesn't say that it has the second one, so it ends with the first. */
    private fun readLastOfNamed(
        first: Int,
        text: String,
        named: List<MatchResult>,
    ): Int {
        var last = first
        var position = 0
        for (match in named) {
            val number = match.groupValues[2].toInt()
            val hasDash = '-' in text.substring(position, match.range.first)
            position = match.range.last + 1
            if (number > last + 1 && !hasDash) break
            last = number
        }
        return last
    }

    /** The end of "01-02-03". Numbers that don't go on from there are something else. */
    private fun readLastOfAll(
        first: String,
        text: String,
    ): Int {
        var last = first.toInt()
        for (number in text.split('-').drop(1)) {
            last = readLast(first, number)?.takeIf { it > last && isRange(first.toInt(), it) } ?: break
        }
        return last
    }

    /** The end of "01-02". The one of "01-2" is more likely a copy or part. */
    private fun readLast(
        first: String,
        text: String,
    ): Int? = text.removePrefix("-").takeIf { it.length >= minOf(first.length, 2) }?.toIntOrNull()

    private fun isRange(
        first: Int,
        last: Int,
    ): Boolean = last in first + 1..<first + MAX_EPISODES

    private fun isYear(number: String): Boolean = number.length == 4 && number.toInt().isReleaseYear()
}

/** The folders of a file below [root], the closest one first. */
internal fun Path.foldersBelow(root: Path): List<Path> = generateSequence(parent) { it.parent }.takeWhile { it != root }.toList()

/** Which episode the [file] is, going by its name and the season of its [folders]. */
internal fun TvFileNameParser.parseEpisode(
    file: Path,
    folders: List<Path>,
): EpisodeFile? {
    val name = file.nameWithoutExtension
    val episode = parseFile(name) ?: return null
    val number = episode.absoluteNumber ?: return episode
    val title = parseShowName(textBeforeFileEpisode(name).orEmpty()).title.normalizedTitle()
    for (folder in folders) {
        val folderName = folder.name
        // The folder of this episode only.
        if (parseFile(folderName)?.absoluteNumber == number) continue
        val isTopFolder = folder == folders.last()
        val hasTitle = title.isNotEmpty() && parseShowName(folderName).title.normalizedTitle() == title
        if (!hasTitle && !isTopFolder && extrasFolderType(folderName) != null) return null
        // There are shows called "24" and "86".
        val label = folderLabel(folderName, season = null).takeUnless { isTopFolder && withoutTags(folderName).toIntOrNull() != null }
        if (hasTitle || label == null) return episode.copy(seasonNumber = seasonBehindTitle(folderName))
        if (label.season != null) return episode.copy(seasonNumber = label.season)
    }
    return episode
}
