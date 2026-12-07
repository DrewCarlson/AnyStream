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

import anystream.db.findMinimumAge
import anystream.metadata.core.ContentRating
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderRating
import anystream.models.CreditJob
import anystream.models.api.MediaField
import kotlinx.datetime.LocalDate
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Larger files are not NFO files. */
const val MAX_NFO_BYTES = 1024 * 1024

/** The first films were made in the 1880s, files without a date often have the year 1. */
private const val FIRST_YEAR = 1870
private const val MAX_NAMES = 100
private const val MAX_CREDITS = 500
private const val MAX_NAME_LENGTH = 200
private const val MAX_RUNTIME_MINUTES = 6_000

private val ROOT = Regex("<(${NfoKind.entries.joinToString("|") { it.element }})(?:\\s[^<>]*)?>")
private val DECLARED_ENCODING = Regex("""^\s*<\?xml[^>]*encoding=["']([\w.-]+)["']""")
private val UTF_16_MARKS = setOf("\u00FF\u00FE", "\u00FE\u00FF")
private val WHITESPACE = Regex("\\s+")

/** What XML can't contain, which some programs write anyway. */
internal val INVALID_CHARACTER = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uFFFE\\uFFFF]")
private val BARE_AMPERSAND = Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9A-Fa-f]+);)")

private val TMDB_LINK = Regex("""themoviedb\.org/(movie|tv)/(\d{1,9})""")
private val IMDB_LINK = Regex("""imdb\.com/title/(tt\d{5,10})""")
private val IMDB_ID = Regex("tt\\d{5,10}")
private val YOUTUBE_LINK = Regex("""(?:videoid=|video_id=|[?&]v=|youtu\.be/|/embed/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""")
private val NAME_SEPARATOR = Regex(" / |\\|")
private val GENRE_SEPARATOR = Regex(" / |[|,]")
private val MINUTES = Regex("(\\d{1,5})(?: ?min.*)?", RegexOption.IGNORE_CASE)

private val RATING_WITH_COUNTRY = Regex("([A-Za-z]{2,3}):\\s*(.+)")

/** Like "DE-16", but not "PG-13". */
private val RATING_BEHIND_COUNTRY = Regex("(?!NC-|PG-|TV-)([A-Z]{2})-(.+)")
private val RATING_TEXT = Regex("^Rated\\s+|\\s+for\\s.*$", RegexOption.IGNORE_CASE)
private val COUNTRY_CODES = mapOf("USA" to "US", "UK" to "GB")

private val CREW_JOBS = listOf(
    "director" to CreditJob.DIRECTOR,
    "credits" to CreditJob.WRITER,
    "writer" to CreditJob.WRITER,
    "producer" to CreditJob.PRODUCER,
)

/** By what NFO files call them. All others have a scale or meaning of their own. */
private val RATING_SOURCES = mapOf(
    "tmdb" to "tmdb",
    "themoviedb" to "tmdb",
    "imdb" to "imdb",
    "tvdb" to "tvdb",
    "thetvdb" to "tvdb",
    "trakt" to "trakt",
    "metacritic" to "metacritic",
    "rottentomatoes" to "rottentomatoes",
    "tomatometerallcritics" to "rottentomatoes",
)

/**
 * Reads the NFO files that Kodi, Jellyfin, Emby and similar programs write. They are found next to downloaded files as well,
 * so nothing that they refer to is loaded.
 *
 * @return null when there is nothing in it that can be used.
 */
fun parseNfo(bytes: ByteArray): Nfo? {
    if (bytes.size > MAX_NFO_BYTES) return null
    val text = decode(bytes)
    val root = ROOT.find(text)
    val kind = root?.let { match -> NfoKind.entries.first { it.element == match.groupValues[1] } }
    // Only the elements are parsed, a DTD in front of them never is.
    val entries = if (kind != null) splitElements(text, kind).mapNotNull(::parseElement).map { it.toEntry(kind) } else emptyList()
    // A link is on its own or behind the elements. One inside of them can lead to another title.
    val links = findLinks(if (kind == null) text else text.substringAfterLast("</${kind.element}>", ""))
    return if (entries.isEmpty() && links.isEmpty()) null else Nfo(entries, links)
}

private fun decode(bytes: ByteArray): String {
    if (String(bytes, 0, minOf(bytes.size, 2), Charsets.ISO_8859_1) in UTF_16_MARKS) return String(bytes, Charsets.UTF_16)
    // The declaration is often wrong, but other encodings are hardly ever valid UTF-8.
    val text = try {
        Charsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        val declared = DECLARED_ENCODING.find(String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1))?.groupValues?.get(1)
        val charset = declared
            ?.takeUnless { it.startsWith("utf", ignoreCase = true) }
            ?.let { runCatching { Charset.forName(it) }.getOrNull() }
        String(bytes, charset ?: Charsets.ISO_8859_1)
    }
    return text.removePrefix("\uFEFF")
}

