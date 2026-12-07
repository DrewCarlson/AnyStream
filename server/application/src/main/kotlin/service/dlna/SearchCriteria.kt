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
package anystream.service.dlna

import anystream.db.tables.references.METADATA
import anystream.models.MediaType
import org.jooq.Condition
import org.jooq.impl.DSL.falseCondition
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.not
import org.jooq.impl.DSL.trueCondition

internal const val SEARCH_CAPABILITIES = "dc:title,upnp:class"

internal const val FOLDER_CLASS = "object.container.storageFolder"
internal const val EPISODE_CLASS = "object.item.videoItem"
internal const val MOVIE_CLASS = "$EPISODE_CLASS.movie"

private val CLASSES = mapOf(
    MediaType.MOVIE to MOVIE_CLASS,
    MediaType.TV_EPISODE to EPISODE_CLASS,
    MediaType.TV_SHOW to FOLDER_CLASS,
)

private const val MAX_LENGTH = 1000
private val TOKEN = Regex("""\s*("(?:[^"\\]|\\.)*"|[()]|[<>!]?=|[<>]|[^\s()"<>!=]+)\s*""")

/**
 * What a TV searches for, like `upnp:class derivedfrom "object.item.videoItem" and dc:title contains "alien"`,
 * as a condition for [METADATA].
 *
 * @throws UpnpException when it can't be read.
 */
internal fun parseSearchCriteria(text: String): Condition {
    if (text.length > MAX_LENGTH) throw UpnpException.invalidSearch()
    if (text.isBlank() || text.trim() == "*") return noCondition()
    val tokens = mutableListOf<String>()
    var end = 0
    while (end < text.length) {
        val token = TOKEN.matchAt(text, end) ?: throw UpnpException.invalidSearch()
        tokens += token.groupValues[1]
        end = token.range.last + 1
    }
    return SearchParser(tokens).parse()
}

private class SearchParser(
    private val tokens: List<String>,
) {
    private var position = 0

    fun parse(): Condition = parseOr().also { if (position < tokens.size) throw UpnpException.invalidSearch() }

    private fun next(): String = tokens.getOrNull(position++) ?: throw UpnpException.invalidSearch()

    private fun skip(word: String): Boolean {
        val isNext = tokens.getOrNull(position).equals(word, ignoreCase = true)
        if (isNext) position++
        return isNext
    }

    private fun parseOr(): Condition {
        var condition = parseAnd()
        while (skip("or")) condition = condition.or(parseAnd())
        return condition
    }

    private fun parseAnd(): Condition {
        var condition = parseComparison()
        while (skip("and")) condition = condition.and(parseComparison())
        return condition
    }

    private fun parseComparison(): Condition {
        if (skip("(")) return parseOr().also { if (!skip(")")) throw UpnpException.invalidSearch() }
        val property = next()
        val operator = next().lowercase()
        if (operator == "exists") {
            val isWanted = next().toBooleanStrictOrNull() ?: throw UpnpException.invalidSearch()
            val isKnown = property == "dc:title" || property == "upnp:class"
            return if (isKnown == isWanted) trueCondition() else falseCondition()
        }
        val quoted = next()
        if (!quoted.startsWith('"')) throw UpnpException.invalidSearch()
        val value = quoted.removeSurrounding("\"").replace(Regex("""\\(.)"""), "$1")
        return when (property) {
            "dc:title" -> compareTitle(operator, value)

            "upnp:class" -> compareClass(operator, value)

            // Nothing has other properties that could match.
            else -> falseCondition()
        }
    }

    private fun compareTitle(
        operator: String,
        value: String,
    ): Condition =
        when (operator) {
            "=" -> METADATA.TITLE.equalIgnoreCase(value)
            "!=" -> METADATA.TITLE.notEqualIgnoreCase(value)
            "contains" -> METADATA.TITLE.containsIgnoreCase(value)
            "doesnotcontain" -> not(METADATA.TITLE.containsIgnoreCase(value))
            else -> throw UpnpException.invalidSearch()
        }

    private fun compareClass(
        operator: String,
        value: String,
    ): Condition {
        val types = CLASSES.filterValues { name ->
            when (operator) {
                "=" -> name == value
                "!=" -> name != value
                "contains" -> value in name
                "doesnotcontain" -> value !in name
                "derivedfrom" -> name == value || name.startsWith("$value.")
                else -> throw UpnpException.invalidSearch()
            }
        }
        return METADATA.MEDIA_TYPE.`in`(types.keys)
    }
}
