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

import anystream.acquisition.files.FileNamePatternProblem.Kind

/** Behind the opening brace: text that disappears with the value, the name, an option and text again. */
private val TOKEN = Regex("""([^\p{L}\d]*)(\p{L}[\p{L}\d]*(?:[ ._-][\p{L}\d]+)*)(?::(.+?))?([^\p{L}\d+]*)""")
private val WORD_SEPARATOR = Regex("[ ._-]")
private val SEASON_LETTER = Regex("""(?<![\p{L}\d])s$""", RegexOption.IGNORE_CASE)

/** A piece of a pattern. */
internal sealed interface PatternNode {
    data class Text(
        val text: String,
    ) : PatternNode

    /** Text in brackets, like `[tmdb-{TmdbId}]`, that disappears when all values in it are missing. */
    data class Group(
        val start: String,
        val nodes: List<PatternNode>,
        val end: String,
    ) : PatternNode

    data class Value(
        val token: Token,
        /** Stands for the spaces in the value. */
        val separator: Char = ' ',
        val case: Case = Case.UNCHANGED,
        val option: String? = null,
        val prefix: String = "",
        val suffix: String = "",
    ) : PatternNode {
        val digits: Int get() = option?.length ?: 1
    }

    /** The numbers of the episodes with everything that belongs to them, as they are repeated for several. */
    data class EpisodeNumbers(
        /** The one before the season, or empty. */
        val seasonLetter: String,
        /** Null when the season isn't next to the episode. */
        val season: Value?,
        /** What is between season and episode. */
        val middle: String,
        val episode: Value,
    ) : PatternNode

    enum class Case { UNCHANGED, UPPER, LOWER }
}

/** All values in it, also those in groups. */
internal fun List<PatternNode>.values(): List<PatternNode.Value> =
    flatMap { node ->
        when (node) {
            is PatternNode.Text -> emptyList()
            is PatternNode.Group -> node.nodes.values()
            is PatternNode.Value -> listOf(node)
            is PatternNode.EpisodeNumbers -> listOfNotNull(node.season, node.episode)
        }
    }

/** Reads the patterns that users of Radarr and Sonarr have. */
object ArrFileNamePatternParser : FileNamePatternParser {
    override fun parse(
        text: String,
        kind: FileNameKind,
    ): FileNamePatternResult {
        if (text.isBlank()) return FileNamePatternResult.Invalid(listOf(FileNamePatternProblem(Kind.EMPTY)))
        val reader = Reader(text, kind)
        val parts = reader.read()
        val problems = reader.problems.sortedBy { it.position }.ifEmpty { findMissing(parts, kind) }
        return if (problems.isEmpty()) {
            FileNamePatternResult.Valid(TokenFileNamePattern(text, kind, parts))
        } else {
            FileNamePatternResult.Invalid(problems)
        }
    }

    /** The name itself must tell what it is, whatever its folders say. */
    private fun findMissing(
        parts: List<List<PatternNode>>,
        kind: FileNameKind,
    ): List<FileNamePatternProblem> {
        val roles = parts
            .lastOrNull()
            .orEmpty()
            .values()
            .mapTo(mutableSetOf()) { it.token.role }
        if (TokenRole.ORIGINAL in roles) return emptyList()
        val problem = when {
            kind.isMovie -> Kind.MISSING_TITLE_OR_YEAR.takeIf { TokenRole.TITLE !in roles || TokenRole.YEAR !in roles }
            kind == FileNameKind.SHOW_FOLDER -> Kind.MISSING_TITLE_OR_YEAR.takeIf { TokenRole.TITLE !in roles }
            kind == FileNameKind.SEASON_FOLDER -> Kind.MISSING_SEASON.takeIf { TokenRole.SEASON !in roles }
            else -> Kind.MISSING_EPISODE.takeIf { roles.none(::isEpisodeRole) || isEpisodeWithoutSeason(roles) }
        }
        return listOfNotNull(problem?.let { FileNamePatternProblem(it) })
    }

    private fun isEpisodeRole(role: TokenRole): Boolean =
        role == TokenRole.EPISODE || role == TokenRole.AIR_DATE || role == TokenRole.ABSOLUTE

    private fun isEpisodeWithoutSeason(roles: Set<TokenRole>): Boolean =
        TokenRole.EPISODE in roles && TokenRole.SEASON !in roles && TokenRole.AIR_DATE !in roles && TokenRole.ABSOLUTE !in roles
}

