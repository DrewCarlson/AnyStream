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
package anystream.acquisition.automation

import anystream.acquisition.TestClock
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseFile
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleasePage
import anystream.acquisition.provider.ReleaseProtocol
import anystream.acquisition.provider.ReleaseProvider
import anystream.acquisition.provider.ReleaseProviderAbilities
import anystream.acquisition.provider.ReleaseProviderConfig
import anystream.acquisition.provider.ReleaseProviderDescription
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviderFactory
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.ReleaseQuery
import anystream.acquisition.provider.SeveralFilesException
import anystream.acquisition.provider.countSiteRequest
import anystream.acquisition.release.searchText
import anystream.acquisition.search.match
import anystream.acquisition.tracking.magnet
import anystream.models.DownloadProtocol
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Instant

internal enum class SiteRequestKind { SEARCH, LATEST, OPEN }

internal class SiteRequest(
    val at: Instant,
    val kind: SiteRequestKind,
    /** What was searched, or the page of the newest releases. */
    val text: String,
)

/** Releases of anime mostly start with it, and sites find them by their title. */
private val GROUP_IN_FRONT = Regex("^\\[[^]]*] ")

/** A site on which releases appear at their time. */
internal class TimelineSite(
    override val id: String,
    private val clock: TestClock,
    private val hasLatest: Boolean = true,
    private val pageSize: Int = 100,
    /** Whether it only gives files to those who post thanks. */
    val needsThanks: Boolean = false,
    private val onAnswer: suspend () -> Unit = {},
) : ReleaseProvider {
    private class Entry(
        val at: Instant,
        val match: ReleaseMatch,
        val category: ReleaseCategory,
    )

    private val entries = CopyOnWriteArrayList<Entry>()
    val requests = CopyOnWriteArrayList<SiteRequest>()

    /** Null when it answers. */
    var problem: ReleaseProviderProblem? = null

    /** Of releases with more than one. */
    val files = ConcurrentHashMap<String, List<ReleaseFile>>()

    /** Those that were chosen. */
    val chosenFiles = CopyOnWriteArrayList<String>()

    /** Whether a page only has what doesn't fit, although there is more. */
    var isFiltered: (page: Int) -> Boolean = { false }

    /** Runs before each answer. */
    var beforeAnswer: suspend (SiteRequest) -> Unit = {}

    override val name = "Site $id"
    override val protocol = ReleaseProtocol.TORRENT
    override val abilities = ReleaseProviderAbilities().apply {
        categories = setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS, ReleaseCategory.ANIME)
        secondsBetweenRequests = 0
        if (this@TimelineSite.hasLatest) enableLatest()
    }

    /** @param number of its hash, null for one without. */
    fun publish(
        title: String,
        number: Int?,
        at: Instant = clock.now(),
        category: ReleaseCategory = ReleaseCategory.MOVIES,
        change: ReleaseMatch.() -> Unit = {},
    ) {
        entries += Entry(at, match(title, number, id = "$id-$title") { publishedAt = at }.apply(change), category)
    }

    /** Releases of other movies, one after the other from now on. */
    fun publishOthers(
        count: Int,
        every: Duration,
    ) = repeat(count) { publish("Other.Movie.$it.2020.1080p.WEB-DL.x264-GROUP", null, clock.now() + every * it) }

    fun remove(title: String) {
        entries.removeIf { it.match.title == title }
    }

    fun findRequests(kind: SiteRequestKind): List<Instant> = requests.filter { it.kind == kind }.map { it.at }

    private suspend fun answer(
        kind: SiteRequestKind,
        text: String,
    ) {
        val request = SiteRequest(clock.now(), kind, text)
        requests += request
        onAnswer()
        beforeAnswer(request)
        problem?.let { throw ReleaseProviderException(it, "$name doesn't work") }
    }

    private fun findPublished(category: ReleaseCategory?): List<ReleaseMatch> {
        val now = clock.now()
        return entries
            .filter { it.at <= now && (category == null || it.category == category) }
            .sortedByDescending { it.at }
            .map { it.match }
    }

    override suspend fun search(query: ReleaseQuery): ReleasePage {
        val text = searchText(query.text.orEmpty())
        answer(SiteRequestKind.SEARCH, text)
        return ReleasePage(
            findPublished(query.category).filter { searchText(it.title.replace(GROUP_IN_FRONT, "")).startsWith(text) },
        )
    }

    override suspend fun findLatest(
        category: ReleaseCategory,
        page: Int,
    ): ReleasePage {
        answer(SiteRequestKind.LATEST, "$page")
        val present = findPublished(category).drop((page - 1) * pageSize)
        return ReleasePage(present.take(pageSize).filter { !isFiltered(page) }, hasMore = present.size > pageSize)
    }

    override suspend fun open(
        release: ReleaseMatch,
        fileId: String?,
    ): DownloadSource {
        countSiteRequest(isFile = true)
        answer(SiteRequestKind.OPEN, release.title)
        files[release.title]?.let { files -> chosenFiles += fileId ?: throw SeveralFilesException(files) }
        return magnet(checkNotNull(release.infoHash), URLEncoder.encode(release.title, Charsets.UTF_8))
    }
}

/** Used below the real limits and pauses. */
internal class TimelineSites(
    private val clock: TestClock,
) : ReleaseProviderFactory {
    private val sites = LinkedHashMap<String, TimelineSite>()

    /** Runs before each answer of every site. */
    var onAnswer: suspend () -> Unit = {}

    fun add(
        id: String,
        hasLatest: Boolean,
        pageSize: Int,
        needsThanks: Boolean = false,
    ): TimelineSite = TimelineSite(id, clock, hasLatest, pageSize, needsThanks) { onAnswer() }.also { sites[id] = it }

    override val descriptions: List<ReleaseProviderDescription>
        get() = sites.values.map {
            ReleaseProviderDescription(
                routeId = it.id,
                siteId = it.id,
                name = it.name,
                protocol = DownloadProtocol.TORRENT,
                addresses = listOf("https://${it.id}.test"),
                abilities = it.abilities,
                needsThanks = it.needsThanks,
            )
        }

    override fun create(
        routeId: String,
        config: ReleaseProviderConfig,
    ): ReleaseProvider = sites.getValue(routeId)
}