/** The elements of the first [kind], a file with several episodes has one behind the other. */
private fun splitElements(
    text: String,
    kind: NfoKind,
): List<String> {
    val closing = "</${kind.element}>"
    return buildList {
        var start = ROOT.find(text)
        while (start != null && size < MAX_NAMES) {
            val end = text.indexOf(closing, start.range.last).takeIf { it >= 0 } ?: break
            if (start.groupValues[1] == kind.element) add(text.substring(start.range.first, end + closing.length))
            start = ROOT.find(text, end + closing.length)
        }
    }
}

private fun parseElement(text: String): Element? =
    parseXml(text) ?: parseXml(text.replace(INVALID_CHARACTER, "").replace(BARE_AMPERSAND, "&amp;"))

private fun parseXml(text: String): Element? {
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }
    return try {
        // The default one prints errors.
        val builder = factory.newDocumentBuilder().apply { setErrorHandler(DefaultHandler()) }
        builder.parse(InputSource(StringReader(text))).documentElement
    } catch (_: SAXException) {
        null
    }
}

private fun findLinks(text: String): Map<NfoKind, ExternalIds> {
    val imdb = IMDB_LINK.find(text)?.groupValues?.get(1)
    val tmdb = TMDB_LINK.find(text)
    return mapOf("movie" to NfoKind.MOVIE, "tv" to NfoKind.SHOW)
        .map { (path, kind) ->
            val tmdbId = tmdb?.destructured?.let { (type, id) -> id.toInt().takeIf { type == path } }
            kind to ExternalIds(tmdb = tmdbId, imdb = imdb)
        }.filterNot { (_, ids) -> ids.isEmpty }
        .toMap()
}

private fun Element.toEntry(kind: NfoKind): NfoEntry {
    val rating = parseContentRating(texts("mpaa") + texts("certification"))
    val date = texts("premiered", "aired", "releasedate").firstNotNullOfOrNull(::parseDate)
    val title = NfoTitle(
        title = field("title", MediaField.TITLE),
        originalTitle = field("originaltitle", MediaField.ORIGINAL_TITLE),
        sortTitle = field("sorttitle", MediaField.SORT_TITLE),
        tagline = field("tagline", MediaField.TAGLINE),
        overview = (texts("plot") + texts("outline")).firstOrNull()?.take(MediaField.OVERVIEW.maxLength),
        releaseDate = date,
        contentRating = rating?.rating,
        contentRatingCountry = rating?.country,
        runtimeMinutes = texts("runtime").firstNotNullOfOrNull { text ->
            MINUTES
                .matchEntire(singleLine(text))
                ?.groupValues
                ?.get(1)
                ?.toInt()
                ?.takeIf { it in 1..MAX_RUNTIME_MINUTES }
        },
        trailerId = texts("trailer").firstNotNullOfOrNull { YOUTUBE_LINK.find(it)?.groupValues?.get(1) },
        genres = names("genre", GENRE_SEPARATOR),
        companies = names("studio"),
        credits = findCredits(),
        ratings = findRatings(),
    )
    return NfoEntry(
        kind = kind,
        title = title,
        ids = findIds(),
        year = date?.year ?: texts("year").firstNotNullOfOrNull { it.toIntOrNull()?.takeIf { year -> year in FIRST_YEAR..9999 } },
        seasonNumber = number(if (kind == NfoKind.SEASON) "seasonnumber" else "season"),
        episodeNumber = number("episode"),
    )
}

private fun Element.findCredits(): List<ProviderCredit> {
    val cast = elements("actor").mapNotNull { actor ->
        val name = actor.texts("name").firstOrNull()?.let(::personName) ?: return@mapNotNull null
        ProviderCredit(
            personName = name,
            type = ProviderCreditType.CAST,
            character = actor
                .texts("role")
                .firstOrNull()
                ?.let(::singleLine)
                ?.take(MAX_NAME_LENGTH)
                .orEmpty(),
            order = actor.number("order") ?: actor.number("sortorder"),
        )
    }
    val crew = CREW_JOBS
        .flatMap { (element, job) -> names(element).map { it to job } }
        .distinct()
        .map { (name, job) -> ProviderCredit(personName = name, type = ProviderCreditType.CREW, job = job.name) }
    return cast.take(MAX_CREDITS) + crew.take(MAX_CREDITS)
}