private class Reader(
    private val text: String,
    private val kind: FileNameKind,
) {
    val problems = mutableListOf<FileNamePatternProblem>()
    private var position = 0

    /** What ends the groups that are open. */
    private val ends = ArrayDeque<Char>()

    /** The parts of the path. */
    fun read(): List<List<PatternNode>> {
        val parts = mutableListOf<List<PatternNode>>()
        while (position < text.length) {
            parts += joinEpisodeNumbers(joinTexts(readNodes()))
            // The slash.
            position++
        }
        return parts.filter { it.isNotEmpty() }
    }

    /** Up to a slash or the end of a group, which isn't read. */
    private fun readNodes(): List<PatternNode> {
        val nodes = mutableListOf<PatternNode>()
        while (position < text.length) {
            val char = text[position]
            when {
                char == '/' || char == '\\' || char in ends -> {
                    return nodes
                }

                char == '{' -> {
                    nodes += readBraces()
                }

                char == '[' || char == '(' -> {
                    nodes += readBrackets(char)
                }

                else -> {
                    if (char == '}' || char in FORBIDDEN_CHARACTERS || char.isISOControl()) {
                        problems += FileNamePatternProblem(Kind.CHARACTER_NOT_ALLOWED, char.toString(), position)
                    }
                    nodes += PatternNode.Text(char.toString())
                    position++
                }
            }
        }
        return nodes
    }

    private fun readBrackets(start: Char): List<PatternNode> {
        val end = if (start == '[') ']' else ')'
        position++
        ends.addLast(end)
        val nodes = readNodes()
        ends.removeLast()
        // A bracket that isn't closed here is only text, it can be closed within a token.
        if (text.getOrNull(position) != end) return listOf(PatternNode.Text(start.toString())) + nodes
        position++
        return listOf(PatternNode.Group(start.toString(), nodes, end.toString()))
    }

    private fun readBraces(): List<PatternNode> {
        val start = position
        val next = text.indexOfAny(charArrayOf('{', '}'), start + 1)
        if (next == -1) return unclosed(start)
        if (text[next] == '}') {
            position = next + 1
            return listOfNotNull(readToken(start, text.substring(start + 1, next)))
        }
        // "{edition-{Edition Tags}}" keeps the outer braces.
        val label = text.substring(start, next)
        val forbidden = label.indexOfFirst { it in FORBIDDEN_CHARACTERS || it == '/' || it == '\\' || it.isISOControl() }
        if (forbidden != -1) {
            problems += FileNamePatternProblem(Kind.CHARACTER_NOT_ALLOWED, label[forbidden].toString(), start + forbidden)
        }
        position = next
        ends.addLast('}')
        val nodes = readNodes()
        ends.removeLast()
        if (text.getOrNull(position) != '}') return unclosed(start)
        position++
        return listOf(PatternNode.Group(label, nodes, "}"))
    }

    private fun unclosed(start: Int): List<PatternNode> {
        problems += FileNamePatternProblem(Kind.UNCLOSED_BRACE, text.substring(start), start)
        position = text.length
        return emptyList()
    }

    private fun readToken(
        start: Int,
        content: String,
    ): PatternNode? {
        fun problem(kind: Kind): PatternNode? {
            problems += FileNamePatternProblem(kind, "{$content}", start)
            return null
        }

        val match = TOKEN.matchEntire(content) ?: return problem(Kind.UNKNOWN_TOKEN)
        val (prefix, name, optionText, suffix) = match.destructured
        val token = Token.find(name.lowercase().replace(WORD_SEPARATOR, " ")) ?: return problem(Kind.UNKNOWN_TOKEN)
        val option = optionText.ifEmpty { null }
        if (option != null && token.option.pattern?.matches(option) != true) return problem(Kind.UNKNOWN_TOKEN)
        // It needs the name of one.
        if (token == Token.CUSTOM_FORMAT && option == null) return problem(Kind.UNKNOWN_TOKEN)
        if (kind !in token.place.kinds) return problem(Kind.TOKEN_NOT_ALLOWED)
        val forbidden = (prefix + suffix).firstOrNull { it in FORBIDDEN_CHARACTERS || it == '/' || it == '\\' || it.isISOControl() }
        if (forbidden != null) {
            problems += FileNamePatternProblem(Kind.CHARACTER_NOT_ALLOWED, forbidden.toString(), start + 1 + content.indexOf(forbidden))
            return null
        }
        return PatternNode.Value(
            token = token,
            separator = WORD_SEPARATOR.find(name)?.value?.single() ?: ' ',
            case = when {
                name.none(Char::isUpperCase) -> PatternNode.Case.LOWER
                name.none(Char::isLowerCase) -> PatternNode.Case.UPPER
                else -> PatternNode.Case.UNCHANGED
            },
            option = option,
            prefix = prefix,
            suffix = suffix,
        )
    }
}

private fun joinTexts(nodes: List<PatternNode>): List<PatternNode> {
    val joined = mutableListOf<PatternNode>()
    for (node in nodes) {
        val last = joined.lastOrNull()
        when {
            node is PatternNode.Group -> joined += node.copy(nodes = joinTexts(node.nodes))
            node is PatternNode.Text && last is PatternNode.Text -> joined[joined.lastIndex] = PatternNode.Text(last.text + node.text)
            else -> joined += node
        }
    }
    return joined
}

private fun joinEpisodeNumbers(nodes: List<PatternNode>): List<PatternNode> {
    val joined = mutableListOf<PatternNode>()
    for (node in nodes) {
        when {
            node is PatternNode.Group -> joined += node.copy(nodes = joinEpisodeNumbers(node.nodes))
            node is PatternNode.Value && node.token == Token.EPISODE -> joined += joinEpisodeNumbers(joined, node)
            else -> joined += node
        }
    }
    return joined
}

/** Takes what belongs to the [episode] from the end of the [nodes] before it. */
private fun joinEpisodeNumbers(
    nodes: MutableList<PatternNode>,
    episode: PatternNode.Value,
): PatternNode.EpisodeNumbers {
    val middle = (nodes.lastOrNull() as? PatternNode.Text)?.text.orEmpty()
    val seasonIndex = nodes.lastIndex - (if (middle.isEmpty()) 0 else 1)
    val season = (nodes.getOrNull(seasonIndex) as? PatternNode.Value)
        ?.takeIf { it.token == Token.SEASON && it.suffix.isEmpty() && episode.prefix.isEmpty() }
        ?: return PatternNode.EpisodeNumbers(seasonLetter = "", season = null, middle = "", episode)
    while (nodes.size > seasonIndex) nodes.removeAt(nodes.lastIndex)
    val before = (nodes.lastOrNull() as? PatternNode.Text)?.text.orEmpty()
    val letter = if (season.prefix.isEmpty()) SEASON_LETTER.find(before)?.value.orEmpty() else ""
    if (letter.isNotEmpty()) nodes[nodes.lastIndex] = PatternNode.Text(before.dropLast(1))
    return PatternNode.EpisodeNumbers(letter, season, middle, episode)
}
