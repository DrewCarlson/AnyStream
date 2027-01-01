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
package anystream.acquisition.files

import anystream.models.EpisodeStyle
import kotlin.math.abs

/** What stays of a long title before the end of the name is cut off. */
private const val SHORTEST_TITLE_BYTES = 40

/** A title with less than this says nothing. */
private const val SHORTEST_EPISODE_TITLE_BYTES = 8

private val EPISODE_LETTER = Regex("""(?<!\p{L})[ex]$""", RegexOption.IGNORE_CASE)
private val FALLBACKS = mapOf(
    FileNameKind.MOVIE_FOLDER to "{Movie Title} ({Release Year})",
    FileNameKind.MOVIE_FILE to "{Movie Title} ({Release Year})",
    FileNameKind.SHOW_FOLDER to "{Series TitleYear}",
    FileNameKind.SEASON_FOLDER to "Season {season:00}",
    FileNameKind.EPISODE_FILE to "{Series Title} - S{season:00}E{episode:00} - {Episode Title}",
    FileNameKind.DAILY_EPISODE_FILE to "{Series Title} - S{season:00}E{episode:00} - {Episode Title}",
    FileNameKind.ANIME_EPISODE_FILE to "{Series Title} - S{season:00}E{episode:00} - {Episode Title}",
)

internal class TokenFileNamePattern(
    override val text: String,
    override val kind: FileNameKind,
    private val parts: List<List<PatternNode>>,
) : FileNamePattern {
    override fun format(
        values: FileNameValues,
        options: FileNameOptions,
    ): String {
        if (kind.isEpisodeFile || kind == FileNameKind.SEASON_FOLDER) {
            requireNotNull(values.episodes) { "The name of an episode needs its number" }
        }
        if (kind.isEpisodeFile) require(values.episodes!!.episodes.isNotEmpty()) { "The name of an episode needs its number" }
        val folders = parts.dropLast(1).map { formatPart(it, values, options, options.maximumBytes) }
        val nameBytes = options.maximumBytes - options.reservedBytes
        val name = parts
            .last()
            .takeIf { isIdentified(it, values) }
            ?.let { formatPart(it, values, options, nameBytes) }
            .orEmpty()
        return (folders + name.ifEmpty { formatFallback(values, options, nameBytes) }).filter(String::isNotEmpty).joinToString("/")
    }

    /** Whether the [values] have what the name needs. The date and the absolute number of an episode can be missing. */
    private fun isIdentified(
        nodes: List<PatternNode>,
        values: FileNameValues,
    ): Boolean {
        if (!kind.isEpisodeFile) return true
        val roles = nodes.values().map { it.token.role }
        val episodes = values.episodes!!.episodes
        return roles.any { role ->
            when (role) {
                TokenRole.EPISODE -> TokenRole.SEASON in roles

                // Only one date is written, so it has to be the one of all episodes.
                TokenRole.AIR_DATE -> episodes.first().airDate.let { date -> date != null && episodes.all { it.airDate == date } }

                TokenRole.ABSOLUTE -> episodes.all { it.absoluteNumber != null }

                TokenRole.ORIGINAL -> values.releaseTitle != null || values.originalFileName != null

                else -> false
            }
        }
    }

    private fun formatFallback(
        values: FileNameValues,
        options: FileNameOptions,
        maximumBytes: Int,
    ): String {
        val pattern = ArrFileNamePatternParser.parse(FALLBACKS.getValue(kind), kind) as FileNamePatternResult.Valid
        val nodes = (pattern.pattern as TokenFileNamePattern).parts.single()
        return formatPart(nodes, values, options, maximumBytes).ifEmpty { "Unnamed" }
    }

    private fun formatPart(
        nodes: List<PatternNode>,
        values: FileNameValues,
        options: FileNameOptions,
        maximumBytes: Int,
    ): String {
        val formatter = Formatter(kind, values, options)
        while (true) {
            val name = formatter.format(nodes).toFileName()
            val excess = name.byteCount - maximumBytes
            if (excess <= 0) return name
            if (!formatter.shortenTitles(excess)) return name.takeBytes(maximumBytes).toFileName()
        }
    }
}

