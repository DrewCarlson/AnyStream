/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.db.tables.records.TvAiringRecord
import anystream.db.tables.references.TV_AIRING
import anystream.db.tables.references.TV_CATALOG
import anystream.db.tables.references.TV_CHANNEL
import anystream.db.tables.references.TV_PROFILE_CHANNEL
import anystream.db.transactionCoroutine
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitRows
import anystream.di.ServerScope
import anystream.models.UserId
import anystream.models.api.ChannelCatalog
import anystream.models.api.ChannelDefinition
import anystream.models.api.TvPreference
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import kotlin.math.abs

internal data class Station(
    val owner: UserId,
    val config: ChannelDefinition,
    /** The end of the last airing. */
    val through: Long,
)

/**
 * What follows at [time]. The airings from then on tell what follows later. After an edit it's the end of what was on, as
 * only the schedule from before the edit knows how to count that.
 */
internal data class Position(
    val rotation: Rotation,
    val time: Long,
)

internal class StaleChannel : Exception()

@SingleIn(ServerScope::class)
@Inject
class ChannelStore(
    private val db: DSLContext,
    private val http: HttpClient,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val catalogLock = Mutex()
    private var retryAt = 0L
    private val bundled by lazy { decode(checkNotNull(javaClass.getResource("/channel-templates.json")).readText()) }

    private fun decode(text: String): ChannelCatalog {
        require(text.length <= 8_000_000)
        val catalog = json.decodeFromString<ChannelCatalog>(text)
        require(catalog.version == 1 && catalog.templates.size in 1..30000)
        require(catalog.templates.distinctBy { it.id }.size == catalog.templates.size)
        catalog.templates.forEach { it.validate() }
        return catalog
    }

    internal suspend fun catalog(now: Long): ChannelCatalog =
        catalogLock.withLock {
            val cache = db.selectFrom(TV_CATALOG).where(TV_CATALOG.VERSION.eq(1)).awaitFirstOrNull()
            val stored = cache?.catalog?.let { runCatching { decode(it) }.getOrNull() } ?: bundled
            if (now < retryAt) return stored
            retryAt = now + 15 * MINUTE
            val result = try {
                withTimeoutOrNull(3000) {
                    val response = http.get("https://wire.anystream.dev/channels/templates") {
                        cache?.etag?.let { header(HttpHeaders.IfNoneMatch, it) }
                    }
                    if (response.status == HttpStatusCode.NotModified) return@withTimeoutOrNull stored
                    if (response.status != HttpStatusCode.OK) return@withTimeoutOrNull null
                    val text = response.bodyAsText()
                    val catalog = decode(text)
                    db.transactionCoroutine {
                        it
                            .dsl()
                            .insertInto(TV_CATALOG)
                            .set(TV_CATALOG.VERSION, 1)
                            .set(TV_CATALOG.CATALOG, text)
                            .set(TV_CATALOG.ETAG, response.headers[HttpHeaders.ETag])
                            .onConflict(TV_CATALOG.VERSION)
                            .doUpdate()
                            .setNonKeyToExcluded()
                            .execute()
                    }
                    catalog
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (result != null) retryAt = now + 360 * MINUTE
            result ?: stored
        }

    internal suspend fun stations(): List<Station> =
        db
            .select(TV_CHANNEL.OWNER, TV_CHANNEL.DEFINITION, TV_CHANNEL.THROUGH_MS)
            .from(TV_CHANNEL)
            .awaitRows { rows ->
                rows.map { (owner, definition, through) -> Station(UserId(owner!!), json.decodeFromString(definition!!), through!!) }
            }

    internal suspend fun position(id: String): Position =
        db
            .select(TV_CHANNEL.ROTATION, TV_CHANNEL.BASE_MS)
            .from(TV_CHANNEL)
            .where(TV_CHANNEL.ID.eq(id))
            .awaitRows { rows -> rows.single().let { (rotation, time) -> Position(json.decodeFromString(rotation!!), time!!) } }

    /** The airings of channels between [from] and [to], in their order. */
    internal suspend fun slots(
        ids: Collection<String>,
        from: Long,
        to: Long = Long.MAX_VALUE,
    ): Map<String, List<Slot>> {
        if (ids.isEmpty()) return emptyMap()
        return db
            .selectFrom(TV_AIRING)
            .where(TV_AIRING.CHANNEL.`in`(ids), TV_AIRING.START_MS.lt(to), TV_AIRING.END_MS.gt(from))
            .orderBy(TV_AIRING.CHANNEL, TV_AIRING.START_MS)
            .awaitRows { rows -> rows.groupBy({ it.channel }, { it.toSlot() }) }
    }

    private fun TvAiringRecord.toSlot() = Slot(startMs, endMs, fileKey, itemKey, pool)

    /** Stores what doesn't change the schedule. */
    internal suspend fun rename(config: ChannelDefinition) {
        db
            .update(TV_CHANNEL)
            .set(TV_CHANNEL.DEFINITION, json.encodeToString(config))
            .set(TV_CHANNEL.REVISION, config.revision)
            .where(TV_CHANNEL.ID.eq(config.id))
            .awaitFirstOrNull()
    }

    /** Replaces everything from the first of [slots] on. Two airings of a channel never overlap. */
    internal suspend fun publish(
        station: Station,
        position: Position,
        slots: List<Slot>,
        now: Long,
    ) {
        val config = station.config
        val start = slots.first().start
        require(position.time <= start && slots.zipWithNext().all { (left, right) -> left.end <= right.start })
        db.transactionCoroutine {
            val tx = it.dsl()
            tx
                .insertInto(TV_CHANNEL)
                .set(TV_CHANNEL.ID, config.id)
                .set(TV_CHANNEL.OWNER, station.owner.value)
                .set(TV_CHANNEL.DEFINITION, json.encodeToString(config))
                .set(TV_CHANNEL.REVISION, config.revision)
                .set(TV_CHANNEL.ROTATION, json.encodeToString(position.rotation))
                .set(TV_CHANNEL.BASE_MS, position.time)
                .set(TV_CHANNEL.THROUGH_MS, slots.last().end)
                .onConflict(TV_CHANNEL.ID)
                .doUpdate()
                .setNonKeyToExcluded()
                .execute()
            val channel = TV_AIRING.CHANNEL.eq(config.id)
            tx.deleteFrom(TV_AIRING).where(channel, TV_AIRING.END_MS.le(minOf(position.time, now - DAY))).execute()
            tx.deleteFrom(TV_AIRING).where(channel, TV_AIRING.START_MS.ge(start)).execute()
            tx
                .update(TV_AIRING)
                .set(TV_AIRING.END_MS, start)
                .where(channel, TV_AIRING.END_MS.gt(start))
                .execute()
            tx
                .batchInsert(slots.map { slot -> TvAiringRecord(config.id, slot.start, slot.end, slot.file, slot.item, slot.pool) })
                .execute()
            tx.moveReminders(config.id, now)
        }
    }

    private fun DSLContext.moveReminders(
        channel: String,
        now: Long,
    ) {
        val preferences = selectFrom(TV_PROFILE_CHANNEL)
            .where(TV_PROFILE_CHANNEL.CHANNEL.eq(channel))
            .fetch()
            .map { it.profile to json.decodeFromString<TvPreference>(it.preferences) }
            .filter { (_, preference) -> preference.reminders.isNotEmpty() }
        if (preferences.isEmpty()) return
        val upcoming = selectFrom(TV_AIRING)
            .where(TV_AIRING.CHANNEL.eq(channel), TV_AIRING.END_MS.gt(now), TV_AIRING.POOL.isNotNull)
            .fetch()
            .map { it.toSlot() }
        for ((profile, preference) in preferences) {
            val reminders = followReminders(channel, preference.reminders, upcoming, now)
            if (reminders == preference.reminders) continue
            update(TV_PROFILE_CHANNEL)
                .set(TV_PROFILE_CHANNEL.PREFERENCES, json.encodeToString(preference.copy(reminders = reminders)))
                .where(TV_PROFILE_CHANNEL.PROFILE.eq(profile), TV_PROFILE_CHANNEL.CHANNEL.eq(channel))
                .execute()
        }
    }

    /** The preferences for it are deleted as well. */
    internal suspend fun remove(id: String) {
        db.deleteFrom(TV_CHANNEL).where(TV_CHANNEL.ID.eq(id)).awaitFirstOrNull()
    }

    internal suspend fun preferences(user: UserId): Map<String, TvPreference> =
        db
            .selectFrom(TV_PROFILE_CHANNEL)
            .where(TV_PROFILE_CHANNEL.PROFILE.eq(user.value))
            .awaitRows { rows -> rows.associate { it.channel to json.decodeFromString<TvPreference>(it.preferences) } }

    internal suspend fun update(
        user: UserId,
        id: String,
        change: (TvPreference) -> TvPreference,
    ): TvPreference =
        db.transactionCoroutine {
            val tx = it.dsl()
            val row = tx
                .selectFrom(TV_PROFILE_CHANNEL)
                .where(TV_PROFILE_CHANNEL.PROFILE.eq(user.value), TV_PROFILE_CHANNEL.CHANNEL.eq(id))
                .fetchOne()
            val old = row?.let { json.decodeFromString<TvPreference>(it.preferences) } ?: TvPreference()
            val updated = change(old).copy(revision = old.revision + 1)
            tx
                .insertInto(TV_PROFILE_CHANNEL)
                .set(TV_PROFILE_CHANNEL.PROFILE, user.value)
                .set(TV_PROFILE_CHANNEL.CHANNEL, id)
                .set(TV_PROFILE_CHANNEL.PREFERENCES, json.encodeToString(updated))
                .onConflict(TV_PROFILE_CHANNEL.PROFILE, TV_PROFILE_CHANNEL.CHANNEL)
                .doUpdate()
                .setNonKeyToExcluded()
                .execute()
            updated
        }
}

/** The id of an airing, which also tells what is on. */
internal fun airingId(
    channel: String,
    slot: Slot,
): String = "$channel:${slot.start}" + slot.item?.let { ":$it" }.orEmpty()

/**
 * The [reminders] at the present times: one whose program was moved follows it to the nearest airing, and those that are
 * over are left out.
 *
 * @param upcoming the programs that are not over.
 */
internal fun followReminders(
    channel: String,
    reminders: Set<String>,
    upcoming: List<Slot>,
    now: Long,
): Set<String> =
    reminders
        .mapNotNull { id ->
            val (time, item) = id.removePrefix("$channel:").split(':', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            val start = time.toLongOrNull() ?: return@mapNotNull null
            val airings = upcoming.filter { it.item == item }
            when {
                airings.any { it.start == start } -> id
                start <= now -> null
                else -> airings.minByOrNull { abs(it.start - start) }?.let { airingId(channel, it) } ?: id
            }
        }.toSet()
