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

import anystream.db.PodcastDao
import anystream.db.PodcastFeed
import anystream.db.PodcastSource
import anystream.db.allowsPodcast
import anystream.db.allowsPodcasts
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.AudiobookResponse
import anystream.models.api.ImportPodcastsResponse
import anystream.models.api.PODCAST_URL_LENGTH_MAX
import anystream.models.api.PodcastProblem
import anystream.models.api.SubscribeToPodcastResponse
import anystream.util.PublicHttp
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal const val MAX_SUBSCRIPTIONS = 500
private const val MAX_FEED_BYTES = 20L * 1024 * 1024
private const val MAX_CHAPTERS_BYTES = 1024L * 1024
private const val MAX_CONCURRENT = 4
private const val MAX_FAILURES_TO_COUNT = 5
private val FEED_TIMEOUT = 30.seconds
private val CHAPTERS_TIMEOUT = 5.seconds

/** A little less than the time between two runs of the task. */
private val REFRESH_INTERVAL = 55.minutes

/** Podcast apps have links with these. */
private val FEED_SCHEMES = Regex("^(feed|pcast|itpc|podcast):(//)?", RegexOption.IGNORE_CASE)

/** What a user entered as a web address, null when it can't be one. */
internal fun parseFeedAddress(text: String): String? {
    val address = text.trim().replace(FEED_SCHEMES, "")
    if (address.length > PODCAST_URL_LENGTH_MAX) return null
    return (if ("://" in address) address else "https://$address").toWebAddress()
}

