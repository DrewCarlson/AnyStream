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
package anystream.acquisition.search

import anystream.acquisition.decision.DEFAULT_SERVER_LANGUAGE
import anystream.acquisition.decision.MediaDescription
import anystream.acquisition.decision.MediaFacts
import anystream.acquisition.decision.PreferenceSubject
import anystream.acquisition.release.ReleaseName
import anystream.db.ReleaseGroupStatsDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.ReleaseGroupStatsRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The same releases appear on several sites, in several lists and in every search. */
private const val REMEMBERED_RELEASES = 10_000
private const val VALUES_KEPT = 30
private const val DELAYS_KEPT = 25

/** Of fewer, nobody can say what is usual. */
private const val DELAYS_NEEDED = 3
private const val RELEASES_NEEDED = 2

/** What comes later has another reason. */
private val LONGEST_DELAY = 14.days
private const val PICTURE = "picture"
private val RESOLUTION = Regex("^(\\d+p|4K) ?")
private val KINDS = listOf(PICTURE, "languages", "codec", "hdr", "sound")

/** What the releases of a group usually have. */
class UsualReleases(
    val name: String,
    /** Like "WEB" and "HEVC". Without the resolution, as most groups make several. */
    val labels: List<String>,
    /** After an episode airs. Null when too few were seen. */
    val delayMinutes: Int?,
)

/** Learns what each release group makes from the releases that the server reads anyway. It never asks a site for that. */
@SingleIn(ServerScope::class)
@Inject
class GroupStatistics(
    private val dao: ReleaseGroupStatsDao,
    private val clock: Clock,
) {
    private class Seen(
        val name: String,
    ) {
        var count = 0
        val labels = mutableListOf<String>()
        val delays = mutableListOf<Int>()
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val seenTitles = RecentTitles()
    private val delayedTitles = RecentTitles()

    /** What isn't stored yet, by the name of the group in lower case. */
    private var seen = mutableMapOf<String, Seen>()

    /** Only remembers it, see [save]. */
    internal fun add(name: ReleaseName) {
        val group = name.group ?: return
        val subject = PreferenceSubject(name)
        val labels = MediaDescription(MediaFacts(subject, DEFAULT_SERVER_LANGUAGE), null, DEFAULT_SERVER_LANGUAGE).describe()
        synchronized(this) {
            if (!seenTitles.add(name.name)) return
            seen.getOrPut(group.lowercase()) { Seen(group) }.run {
                count++
                this.labels += labels.map { (kind, label) -> "$kind:$label" }
            }
        }
    }

    /** How long after its episode each of them has appeared. */
    internal fun addDelays(
        releases: Collection<SearchedRelease>,
        airedAt: Map<MetadataId, Instant?>,
    ) {
        for (release in releases) {
            val name = release.name ?: continue
            val group = name.group ?: continue
            val item = release.decision?.items?.singleOrNull() ?: continue
            val start = airedAt[item] ?: continue
            val publishedAt = release.locations.mapNotNull { it.match.publishedAt }.minOrNull() ?: continue
            val delay = publishedAt - start
            if (delay.isNegative() || delay > LONGEST_DELAY) continue
            synchronized(this) {
                if (delayedTitles.add(name.name)) {
                    seen.getOrPut(group.lowercase()) { Seen(group) }.delays += delay.inWholeMinutes.toInt()
                }
            }
        }
    }

    /** Stores everything that was seen since the last time at once. Nothing else depends on it, so it never fails. */
    internal suspend fun save() {
        val new = synchronized(this) { seen.also { seen = mutableMapOf() } }
        if (new.isEmpty()) return
        try {
            store(new)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("Couldn't store what release groups usually make", e)
        }
    }

    private suspend fun store(new: Map<String, Seen>) {
        val now = clock.now()
        dao.update(new.keys) { key, present ->
            val added = new.getValue(key)
            val counts = present
                ?.seen
                ?.let { json.decodeFromString<Map<String, Int>>(it) }
                .orEmpty()
                .toMutableMap()
            added.labels.forEach { counts.merge(it, 1, Int::plus) }
            val delays = present?.delays?.let { json.decodeFromString<List<Int>>(it) }.orEmpty() + added.delays
            ReleaseGroupStatsRow(
                groupKey = key,
                name = present?.name ?: added.name,
                releaseCount = (present?.releaseCount ?: 0) + added.count,
                seen = json.encodeToString(
                    counts.entries
                        .sortedByDescending { it.value }
                        .take(VALUES_KEPT)
                        .associate { it.key to it.value },
                ),
                delays = json.encodeToString(delays.takeLast(DELAYS_KEPT)),
                lastSeenAt = now,
            )
        }
    }

    /** Null for a group that nobody has seen. */
    suspend fun find(group: String): UsualReleases? = dao.find(group.lowercase())?.describe()

    private fun ReleaseGroupStatsRow.describe(): UsualReleases {
        val counts = mutableMapOf<String, MutableMap<String, Int>>()
        for ((key, count) in json.decodeFromString<Map<String, Int>>(seen)) {
            val kind = key.substringBefore(':')
            val label = key.substringAfter(':').let { if (kind == PICTURE) it.replace(RESOLUTION, "") else it }
            if (label.isNotEmpty()) counts.getOrPut(kind, ::mutableMapOf).merge(label, count, Int::plus)
        }
        val labels = if (releaseCount < RELEASES_NEEDED) {
            emptyList()
        } else {
            // What only some of them have isn't usual.
            KINDS.mapNotNull { kind -> counts[kind]?.maxBy { it.value }?.takeIf { it.value * 2 > releaseCount }?.key }
        }
        val sorted = json.decodeFromString<List<Int>>(delays).sorted()
        return UsualReleases(name, labels, sorted.takeIf { it.size >= DELAYS_NEEDED }?.let { it[it.size / 2] })
    }

    private companion object {
        val json = Json
    }
}

/** The last ones that were added. */
private class RecentTitles {
    private val titles = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Unit>): Boolean = size > REMEMBERED_RELEASES
    }

    /** False when it was there already. */
    fun add(title: String): Boolean = titles.put(title.lowercase(), Unit) == null
}
