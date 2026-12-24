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
package anystream.service.podcast

import anystream.books.XmlElement
import anystream.books.readXml
import anystream.db.MAX_PODCAST_EPISODES
import anystream.db.PodcastChapter
import anystream.db.PodcastFeed
import anystream.db.PodcastFeedEpisode
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"
private const val SIMPLE_CHAPTERS = "http://podlove.org/simple-chapters"

private const val MAX_TITLE_LENGTH = 500
private const val MAX_TEXT_LENGTH = 20_000
private const val MAX_URL_LENGTH = 4000
private const val MAX_CHAPTERS = 500

private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)
private val LINE_END = Regex("</(p|div|li|h[1-6]|ul|ol|tr)>|<br\\s*/?>", RegexOption.IGNORE_CASE)
private val MEDIA_TYPE = Regex("(audio|video)/[a-z0-9.+-]+")

// Without another "<", as looking for the end from each one would take forever.
private val TAG = Regex("<[^<>]*>")
private val ENTITY = Regex("&(#[xX]?[0-9a-fA-F]{1,6}|[a-zA-Z]{2,6});")
private val EMPTY_LINES = Regex("\\s*\\n\\s*\\n\\s*")
private val ENTITIES = mapOf(
    "amp" to "&",
    "lt" to "<",
    "gt" to ">",
    "quot" to "\"",
    "apos" to "'",
    "nbsp" to " ",
    "ndash" to "–",
    "mdash" to "—",
    "hellip" to "…",
    "lsquo" to "‘",
    "rsquo" to "’",
    "ldquo" to "“",
    "rdquo" to "”",
)

/** Players don't know all the names that are used. */
private val MIME_TYPES = mapOf(
    "audio/mp3" to "audio/mpeg",
    "audio/x-mp3" to "audio/mpeg",
    "audio/x-mpeg" to "audio/mpeg",
    "audio/m4a" to "audio/mp4",
    "audio/x-m4a" to "audio/mp4",
    "audio/x-m4b" to "audio/mp4",
    "video/x-m4v" to "video/mp4",
)
private val EXTENSIONS = mapOf(
    "mp3" to "audio/mpeg",
    "m4a" to "audio/mp4",
    "m4b" to "audio/mp4",
    "aac" to "audio/aac",
    "ogg" to "audio/ogg",
    "opus" to "audio/ogg",
    "mp4" to "video/mp4",
    "m4v" to "video/mp4",
)

/** Zones that dates in e-mails can have, in hours. */
private val ZONES = mapOf("EST" to -5, "EDT" to -4, "CST" to -6, "CDT" to -5, "MST" to -7, "MDT" to -6, "PST" to -8, "PDT" to -7)
private val DATE = DateTimeFormatterBuilder()
    .parseCaseInsensitive()
    .appendPattern("d MMM yyyy H:mm[:ss]")
    .toFormatter(Locale.ENGLISH)

private val lenientJson = Json { ignoreUnknownKeys = true }

@Serializable
private class ChaptersFile(
    val chapters: List<Chapter> = emptyList(),
) {
    @Serializable
    class Chapter(
        val startTime: Double,
        val title: String? = null,
        /** False for chapters that only change the picture. */
        val toc: Boolean = true,
    )
}

/** Reads RSS 2.0 with the additions that podcasts have. Null when it is something else. */
internal fun readPodcastFeed(bytes: ByteArray): PodcastFeed? {
    val root = readXml(bytes)?.takeIf { it.name == "rss" } ?: return null
    val channel = root.child("channel") ?: return null
    val title = channel.own("title")?.toTitle() ?: return null
    return PodcastFeed(
        title = title,
        author = channel.itunes("author")?.text?.toTitle(),
        description = (channel.own("description") ?: channel.itunes("summary")?.text)?.toPlainText(),
        siteUrl = channel.own("link")?.toWebAddress(),
        imageUrl = (channel.itunes("image")?.get("href") ?: channel.ownElement("image")?.own("url"))?.toWebAddress(),
        isExplicit = channel.isExplicit(),
        episodes = channel
            .children("item")
            .mapNotNull(XmlElement::toEpisode)
            .distinctBy(PodcastFeedEpisode::guid)
            .sortedByDescending(PodcastFeedEpisode::publishedAt)
            .take(MAX_PODCAST_EPISODES),
    )
}

/** Null when it isn't a file with chapters. */
internal fun readChaptersFile(bytes: ByteArray): List<PodcastChapter>? =
    try {
        lenientJson
            .decodeFromString<ChaptersFile>(bytes.decodeToString())
            .chapters
            .filter { it.toc && it.startTime.isFinite() && it.startTime >= 0 }
            .map { PodcastChapter(it.title?.toTitle(), (it.startTime * 1000).roundToLong()) }
            .toChapters()
    } catch (_: SerializationException) {
        null
    }