private class Formatter(
    private val kind: FileNameKind,
    private val values: FileNameValues,
    private val options: FileNameOptions,
) {
    private var episodeTitleLimit = Int.MAX_VALUE
    private var titleLimit = Int.MAX_VALUE

    /** What was used by the last call of [format]. */
    private var episodeTitleBytes = 0
    private var titleBytes = 0

    fun format(nodes: List<PatternNode>): String {
        episodeTitleBytes = 0
        titleBytes = 0
        return formatNodes(nodes).orEmpty()
    }

    /** Takes [bytes] from the title of the episode first, false when there is nothing left to take. */
    fun shortenTitles(bytes: Int): Boolean {
        when {
            episodeTitleBytes > 0 -> {
                episodeTitleLimit = (episodeTitleBytes - bytes).takeIf { it >= SHORTEST_EPISODE_TITLE_BYTES } ?: 0
            }

            titleBytes > SHORTEST_TITLE_BYTES -> {
                titleLimit = maxOf(titleBytes - bytes, SHORTEST_TITLE_BYTES)
            }

            else -> {
                return false
            }
        }
        return true
    }

    /** Null when they have tokens, but no value for any of them. */
    private fun formatNodes(nodes: List<PatternNode>): String? {
        val texts = nodes.map { it to formatNode(it) }
        val hasTokens = nodes.any { it !is PatternNode.Text }
        if (hasTokens && texts.none { (node, text) -> node !is PatternNode.Text && text != null }) return null
        return buildString {
            // The separator in front of a missing value, which has another one behind it.
            var separator: Char? = null
            var isMissing = false
            for ((node, text) in texts) {
                if (text == null) {
                    isMissing = true
                    continue
                }
                append(if (isMissing && separator != null && text.startsWith(separator)) text.drop(1) else text)
                separator = text.lastOrNull()?.takeIf { node is PatternNode.Text && (it == '.' || it == '_') }
                isMissing = false
            }
        }
    }

    private fun formatNode(node: PatternNode): String? =
        when (node) {
            is PatternNode.Text -> node.text
            is PatternNode.Group -> formatNodes(node.nodes)?.let { node.start + it + node.end }
            is PatternNode.EpisodeNumbers -> formatEpisodes(node)
            is PatternNode.Value -> formatValue(node)?.let { node.prefix + it + node.suffix }
        }

    private fun formatValue(node: PatternNode.Value): String? =
        when (node.token.role) {
            TokenRole.SEASON -> {
                values.episodes?.season?.padded(node.digits)
            }

            TokenRole.ABSOLUTE -> {
                formatAbsolute(node.digits)
            }

            TokenRole.AIR_DATE -> {
                values.episodes
                    ?.episodes
                    ?.firstOrNull()
                    ?.airDate
                    ?.toString()
                    ?.replace('-', node.separator)
            }

            else -> {
                formatText(node)
            }
        }

    private fun formatText(node: PatternNode.Value): String? {
        val option = node.option
        val value = node.token
            .read(values, option, kind)
            ?.toFileNameText(options.colonStyle)
            ?.ifEmpty { null } ?: return null
        val length = option?.takeIf { node.token.option != TokenOption.NAMES }?.toIntOrNull()
        val text = (if (length == null) value else value.shorten(abs(length), isAtStart = length < 0))
            .let {
                when (node.case) {
                    PatternNode.Case.UNCHANGED -> it
                    PatternNode.Case.UPPER -> it.uppercase()
                    PatternNode.Case.LOWER -> it.lowercase()
                }
            }.replace(' ', node.separator)
        return when (node.token.role) {
            TokenRole.TITLE -> text.shorten(titleLimit).also { titleBytes = maxOf(titleBytes, it.byteCount) }
            TokenRole.EPISODE_TITLE -> text.shorten(episodeTitleLimit).also { episodeTitleBytes = maxOf(episodeTitleBytes, it.byteCount) }
            else -> text
        }.ifEmpty { null }
    }

    private fun formatAbsolute(digits: Int): String? {
        val numbers = values.episodes
            ?.episodes
            .orEmpty()
            .map { it.absoluteNumber ?: return null }
        if (numbers.isEmpty()) return null
        val sorted = numbers.sorted()
        return if (sorted.size > 1 && isRange(sorted)) {
            sorted.first().padded(digits) + "-" + sorted.last().padded(digits)
        } else {
            sorted.joinToString("+") { it.padded(digits) }
        }
    }

    private fun formatEpisodes(node: PatternNode.EpisodeNumbers): String? {
        val episodes = values.episodes ?: return null
        val numbers = episodes.episodes
            .map(EpisodeValue::number)
            .distinct()
            .sorted()
        if (numbers.isEmpty()) return null
        val digits = node.episode.digits
        val letter = EPISODE_LETTER.find(node.middle)?.value.orEmpty()
        val season = node.season?.let { node.seasonLetter + episodes.season.padded(it.digits) }.orEmpty() + node.middle
        val first = node.season?.prefix.orEmpty() + season + node.episode.prefix + numbers.first().padded(digits)
        val others = numbers.drop(1).map { it.padded(digits) }
        if (others.isEmpty()) return first + node.episode.suffix
        // A dash would claim the numbers in between, in every style.
        if (!isRange(numbers)) return first + others.joinToString("") { letter.ifEmpty { "+" } + it } + node.episode.suffix
        // Without a letter, the numbers can only be told apart by a dash.
        val style = options.episodeStyle.takeIf { letter.isNotEmpty() } ?: EpisodeStyle.EXTEND
        val text = when (style) {
            EpisodeStyle.DUPLICATE -> {
                others.joinToString("") { ".$season$it" }
            }

            EpisodeStyle.REPEAT -> {
                others.joinToString("") { letter + it }
            }

            EpisodeStyle.SCENE -> {
                others.joinToString("") { "-$letter$it" }
            }

            EpisodeStyle.EXTEND -> {
                others.joinToString("") { "-$it" }
            }

            EpisodeStyle.RANGE -> {
                "-" + others.last()
            }

            EpisodeStyle.PREFIXED_RANGE -> {
                "-" + letter + others.last()
            }
        }
        return first + text + node.episode.suffix
    }

    private fun isRange(numbers: List<Int>): Boolean = numbers.last() - numbers.first() == numbers.size - 1

    private fun Int.padded(digits: Int): String = toString().padStart(digits, '0')
}
