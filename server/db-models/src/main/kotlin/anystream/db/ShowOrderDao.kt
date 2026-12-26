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
package anystream.db

import anystream.db.tables.references.SHOW_ORDER
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.EpisodeOrderSource
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.impl.DSL.value
import org.jooq.impl.DSL.`when`

private val json = Json { ignoreUnknownKeys = true }
private val sourcesSerializer = ListSerializer(EpisodeOrderSource.serializer())
private val placesSerializer = ListSerializer(EpisodePlace.serializer())

/**
 * The ids of the orders that a show has for different things, null for the default one.
 *
 * @property display the order that the show is meant to have.
 * @property applied the one that its seasons and episodes are stored in, until a refresh changes it to [display].
 * @property files the one that the names of its files are numbered in.
 * @property isChosen whether an administrator chose the order, which never changes by itself then.
 */
data class ShowOrder(
    val display: String? = null,
    val applied: String? = null,
    val files: String? = null,
    val isChosen: Boolean = false,
)

/** Where an order has the episode [remoteId]. Several episodes can share a place. */
@Serializable
data class EpisodePlace(
    val season: Int,
    val episode: Int,
    val remoteId: String,
)

@SingleIn(ServerScope::class)
@Inject
class ShowOrderDao(
    private val db: DSLContext,
) {
    suspend fun find(showId: MetadataId): ShowOrder =
        db
            .select(SHOW_ORDER.DISPLAY_ORDER, SHOW_ORDER.APPLIED_ORDER, SHOW_ORDER.FILE_ORDER, SHOW_ORDER.IS_CHOSEN)
            .from(SHOW_ORDER)
            .where(SHOW_ORDER.METADATA_ID.eq(showId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.let { (display, applied, files, isChosen) -> ShowOrder(display, applied, files, isChosen == true) }
            ?: ShowOrder()

    /** What the [ShowOrder.files] order has, null while it is the default one. */
    suspend fun findFilePlaces(showId: MetadataId): List<EpisodePlace>? =
        db
            .select(SHOW_ORDER.FILE_PLACES)
            .from(SHOW_ORDER)
            .where(SHOW_ORDER.METADATA_ID.eq(showId), SHOW_ORDER.FILE_ORDER.isNotNull)
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.let { (places) -> places?.let { json.decodeFromString(placesSerializer, it) }.orEmpty() }

    /** The number that other services and NFO files use for the [episode], null when nobody knows it. */
    suspend fun findDefaultNumber(episode: Metadata): EpisodeNumber? {
        val order = episode.rootId?.takeIf { episode.remoteId == null }?.let { find(it).applied }
        return findDefaultNumber(episode.remoteId, episode.parentIndex, episode.index, order)
    }

    /** What has to be shown with the seasons and episodes of the show. */
    suspend fun findSources(showId: MetadataId): List<EpisodeOrderSource> =
        db
            .select(SHOW_ORDER.SOURCES)
            .from(SHOW_ORDER)
            .where(SHOW_ORDER.METADATA_ID.eq(showId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
            ?.let { json.decodeFromString(sourcesSerializer, it) }
            .orEmpty()

    /**
     * Without the [ShowOrder.applied] one, which only changes together with the episodes.
     *
     * @param places of the [ShowOrder.files] order, null when it stays the same.
     */
    suspend fun save(
        showId: MetadataId,
        order: ShowOrder,
        places: List<EpisodePlace>? = null,
    ) {
        val text = places?.let { json.encodeToString(placesSerializer, it) }
        val current = `when`(SHOW_ORDER.FILE_ORDER.eq(order.files), SHOW_ORDER.FILE_PLACES)
        db
            .insertInto(SHOW_ORDER)
            .set(SHOW_ORDER.METADATA_ID, showId)
            .set(SHOW_ORDER.DISPLAY_ORDER, order.display)
            .set(SHOW_ORDER.FILE_ORDER, order.files)
            .set(SHOW_ORDER.FILE_PLACES, text)
            .set(SHOW_ORDER.IS_CHOSEN, order.isChosen)
            .onConflict(SHOW_ORDER.METADATA_ID)
            .doUpdate()
            .set(SHOW_ORDER.DISPLAY_ORDER, order.display)
            .set(SHOW_ORDER.FILE_ORDER, order.files)
            .set(SHOW_ORDER.FILE_PLACES, if (text == null) current else value(text))
            .set(SHOW_ORDER.IS_CHOSEN, order.isChosen)
            .awaitFirstOrNull()
    }

    /** The provider can add episodes to the order that the files have. */
    suspend fun saveFilePlaces(
        showId: MetadataId,
        order: String,
        places: List<EpisodePlace>,
    ) {
        db
            .update(SHOW_ORDER)
            .set(SHOW_ORDER.FILE_PLACES, json.encodeToString(placesSerializer, places))
            .where(SHOW_ORDER.METADATA_ID.eq(showId), SHOW_ORDER.FILE_ORDER.eq(order))
            .awaitFirstOrNull()
    }

    /**
     * What the files tell about their order, after which all of them have to be matched again. Returns false when an
     * administrator chose one meanwhile.
     */
    suspend fun saveFound(
        showId: MetadataId,
        display: String?,
        files: String?,
        places: List<EpisodePlace>,
    ): Boolean {
        val text = places.takeIf { files != null }?.let { json.encodeToString(placesSerializer, it) }
        db
            .insertInto(SHOW_ORDER)
            .set(SHOW_ORDER.METADATA_ID, showId)
            .set(SHOW_ORDER.DISPLAY_ORDER, display)
            .set(SHOW_ORDER.FILE_ORDER, files)
            .set(SHOW_ORDER.FILE_PLACES, text)
            .set(SHOW_ORDER.IS_REMATCH_DUE, true)
            .onConflict(SHOW_ORDER.METADATA_ID)
            .doUpdate()
            .set(SHOW_ORDER.DISPLAY_ORDER, display)
            .set(SHOW_ORDER.FILE_ORDER, files)
            .set(SHOW_ORDER.FILE_PLACES, text)
            .set(SHOW_ORDER.IS_REMATCH_DUE, true)
            .where(SHOW_ORDER.IS_CHOSEN.isFalse)
            .awaitFirstOrNull()
        return !find(showId).isChosen
    }

    /** Whether the files still have to be matched in the order that was found for them, see [finishRematch]. */
    suspend fun isRematchDue(showId: MetadataId): Boolean =
        db.fetchCountAsync(SHOW_ORDER, SHOW_ORDER.METADATA_ID.eq(showId), SHOW_ORDER.IS_REMATCH_DUE.isTrue) > 0

    /** Has to be called when the jobs of all files are there. */
    suspend fun finishRematch(showId: MetadataId) {
        db
            .update(SHOW_ORDER)
            .set(SHOW_ORDER.IS_REMATCH_DUE, false)
            .where(SHOW_ORDER.METADATA_ID.eq(showId))
            .awaitFirstOrNull()
    }
}

/** Has to be called in the transaction that moves the episodes. */
fun DSLContext.saveAppliedOrder(
    showId: MetadataId,
    order: String?,
    sources: List<EpisodeOrderSource>,
) {
    val text = json.encodeToString(sourcesSerializer, sources)
    insertInto(SHOW_ORDER)
        .set(SHOW_ORDER.METADATA_ID, showId)
        .set(SHOW_ORDER.APPLIED_ORDER, order)
        .set(SHOW_ORDER.SOURCES, text)
        .onConflict(SHOW_ORDER.METADATA_ID)
        .doUpdate()
        .set(SHOW_ORDER.APPLIED_ORDER, order)
        .set(SHOW_ORDER.SOURCES, text)
        .execute()
}
