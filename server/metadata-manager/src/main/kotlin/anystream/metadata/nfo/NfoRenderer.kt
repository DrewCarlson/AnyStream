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
package anystream.metadata.nfo

import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderCreditType

private const val DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
private const val MARK_START = "<!-- Written by AnyStream, which leaves this file alone once it is changed. sha256: "
private const val MARK_END = " -->\n"
private const val HASH_LENGTH = 64

/** The elements of ratings and their highest value. */
private val RATING_NAMES = mapOf(
    "tmdb" to ("themoviedb" to 10),
    "imdb" to ("imdb" to 10),
    "tvdb" to ("tvdb" to 10),
    "trakt" to ("trakt" to 10),
    "metacritic" to ("metacritic" to 100),
    "rottentomatoes" to ("tomatometerallcritics" to 100),
)
private val CREW_ELEMENTS = mapOf(
    "DIRECTOR" to "director",
    "WRITER" to "credits",
    "SCREENPLAY" to "credits",
    "STORY" to "credits",
    "PRODUCER" to "producer",
)

/** An NFO file that other programs can read, with several [entries] for a file with several episodes. */
fun renderNfo(entries: List<NfoEntry>): ByteArray {
    val body = entries.joinToString("") { XmlWriter().apply { entry(it) }.toString() }
    val hash = MetadataImageStore.sha256Hex(body.encodeToByteArray())
    return (DECLARATION + MARK_START + hash + MARK_END + body).encodeToByteArray()
}

/** Whether [renderNfo] made this file and nobody changed it since. */
fun isUnchangedNfo(bytes: ByteArray): Boolean {
    val start = (DECLARATION + MARK_START).encodeToByteArray()
    val bodyStart = start.size + HASH_LENGTH + MARK_END.length
    if (bytes.size < bodyStart || !bytes.copyOf(start.size).contentEquals(start)) return false
    val hash = String(bytes, start.size, HASH_LENGTH, Charsets.US_ASCII)
    return MetadataImageStore.sha256Hex(bytes.copyOfRange(bodyStart, bytes.size)) == hash
}

private class XmlWriter {
    private val text = StringBuilder()
    private var indent = ""

    fun entry(entry: NfoEntry) {
        val title = entry.title
        element(entry.kind.element) {
            element("title", title.title)
            element("originaltitle", title.originalTitle)
            element("sorttitle", title.sortTitle)
            if (entry.kind == NfoKind.SEASON) element("seasonnumber", entry.seasonNumber)
            if (entry.kind == NfoKind.EPISODE) {
                element("season", entry.seasonNumber)
                element("episode", entry.episodeNumber)
            }
            ratings(title)
            element("plot", title.overview)
            element("tagline", title.tagline)
            element("runtime", title.runtimeMinutes)
            element("mpaa", title.contentRating?.let { rating -> title.contentRatingCountry?.let { "$it:$rating" } ?: rating })
            element(if (entry.kind == NfoKind.EPISODE) "aired" else "premiered", title.releaseDate)
            element("year", title.releaseDate?.year)
            uniqueIds(entry)
            title.genres.forEach { element("genre", it) }
            title.companies.forEach { element("studio", it) }
            credits(title)
            element("trailer", title.trailerId?.let { "plugin://plugin.video.youtube/?action=play_video&videoid=$it" })
        }
    }

    private fun ratings(title: NfoTitle) {
        val ratings = title.ratings.filter { it.source in RATING_NAMES }
        if (ratings.isEmpty()) return
        element("ratings") {
            for (rating in ratings) {
                val (name, highest) = RATING_NAMES.getValue(rating.source)
                element("rating", mapOf("name" to name, "max" to "$highest")) {
                    element("value", rating.value)
                    element("votes", rating.votes)
                }
            }
        }
    }

    private fun uniqueIds(entry: NfoEntry) {
        listOf("tmdb" to entry.ids.tmdb, "imdb" to entry.ids.imdb, "tvdb" to entry.ids.tvdb)
            .filter { (_, id) -> id != null }
            .forEachIndexed { index, (type, id) ->
                val default = if (index == 0) mapOf("default" to "true") else emptyMap()
                element("uniqueid", id, mapOf("type" to type) + default)
            }
    }

    private fun credits(title: NfoTitle) {
        title.credits
            .filter { it.type == ProviderCreditType.CREW }
            .mapNotNull { credit -> CREW_ELEMENTS[credit.job]?.let { it to credit.personName } }
            .distinct()
            .forEach { (job, name) -> element(job, name) }
        title.credits.filter { it.type == ProviderCreditType.CAST }.forEach { credit ->
            element("actor") {
                element("name", credit.personName)
                element("role", credit.character)
                element("order", credit.order)
            }
        }
    }

    private fun element(
        name: String,
        attributes: Map<String, String> = emptyMap(),
        content: () -> Unit,
    ) {
        text.append(indent).append(open(name, attributes)).append('\n')
        val outer = indent
        indent += "  "
        content()
        indent = outer
        text.append(indent).append("</$name>\n")
    }

    /** Nothing when the [value] is null or empty. */
    private fun element(
        name: String,
        value: Any?,
        attributes: Map<String, String> = emptyMap(),
    ) {
        val content = value?.toString().orEmpty()
        if (content.isBlank()) return
        text
            .append(indent)
            .append(open(name, attributes))
            .append(escape(content))
            .append("</$name>\n")
    }

    private fun open(
        name: String,
        attributes: Map<String, String>,
    ): String = attributes.entries.joinToString("", "<$name", ">") { (key, value) -> " $key=\"${escape(value)}\"" }

    private fun escape(value: String): String =
        value
            .replace(INVALID_CHARACTER, "")
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("\r", "&#13;")

    override fun toString(): String = text.toString()
}