private fun personName(text: String): String? = singleLine(text).takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }

private fun Element.findRatings(): List<ProviderRating> =
    elements("ratings")
        .flatMap { it.elements("rating") }
        .mapNotNull { rating ->
            val source = RATING_SOURCES[rating.getAttribute("name").lowercase()] ?: return@mapNotNull null
            val value = rating.texts("value").firstOrNull()?.toNumber() ?: return@mapNotNull null
            val highest = rating.getAttribute("max").toNumber()?.takeIf { it > 0 } ?: 10.0
            val scale = if (source == "metacritic" || source == "rottentomatoes") 100 else 10
            val scaled = value * scale / highest
            if (scaled <= 0 || scaled > scale) return@mapNotNull null
            val votes = rating
                .texts("votes")
                .firstOrNull()
                ?.filter(Char::isDigit)
                ?.toIntOrNull()
            ProviderRating(source, scaled, votes?.takeIf { it > 0 })
        }.distinctBy { it.source }

private fun Element.findIds(): ExternalIds {
    val ids = elements("uniqueid").associate { it.getAttribute("type").lowercase() to it.text }

    fun number(
        type: String,
        element: String,
    ): Int? = listOfNotNull(ids[type], texts(element).firstOrNull()).firstNotNullOfOrNull { id -> id.toIntOrNull()?.takeIf { it > 0 } }
    return ExternalIds(
        tmdb = number("tmdb", "tmdbid"),
        // What a number in "id" stands for depends on the program that wrote it.
        imdb = (listOfNotNull(ids["imdb"]) + texts("imdbid", "imdb_id", "id")).firstOrNull(IMDB_ID::matches),
        tvdb = number("tvdb", "tvdbid"),
    )
}

/**
 * Prefers the rating of the US, which is also the one of the provider. One without a known age is left out, it would show
 * the title to users who are too young for the rating of the provider.
 */
private fun parseContentRating(texts: List<String>): ContentRating? {
    val ratings = texts.flatMap { it.split(" / ") }.mapNotNull { text ->
        val rating = singleLine(text).replace(RATING_TEXT, "")
        val match = RATING_WITH_COUNTRY.matchEntire(rating) ?: RATING_BEHIND_COUNTRY.matchEntire(rating)
        val country = match?.groupValues?.get(1)?.uppercase()
        val name = match?.groupValues?.get(2)?.replace(RATING_TEXT, "") ?: rating
        val code = country?.let { COUNTRY_CODES[it] ?: it }
        ContentRating(name, code).takeIf { name.length <= MediaField.CONTENT_RATING.maxLength && findMinimumAge(name, code) != null }
    }
    return ratings.firstOrNull { it.country == "US" } ?: ratings.firstOrNull()
}

private fun parseDate(text: String): LocalDate? =
    runCatching { LocalDate.parse(text.take(10)) }.getOrNull()?.takeIf { it.year in FIRST_YEAR..9999 }

private fun String.toNumber(): Double? = trim().replace(',', '.').toDoubleOrNull()?.takeIf(Double::isFinite)

private fun singleLine(text: String): String = text.replace(WHITESPACE, " ").trim()

private fun Element.field(
    name: String,
    field: MediaField,
): String? = texts(name).firstOrNull()?.let(::singleLine)?.take(field.maxLength)

private fun Element.number(name: String): Int? = texts(name).firstNotNullOfOrNull { text -> text.toIntOrNull()?.takeIf { it >= 0 } }

/** All names in the elements called [element], which can have several. */
private fun Element.names(
    element: String,
    separator: Regex = NAME_SEPARATOR,
): List<String> =
    texts(element)
        .flatMap { singleLine(it).split(separator) }
        .map(String::trim)
        .filter { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }
        .distinct()
        .take(MAX_NAMES)

private fun Element.elements(name: String): List<Element> =
    children().filterIsInstance<Element>().filter { it.tagName.equals(name, ignoreCase = true) }.toList()

private fun Element.texts(vararg names: String): List<String> =
    names.flatMap { name -> elements(name).map { it.text }.filter(String::isNotEmpty) }

/** Only its own, not the one of the elements in it. */
private val Element.text: String
    get() = children()
        .filter { it.nodeType == Node.TEXT_NODE || it.nodeType == Node.CDATA_SECTION_NODE }
        .joinToString("") { it.nodeValue }
        .trim()

private fun Node.children(): Sequence<Node> = generateSequence(firstChild) { it.nextSibling }
