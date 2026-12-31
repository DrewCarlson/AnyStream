/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.books

import anystream.models.api.BookContentsEntry
import anystream.models.api.ReaderStyle
import anystream.models.normalizeLanguage
import java.net.URLDecoder
import java.nio.charset.Charset

private const val CONTAINER = "META-INF/container.xml"
private const val MAX_CHAPTERS = 5_000
private const val MAX_CONTENTS = 5_000

/** Fonts that are only made unusable outside of the book, everything else is protected against copies. */
private val FONT_ALGORITHMS = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")
private val CHAPTER_TYPES = setOf("application/xhtml+xml", "text/html", "text/x-oeb1-document")
private val SCHEME = Regex("[a-zA-Z][a-zA-Z0-9+.-]*:.*")

/** The only files that readers get, by their extension. */
private val RESOURCE_TYPES = mapOf(
    "css" to "text/css",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "png" to "image/png",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "svg" to "image/svg+xml",
    "ttf" to "font/ttf",
    "otf" to "font/otf",
    "woff" to "font/woff",
    "woff2" to "font/woff2",
)

private val EMPTY_ELEMENT = Regex(
    "<(?!(?:area|base|br|col|embed|hr|img|input|link|meta|param|source|track|wbr)[\\s/])([a-zA-Z][\\w:.-]*+)([^<>]*)/>",
    RegexOption.IGNORE_CASE,
)
private val XML_DECLARATION = Regex("^\\s*<\\?xml[^>]*\\?>")
private val ENCODING = Regex("(?:encoding|charset)\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)

/** A file of an EPUB, or a page of a comic. */
class BookResource(
    val bytes: ByteArray,
    val contentType: String,
)

/** The paths of the chapters in the order to read them, and the table of contents. */
class EpubContents(
    val chapters: List<String>,
    val entries: List<BookContentsEntry>,
)

internal class EpubFile(
    private val archive: BookArchive,
) {
    private class Item(
        val id: String,
        val path: String,
        val type: String,
        val properties: List<String>,
    )

    private val packagePath: String = archive
        .read(CONTAINER, MAX_METADATA_BYTES)
        ?.let(::readXml)
        ?.all("rootfile")
        ?.firstNotNullOfOrNull { file -> file["full-path"]?.let { resolve("", it) } }
        ?: throw BookException("The file isn't a valid EPUB")

    private val root: XmlElement = archive
        .read(packagePath, MAX_METADATA_BYTES)
        ?.let(::readXml)
        ?: throw BookException("Couldn't read the metadata of the EPUB")

    private val items: List<Item> = root.child("manifest")?.children("item").orEmpty().mapNotNull { item ->
        val path = item["href"]?.let { resolveLink(packagePath, it) } ?: return@mapNotNull null
        Item(item["id"].orEmpty(), path, item["media-type"].orEmpty().lowercase(), item["properties"].orEmpty().split(' '))
    }

    private val spine = root.child("spine")

    private val chapterPaths: List<String> = run {
        val byId = items.associateBy(Item::id)
        val references = spine?.children("itemref").orEmpty()
        // Notes and answers are only reached by links, unless there is nothing else.
        val shown = references.filter { it["linear"] != "no" }.ifEmpty { references }
        shown
            .mapNotNull { byId[it["idref"]] }
            .filter { it.type in CHAPTER_TYPES }
            .map(Item::path)
            .filter { it in archive.names }
            .distinct()
    }

    val isReadable: Boolean get() = chapterPaths.isNotEmpty() && chapterPaths.size <= MAX_CHAPTERS

    val chapterCount: Int get() = chapterPaths.size

    /** Whether it was bought in a shop that only lets its own programs read it. */
    val isProtected: Boolean
        get() = archive.read("META-INF/encryption.xml", MAX_METADATA_BYTES)?.let { bytes ->
            val encryption = readXml(bytes) ?: return@let true
            encryption.all("EncryptedData").any { data -> data.child("EncryptionMethod")?.get("Algorithm") !in FONT_ALGORITHMS }
        } ?: false

    fun readTags(): BookTags {
        val metadata = root.child("metadata")?.let { it.child("dc-metadata") ?: it }
        val metas = root
            .child("metadata")
            ?.all("meta")
            ?.toList()
            .orEmpty()
        val refinements = metas.groupBy { it["refines"] }

        fun named(name: String) = metas.find { it["name"] == name }?.get("content")

        fun refining(
            id: String?,
            property: String,
        ) = id?.let { refinements["#$it"] }?.find { it["property"] == property }?.text

        val authors = metadata?.children("creator").orEmpty().filter { creator ->
            (creator["role"] ?: refining(creator["id"], "role") ?: "aut") == "aut"
        }
        val collection = metas.find { meta ->
            meta["property"] == "belongs-to-collection" && refining(meta["id"], "collection-type") != "set"
        }
        val series = named("calibre:series") ?: collection?.text
        val number = named("calibre:series_index") ?: refining(collection?.get("id"), "group-position")
        val dates = metadata?.children("date").orEmpty()
        val date = dates.find { it["event"] == "publication" } ?: dates.firstOrNull { it["event"] == null }
        return BookTags(
            title = metadata?.child("title")?.text,
            author = authors
                .mapNotNull(XmlElement::text)
                .distinct()
                .joinToString(", ")
                .ifEmpty { null },
            series = series,
            number = number?.takeIf { series != null }?.let(::normalizeNumber),
            // Files without a date often have 0101.
            year = date
                ?.text
                ?.take(4)
                ?.toIntOrNull()
                ?.takeIf { it in YEARS },
            genres = metadata
                ?.children("subject")
                .orEmpty()
                .mapNotNull(XmlElement::text)
                .distinct()
                .take(MAX_GENRES),
            description = metadata?.child("description")?.text?.let(::withoutMarkup),
            isRightToLeft = spine?.get("page-progression-direction") == "rtl",
            isbn = metadata?.children("identifier").orEmpty().firstNotNullOfOrNull { it.text?.let(::parseIsbn) },
            publisher = metadata?.child("publisher")?.text,
            language = metadata?.child("language")?.text?.let(::normalizeLanguage),
        )
    }

    fun readCover(): ByteArray? {
        val coverId = root
            .child("metadata")
            ?.all("meta")
            ?.find { it["name"] == "cover" }
            ?.get("content")
        val pictures = items.filter { it.type.startsWith("image/") }
        val item = pictures.find { "cover-image" in it.properties }
            ?: pictures.find { coverId != null && (it.id == coverId || it.path.endsWith(coverId)) }
            ?: pictures.find { "cover" in it.id.lowercase() || "cover" in it.path.substringAfterLast('/').lowercase() }
        return item?.let { archive.read(it.path) }
    }

    fun readContents(): EpubContents {
        val entries = readNavigation().ifEmpty(::readOldNavigation)
        val chapters = chapterPaths.withIndex().associate { (index, path) -> path to index }
        return EpubContents(
            chapters = chapterPaths,
            entries = entries.take(MAX_CONTENTS).mapNotNull { (title, path, anchor, level) ->
                BookContentsEntry(title, chapters[path] ?: return@mapNotNull null, anchor, level)
            },
        )
    }

    private data class Entry(
        val title: String,
        val path: String,
        val anchor: String?,
        val level: Int,
    )

    private fun readNavigation(): List<Entry> {
        val item = items.find { "nav" in it.properties } ?: return emptyList()
        val navigations = archive
            .read(item.path, MAX_METADATA_BYTES)
            ?.let(::readXml)
            ?.all("nav")
            ?.toList()
            .orEmpty()
        val contents = navigations.find { it["type"] == "toc" } ?: navigations.firstOrNull() ?: return emptyList()
        val entries = mutableListOf<Entry>()

        fun add(
            list: XmlElement,
            level: Int,
        ) {
            list.children("li").forEach { line ->
                line.child("a")?.let { link -> entry(link.text, link["href"], item.path, level) }?.let(entries::add)
                line.child("ol")?.let { add(it, level + 1) }
            }
        }
        contents.child("ol")?.let { add(it, 0) }
        return entries
    }

    /** Of EPUB 2, which newer books often still have as well. */
    private fun readOldNavigation(): List<Entry> {
        val item = items.find { it.id == spine?.get("toc") } ?: items.find { it.type == "application/x-dtbncx+xml" } ?: return emptyList()
        val map = archive.read(item.path, MAX_METADATA_BYTES)?.let(::readXml)?.child("navMap") ?: return emptyList()
        val entries = mutableListOf<Entry>()

        fun add(
            parent: XmlElement,
            level: Int,
        ) {
            parent.children("navPoint").forEach { point ->
                val title = point.child("navLabel")?.text
                entry(title, point.child("content")?.get("src"), item.path, level)?.let(entries::add)
                add(point, level + 1)
            }
        }
        add(map, 0)
        return entries
    }

    private fun entry(
        title: String?,
        link: String?,
        from: String,
        level: Int,
    ): Entry? {
        val path = link?.let { resolveLink(from, it) } ?: return null
        return Entry(title ?: return null, path, link.substringAfter('#', "").let(::decode).ifEmpty { null }, level)
    }

    /** Null for files that don't exist or that a reader has no use for, such as scripts. */
    fun readResource(
        path: String,
        style: ReaderStyle? = null,
    ): BookResource? {
        val type = RESOURCE_TYPES[path.substringAfterLast('.', "").lowercase()]
        val isChapter = items.any { it.path == path && it.type in CHAPTER_TYPES }
        return when {
            isChapter -> archive.read(path, MAX_METADATA_BYTES)?.let(::toChapter)?.let { if (style == null) it else it.withStyle(style) }
            type != null -> archive.read(path)?.let { BookResource(it, type) }
            else -> null
        }
    }
}

private const val MAX_GENRES = 10
private const val XHTML = "http://www.w3.org/1999/xhtml"

/** Browsers show nothing of a chapter with an error in its XML, and only its code without the namespace. HTML forgives both. */
internal fun toChapter(bytes: ByteArray): BookResource {
    if (readXml(bytes)?.run { name == "html" && namespace == XHTML } == true) return BookResource(bytes, "application/xhtml+xml")
    val start = bytes.decodeToString(0, minOf(bytes.size, 1_024))
    val charset = ENCODING.find(start)?.let { runCatching { Charset.forName(it.groupValues[1]) }.getOrNull() } ?: Charsets.UTF_8
    val html = String(bytes, charset)
        .removePrefix("\uFEFF")
        .replace(XML_DECLARATION, "")
        // The rest of the chapter would be inside of an empty title otherwise.
        .replace(EMPTY_ELEMENT, "<$1$2></$1>")
    return BookResource(html.encodeToByteArray(), "text/html; charset=utf-8")
}

private val HEAD_END = Regex("</(?:head|body)\\s*>", RegexOption.IGNORE_CASE)
private val VIEWPORT = Regex("<meta\\s[^<>]*viewport", RegexOption.IGNORE_CASE)
private val LINK_TARGET = Regex("(<a(?:rea)?\\s[^<>]*?)\\starget\\s*=\\s*(?:\"[^\"]*\"|'[^']*')", RegexOption.IGNORE_CASE)

/** For the web views of apps, which can't change a chapter themselves without running scripts. */
internal fun BookResource.withStyle(style: ReaderStyle): BookResource {
    // Keeps all bytes. What is looked for and added is the same in every common encoding.
    val text = String(bytes, Charsets.ISO_8859_1)
    val end = HEAD_END.find(text)?.range?.first ?: return this
    val viewport = when {
        // The view would become so small that all pages next to each other fit. It uses the last one.
        style.hasTwoPages -> "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, minimum-scale=1\"/>"

        VIEWPORT.containsMatchIn(text) -> ""

        // Phones show a page without it as small as on a desktop.
        else -> "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>"
    }
    // The policy of the chapters doesn't let a link open a new window.
    val styled = text.take(end) + "$viewport<style>${style.css}</style>" + text.drop(end).replace(LINK_TARGET, "$1")
    return BookResource(styled.toByteArray(Charsets.ISO_8859_1), contentType)
}

/** The path in the archive that a link in the file [from] refers to, null for other addresses. */
internal fun resolveLink(
    from: String,
    link: String,
): String? {
    if (SCHEME.matches(link)) return null
    val path = decode(link.substringBefore('#').substringBefore('?'))
    return if (path.isEmpty()) from else resolve(from.substringBeforeLast('/', ""), path)
}

/** Unlike in a form, a plus stands for itself. */
private fun decode(text: String): String =
    try {
        URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        text
    }

private val TAG = Regex("<[^<>]+>")

/** Descriptions of shops contain HTML as text. */
private fun withoutMarkup(text: String): String? =
    text
        .replace(TAG, " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace(WHITESPACE, " ")
        .trim()
        .ifEmpty { null }