/** The feeds that users have subscribed to. */
@SingleIn(ServerScope::class)
@Inject
class Podcasts(
    private val dao: PodcastDao,
    private val http: PublicHttp,
    private val covers: PodcastCovers,
    private val scope: CoroutineScope,
) {
    private class Answer(
        /** Null when it is the same as last time. */
        val feed: PodcastFeed?,
        val etag: String?,
        val lastModified: String?,
    )

    private class NoFeedException : Exception()

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val permits = Semaphore(MAX_CONCURRENT)

    suspend fun subscribe(
        userId: UserId,
        access: ContentAccess,
        address: String,
    ): SubscribeToPodcastResponse {
        fun problem(problem: PodcastProblem) = SubscribeToPodcastResponse(problem = problem)
        if (!access.allowsPodcasts) return problem(PodcastProblem.NOT_ALLOWED)
        val url = parseFeedAddress(address) ?: return problem(PodcastProblem.INVALID_ADDRESS)
        if (dao.countSubscriptions(userId) >= MAX_SUBSCRIPTIONS) return problem(PodcastProblem.TOO_MANY)
        val answer = try {
            permits.withPermit { load(url) }
        } catch (_: NoFeedException) {
            return problem(PodcastProblem.NO_PODCAST)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Users must not find out more, it can be an address in the network of the server.
            logger.info("Couldn't read the podcast at {}: {}", url.withoutSecrets(), e.toString())
            return problem(PodcastProblem.UNREACHABLE)
        }
        val feed = checkNotNull(answer.feed)
        if (!access.allowsPodcast(feed.isExplicit)) return problem(PodcastProblem.NOT_ALLOWED)
        dao.subscribe(userId, url, feed.title)
        val id = checkNotNull(dao.findSource(url)).id
        dao.saveFeed(id, feed, answer.etag, answer.lastModified)
        return SubscribeToPodcastResponse(dao.find(userId, id, access)?.podcast)
    }

    /** The feeds are read later, as there can be many. */
    internal suspend fun import(
        userId: UserId,
        access: ContentAccess,
        feeds: List<OpmlFeed>,
    ): ImportPodcastsResponse {
        if (!access.allowsPodcasts) return ImportPodcastsResponse(added = 0)
        val free = (MAX_SUBSCRIPTIONS - dao.countSubscriptions(userId)).coerceAtLeast(0)
        val known = dao.findFeeds(userId, ContentAccess.All).map { it.first }.toSet()
        val new = feeds.filter { it.url !in known }
        val added = new.take(free).mapNotNull { dao.subscribe(userId, it.url, it.title) }
        scope.launch { refresh(dao.findSources(added).filter { it.checkedAt == null }) }
        return ImportPodcastsResponse(added.size, omitted = (new.size - free).coerceAtLeast(0))
    }

    suspend fun unsubscribe(
        userId: UserId,
        podcastId: MetadataId,
    ): Boolean = dao.unsubscribe(userId, podcastId).also { if (it) dao.deleteAbandoned() }

    /** Reads feeds again that are due, or all of them. */
    suspend fun refresh(all: Boolean) {
        dao.deleteAbandoned()
        val sources = dao.findSources()
        covers.keepOnly(sources.map(PodcastSource::id))
        val now = Clock.System.now()
        refresh(sources.filter { all || it.checkedAt == null || now - it.checkedAt!! >= it.wait })
    }

    /** Longer after each time that it didn't work, up to a day. */
    private val PodcastSource.wait: Duration
        get() = if (failures == 0) REFRESH_INTERVAL else minOf(REFRESH_INTERVAL * (1 shl minOf(failures, MAX_FAILURES_TO_COUNT)), 24.hours)

    private suspend fun refresh(sources: List<PodcastSource>) {
        coroutineScope { sources.map { async { permits.withPermit { refresh(it) } } }.awaitAll() }
    }

    private suspend fun refresh(source: PodcastSource) {
        try {
            val answer = load(source.url, source.etag, source.lastModified)
            if (answer.feed == null) {
                dao.saveUnchanged(source.id)
            } else {
                dao.saveFeed(source.id, answer.feed, answer.etag, answer.lastModified)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.info("Couldn't refresh the podcast at {}: {}", source.url.withoutSecrets(), e.toString())
            dao.saveFailure(source.id)
        }
    }

    private suspend fun load(
        url: String,
        etag: String? = null,
        lastModified: String? = null,
    ): Answer =
        withTimeout(FEED_TIMEOUT) {
            http.get(
                url,
                {
                    header(HttpHeaders.Accept, "application/rss+xml, application/xml;q=0.9, text/xml;q=0.9, */*;q=0.5")
                    etag?.let { header(HttpHeaders.IfNoneMatch, it) }
                    lastModified?.let { header(HttpHeaders.IfModifiedSince, it) }
                },
            ) { response ->
                val isKnown = etag != null || lastModified != null
                if (isKnown && response.status == HttpStatusCode.NotModified) return@get Answer(null, etag, lastModified)
                val feed = readPodcastFeed(response.readBytes(MAX_FEED_BYTES)) ?: throw NoFeedException()
                Answer(feed, response.headers[HttpHeaders.ETag], response.headers[HttpHeaders.LastModified])
            }
        }

    /** An episode in the form that players know from audiobooks. Null when the user can't see it. */
    suspend fun findAsBook(
        userId: UserId,
        episodeId: MetadataId,
        access: ContentAccess,
    ): AudiobookResponse? {
        val episode = dao.findAsBook(userId, episodeId, access) ?: return null
        val url = dao.findChaptersUrl(episodeId) ?: return episode
        try {
            val file = withTimeout(CHAPTERS_TIMEOUT) { http.get(url) { it.readBytes(MAX_CHAPTERS_BYTES) } }
            dao.saveChapters(episodeId, readChaptersFile(file).orEmpty())
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.debug("Couldn't read the chapters of {}", episodeId, e)
            return episode
        }
        return dao.findAsBook(userId, episodeId, access)
    }
}

/** Throws when the answer isn't successful or has more than [max] bytes. */
internal suspend fun HttpResponse.readBytes(max: Long): ByteArray {
    if (!status.isSuccess()) throw IOException("The server returned an error (${status.value})")
    val bytes = bodyAsChannel().readBuffer(max + 1).readByteArray()
    if (bytes.size > max) throw IOException("The response is too large")
    return bytes
}

/** The addresses of private feeds have a secret. */
private fun String.withoutSecrets(): String = substringBefore('?').substringAfter("://").substringAfter('@').substringBefore('/')