/** Null without audio. */
private fun XmlElement.toEpisode(): PodcastFeedEpisode? {
    val enclosure = ownElement("enclosure") ?: return null
    val url = enclosure["url"]?.toWebAddress() ?: return null
    val mimeType = findMimeType(enclosure["type"], url) ?: return null
    val texts = listOfNotNull(child("encoded")?.text, own("description"), itunes("summary")?.text)
    return PodcastFeedEpisode(
        guid = (own("guid") ?: url).take(MAX_URL_LENGTH),
        title = (own("title") ?: itunes("title")?.text)?.toTitle() ?: "Episode",
        audioUrl = url,
        mimeType = mimeType,
        publishedAt = own("pubDate")?.let(::parseFeedDate),
        description = texts.firstNotNullOfOrNull { it.toPlainText() },
        sizeBytes = enclosure["length"]?.toLongOrNull()?.takeIf { it > 0 },
        duration = itunes("duration")?.text?.let(::parseFeedTime)?.takeIf { it.isPositive() },
        isExplicit = isExplicit(),
        chapters = children("chapters")
            .firstOrNull { it.namespace.isSimpleChapters }
            ?.children("chapter")
            .orEmpty()
            .mapNotNull { chapter ->
                val start = chapter["start"]?.let(::parseFeedTime) ?: return@mapNotNull null
                PodcastChapter(chapter["title"]?.toTitle(), start.inWholeMilliseconds)
            }.toChapters(),
        chaptersUrl = children("chapters").firstNotNullOfOrNull { it["url"]?.toWebAddress() },
    )
}

/** Without a namespace, others have elements with the same names. */
private fun XmlElement.ownElement(name: String): XmlElement? = children(name).firstOrNull { it.namespace.isNullOrEmpty() }

private fun XmlElement.own(name: String): String? = ownElement(name)?.text

private fun XmlElement.itunes(name: String): XmlElement? = children(name).firstOrNull { it.namespace.equals(ITUNES, ignoreCase = true) }

private val String?.isSimpleChapters: Boolean get() = this?.startsWith(SIMPLE_CHAPTERS) == true

private fun XmlElement.isExplicit(): Boolean = itunes("explicit")?.text?.lowercase() in setOf("yes", "true", "explicit")

private fun List<PodcastChapter>.toChapters(): List<PodcastChapter> =
    distinctBy(PodcastChapter::startMs).sortedBy(PodcastChapter::startMs).take(MAX_CHAPTERS)

internal fun String.toWebAddress(): String? = trim().takeIf { it.length <= MAX_URL_LENGTH && WEB_ADDRESS.matches(it) }

private fun String.toTitle(): String? = toPlainText()?.replace('\n', ' ')?.take(MAX_TITLE_LENGTH)

private fun findMimeType(
    type: String?,
    url: String,
): String? {
    val name = type
        .orEmpty()
        .substringBefore(';')
        .trim()
        .lowercase()
    val known = MIME_TYPES[name] ?: name
    if (MEDIA_TYPE.matches(known)) return known
    // Some feeds have no type, or the one of any file.
    val path = url.substringBefore('?').substringBefore('#')
    return EXTENSIONS[path.substringAfterLast('.').lowercase()]
}

/** Without the tags and entities of HTML, null when nothing is left. */
internal fun String.toPlainText(): String? =
    replace(LINE_END, "\n")
        .replace(TAG, "")
        .replace(ENTITY) { it.groupValues[1].decodeEntity() ?: it.value }
        .replace(EMPTY_LINES, "\n\n")
        .lines()
        .joinToString("\n", transform = String::trim)
        .trim()
        .take(MAX_TEXT_LENGTH)
        .ifEmpty { null }

private fun String.decodeEntity(): String? {
    if (!startsWith("#")) return ENTITIES[lowercase()]
    val digits = drop(1)
    val code = if (digits.startsWith("x", ignoreCase = true)) digits.drop(1).toIntOrNull(16) else digits.toIntOrNull()
    return code?.takeIf { it >= ' '.code && Character.isValidCodePoint(it) }?.let(Character::toString)
}

/** Like "1:02:03", "62:03", "3723" or "3723.5". */
internal fun parseFeedTime(text: String): Duration? {
    val parts = text.trim().split(':')
    if (parts.size > 3) return null
    val seconds = parts.fold(0.0) { sum, part ->
        val value = part.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        sum * 60 + value
    }
    return seconds.seconds.inWholeMilliseconds.milliseconds
}

/** Like "Tue, 03 Jun 2025 11:05:30 +0200", or as it is usual elsewhere. */
internal fun parseFeedDate(text: String): Instant? {
    val value = text.substringAfter(',').trim().replace(Regex("\\s+"), " ")
    return try {
        val zone = value.substringAfterLast(' ')
        val offset = ZONES[zone.uppercase()]?.let(ZoneOffset::ofHours)
            ?: if (zone.startsWith("+") || zone.startsWith("-")) ZoneOffset.of(zone) else ZoneOffset.UTC
        LocalDateTime.parse(value.substringBeforeLast(' '), DATE).toInstant(offset).toKotlin()
    } catch (_: DateTimeException) {
        try {
            OffsetDateTime.parse(text.trim(), DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toKotlin()
        } catch (_: DateTimeException) {
            null
        }
    }
}

private fun java.time.Instant.toKotlin(): Instant = Instant.fromEpochSeconds(epochSecond)
