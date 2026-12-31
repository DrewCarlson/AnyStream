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

import anystream.db.tables.records.MediaLinkReleaseRecord
import anystream.db.tables.records.WantedItemRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_TITLE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.AvailabilityBasis
import anystream.models.Descriptor
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.impl.DSL.`when`
import kotlin.time.Instant

/** So many values are in one query at most. */
internal const val WANTED_QUERY_IDS = 500

val WantedItemRow.key: WantedKey get() = WantedKey(versionId, metadataId)

/** Items of a version that look the same to people. */
class WantedItemGroup(
    val versionId: WantedVersionId,
    val isMonitored: Boolean,
    val fileState: WantedFileState,
    val keepsFile: Boolean,
    /** Null without a date. */
    val isAvailable: Boolean?,
    /** Of the releases that are stored for them, null without any. */
    val purpose: StoredSearchPurpose?,
    val count: Int,
    /** Whether a request lets the server download them. */
    val isRequested: Boolean,
)

/** A video that wasn't there anymore at the last scan. */
class MissingVideo(
    val path: String?,
    val titleIds: Set<MetadataId>,
)

/** What is searched for each wanted version. The items go with their version. */
@SingleIn(ServerScope::class)
@Inject
class WantedItemDao(
    private val db: DSLContext,
) {
    suspend fun find(
        versionId: WantedVersionId,
        metadataId: MetadataId,
    ): WantedItemRow? = db.selectFrom(WANTED_ITEM).where(isItem(versionId, metadataId)).awaitFirstOrNullInto()

    suspend fun findAll(): List<WantedItemRow> = db.selectFrom(WANTED_ITEM).awaitInto()

    /** Of all versions. */
    suspend fun findAll(metadataIds: Collection<MetadataId>): List<WantedItemRow> =
        metadataIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids ->
            db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.METADATA_ID.`in`(ids)).awaitInto<WantedItemRow>()
        }

    /** The movies or all episodes of these versions. */
    suspend fun findByVersions(ids: Collection<WantedVersionId>): List<WantedItemRow> =
        ids.distinct().chunked(WANTED_QUERY_IDS).flatMap { chunk ->
            db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.VERSION_ID.`in`(chunk)).awaitInto<WantedItemRow>()
        }

    /**
     * The monitored and requested ones of these versions that have no file, or one that could be better. Whether the versions are
     * monitored makes no difference.
     */
    suspend fun findIncomplete(versionIds: Collection<WantedVersionId>): List<WantedItemRow> =
        versionIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids ->
            db
                .selectFrom(WANTED_ITEM)
                .where(
                    WANTED_ITEM.VERSION_ID.`in`(ids),
                    WANTED_ITEM.IS_MONITORED.isTrue.or(WANTED_ITEM.REQUEST_GRANTED_AT.isNotNull),
                    WANTED_ITEM.FILE_STATE.`in`(WantedFileState.NONE, WantedFileState.BELOW_TARGET),
                ).awaitInto<WantedItemRow>()
        }

    /** All items counted, as there can be many thousands of them. */
    suspend fun countAlike(now: Instant): List<WantedItemGroup> {
        val availability = `when`(WANTED_ITEM.AVAILABLE_AT.isNull, 0)
            .`when`(WANTED_ITEM.AVAILABLE_AT.le(now), 1)
            .otherwise(2)
            .`as`("availability")
        val isRequested = field(WANTED_ITEM.REQUEST_GRANTED_AT.isNotNull).`as`("is_requested")
        return db
            .select(
                WANTED_ITEM.VERSION_ID,
                WANTED_ITEM.IS_MONITORED,
                WANTED_ITEM.FILE_STATE,
                WANTED_ITEM.KEEPS_FILE,
                availability,
                RELEASE_SEARCH.PURPOSE,
                count(),
                isRequested,
            ).from(WANTED_ITEM)
            .leftJoin(RELEASE_SEARCH)
            .on(RELEASE_SEARCH.ID.eq(WANTED_ITEM.STORED_SEARCH_ID))
            .groupBy(
                WANTED_ITEM.VERSION_ID,
                WANTED_ITEM.IS_MONITORED,
                WANTED_ITEM.FILE_STATE,
                WANTED_ITEM.KEEPS_FILE,
                availability,
                RELEASE_SEARCH.PURPOSE,
                isRequested,
            ).fetchAsync()
            .await()
            .map { record ->
                WantedItemGroup(
                    versionId = record.value1()!!,
                    isMonitored = record.value2() == true,
                    fileState = record.value3()!!,
                    keepsFile = record.value4() == true,
                    isAvailable = record.value5().takeIf { it != 0 }?.let { it == 1 },
                    purpose = record.value6(),
                    count = record.value7(),
                    isRequested = record.value8() == true,
                )
            }
    }

    /** The first date of an episode at [from] or later, without specials. Versions that have none aren't part of it. */
    suspend fun findNextAirDates(
        versionIds: Collection<WantedVersionId>,
        from: Instant,
    ): Map<WantedVersionId, Instant> =
        versionIds
            .distinct()
            .chunked(WANTED_QUERY_IDS)
            .flatMap { ids ->
                db
                    .select(WANTED_ITEM.VERSION_ID, min(WANTED_ITEM.AVAILABLE_AT))
                    .from(WANTED_ITEM)
                    .join(METADATA)
                    .on(METADATA.ID.eq(WANTED_ITEM.METADATA_ID))
                    .where(WANTED_ITEM.VERSION_ID.`in`(ids), WANTED_ITEM.AVAILABLE_AT.ge(from), METADATA.PARENT_INDEX.gt(0))
                    .groupBy(WANTED_ITEM.VERSION_ID)
                    .fetchAsync()
                    .await()
                    .map { record -> record.value1()!! to record.value2()!! }
            }.toMap()

    /** Videos of these shows in a library whose episodes had a file before, as long as the server remembers them. */
    suspend fun findMissingVideos(
        libraryId: LibraryId,
        showIds: Collection<MetadataId>,
    ): List<MissingVideo> =
        showIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids ->
            val episodes = select(METADATA.ID).from(METADATA).where(METADATA.ROOT_ID.`in`(ids))
            val withEpisode = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
                .from(MEDIA_LINK_EPISODE)
                .where(MEDIA_LINK_EPISODE.METADATA_ID.`in`(episodes))
            val links = db
                .select(MEDIA_LINK.ID, MEDIA_LINK.FILE_PATH, MEDIA_LINK.METADATA_ID)
                .from(MEDIA_LINK)
                .where(
                    MEDIA_LINK.MISSING_SINCE.isNotNull,
                    MEDIA_LINK.METADATA_ID.`in`(episodes).or(MEDIA_LINK.ID.`in`(withEpisode)),
                    MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO),
                    MEDIA_LINK.EXTRA_TYPE.isNull,
                    MEDIA_LINK.DIRECTORY_ID.`in`(select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(libraryId))),
                ).fetchAsync()
                .await()
                .map { record -> Triple(record.value1()!!, record.value2(), record.value3()) }
            val others = links
                .map { it.first }
                .chunked(WANTED_QUERY_IDS)
                .flatMap { linkIds ->
                    db
                        .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, MEDIA_LINK_EPISODE.METADATA_ID)
                        .from(MEDIA_LINK_EPISODE)
                        .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(linkIds))
                        .fetchAsync()
                        .await()
                        .map { record -> record.value1()!! to record.value2()!! }
                }.groupBy({ it.first }, { it.second })
            links.map { (id, path, first) -> MissingVideo(path, setOfNotNull(first) + others[id].orEmpty()) }
        }

    /** Those that have these releases together, empty when they aren't stored for any. */
    suspend fun findAllByStoredSearch(id: ReleaseSearchId): List<WantedItemRow> =
        db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.STORED_SEARCH_ID.eq(id)).awaitInto()

    /**
     * Those that a person wants to be searched, and monitored ones whose next search is due. The ones that weren't searched for
     * the longest time come first.
     */
    suspend fun findDue(now: Instant): List<WantedItemRow> {
        // One query for both would read all items.
        val requested = db.selectFrom(WANTED_ITEM).where(WANTED_ITEM.SEARCH_REQUESTED_AT.isNotNull).awaitInto<WantedItemRow>()
        val planned = db
            .selectFrom(WANTED_ITEM)
            .where(isSearchedItem(), WANTED_ITEM.NEXT_SEARCH_AT.le(now))
            .awaitInto<WantedItemRow>()
        return (requested + planned)
            .distinctBy { it.versionId to it.metadataId }
            .sortedWith(compareBy({ it.lastSearchAt }, { it.nextSearchAt }, { it.metadataId.value }))
    }

    /** When the next one is due that nobody has asked for. */
    suspend fun findNextSearchTime(): Instant? =
        db
            .select(WANTED_ITEM.NEXT_SEARCH_AT)
            .from(WANTED_ITEM)
            .where(isSearchedItem(), WANTED_ITEM.NEXT_SEARCH_AT.isNotNull)
            .orderBy(WANTED_ITEM.NEXT_SEARCH_AT)
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()

    /**
     * The movies, and the shows of the episodes, whose files aren't replaced anymore since a while ago. Each time is only given once, so
     * whoever asks has to find out what is searched from then on.
     */
    suspend fun takeImproved(now: Instant): Set<MetadataId> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val titleIds = tx
                .selectDistinct(WANTED_VERSION.METADATA_ID)
                .from(WANTED_ITEM)
                .join(WANTED_VERSION)
                .on(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID))
                .where(WANTED_ITEM.IMPROVES_UNTIL.le(now))
                .awaitInto<MetadataId>()
                .toSet()
            if (titleIds.isNotEmpty()) {
                tx
                    .update(WANTED_ITEM)
                    .setNull(WANTED_ITEM.IMPROVES_UNTIL)
                    .where(WANTED_ITEM.IMPROVES_UNTIL.le(now))
                    .awaitFirstOrNull()
            }
            titleIds
        }

    /** The movies and shows with a file that can be replaced by a better one, which got it or allowed that after the given time. */
    suspend fun findImprovableSince(time: Instant): Set<MetadataId> =
        db
            .selectDistinct(WANTED_VERSION.METADATA_ID)
            .from(WANTED_VERSION)
            .where(
                exists(
                    selectOne()
                        .from(WANTED_ITEM)
                        .where(
                            WANTED_ITEM.VERSION_ID.eq(WANTED_VERSION.ID),
                            WANTED_ITEM.FILE_STATE.eq(WantedFileState.BELOW_TARGET),
                            WANTED_ITEM.IMPROVES_UNTIL.isNotNull,
                        ),
                ),
                exists(
                    selectOne()
                        .from(MEDIA_LINK_RELEASE)
                        .where(MEDIA_LINK_RELEASE.VERSION_ID.eq(WANTED_VERSION.ID), MEDIA_LINK_RELEASE.IMPORTED_AT.ge(time)),
                ).or(
                    exists(
                        selectOne()
                            .from(WANTED_TITLE)
                            .where(
                                WANTED_TITLE.METADATA_ID.eq(WANTED_VERSION.METADATA_ID),
                                WANTED_TITLE.REPLACES_OWN_FILES.isTrue,
                                WANTED_TITLE.REPLACES_OWN_FILES_AT.ge(time),
                            ),
                    ),
                ),
            ).awaitInto<MetadataId>()
            .toSet()

    /** Those that are there already stay as they are. */
    suspend fun add(items: Collection<WantedItemRow>) {
        db.transactionCoroutine { configuration -> items.forEach { configuration.dsl().addItem(it) } }
    }

    /** Adds or replaces them, in one transaction. */
    suspend fun save(items: Collection<WantedItemRow>) {
        db.transactionCoroutine { configuration -> items.forEach { configuration.dsl().saveItem(it) } }
    }

    /**
     * Changes an item with its present values.
     *
     * @return null when it doesn't exist.
     */
    suspend fun update(
        versionId: WantedVersionId,
        metadataId: MetadataId,
        change: (WantedItemRow) -> WantedItemRow,
    ): WantedItemRow? =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.selectFrom(WANTED_ITEM).where(isItem(versionId, metadataId)).awaitFirstOrNullInto<WantedItemRow>()
                ?: return@transactionCoroutine null
            tx.saveItems(versionId, listOf(present), emptyList(), change).single()
        }

    /** The same for all items of a version, in one transaction. */
    suspend fun updateAll(
        versionId: WantedVersionId,
        change: (WantedItemRow) -> WantedItemRow,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.selectFrom(WANTED_ITEM).where(WANTED_ITEM.VERSION_ID.eq(versionId)).awaitInto<WantedItemRow>()
            tx.saveItems(versionId, present, emptyList(), change)
        }
    }

    /** Like [updateAll], and adds those of [added] that aren't there yet. */
    suspend fun saveEpisodes(
        versionId: WantedVersionId,
        added: Collection<WantedItemRow>,
        change: (WantedItemRow) -> WantedItemRow,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.selectFrom(WANTED_ITEM).where(WANTED_ITEM.VERSION_ID.eq(versionId)).awaitInto<WantedItemRow>()
            tx.saveItems(versionId, present, added, change)
        }
    }

    /**
     * A file belongs to the version of [release] from then on, unless it has another one that still exists. What is known about
     * the file stays.
     */
    suspend fun bindFile(release: MediaLinkReleaseRow) = bindFiles(listOf(release))

    /** The same for many files, in one transaction. */
    suspend fun bindFiles(releases: Collection<MediaLinkReleaseRow>) {
        if (releases.isEmpty()) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            releases.forEach { release ->
                val versionId = tx.findFileVersion(release.mediaLinkId)
                val hasVersion = versionId != null && tx.fetchCountAsync(WANTED_VERSION, WANTED_VERSION.ID.eq(versionId)) > 0
                if (!hasVersion) tx.saveFileVersion(release)
            }
        }
    }

    /**
     * The same for the file that a person has chosen. It's the only one of the version for its movie or episodes then, and isn't
     * replaced by itself.
     *
     * @param itemId the movie or episode that it was chosen for.
     * @return episodes that would lose their file, as another one has them together with those of the chosen one. Nothing changes then.
     */
    suspend fun chooseFile(
        itemId: MetadataId,
        release: MediaLinkReleaseRow,
    ): List<MetadataId> {
        val versionId = requireNotNull(release.versionId)
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isOther = MEDIA_LINK_RELEASE.VERSION_ID.eq(versionId).and(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.ne(release.mediaLinkId))
            val isMovie = tx.findTitle(versionId) == itemId
            val chosen = if (isMovie) setOf(itemId) else tx.findEpisodes(release.mediaLinkId) + itemId
            val replaced = tx
                .select(MEDIA_LINK_RELEASE.MEDIA_LINK_ID)
                .from(MEDIA_LINK_RELEASE)
                .where(isOther)
                .awaitInto<MediaLinkId>()
                .filter { isMovie || tx.findEpisodes(it).any(chosen::contains) }
            if (!isMovie) {
                val others = replaced.filter { tx.isPresent(it) }.flatMap { tx.findEpisodes(it) }.toSet() - chosen
                if (others.isNotEmpty()) return@transactionCoroutine others.toList()
            }
            replaced.chunked(WANTED_QUERY_IDS).forEach { ids ->
                tx
                    .update(MEDIA_LINK_RELEASE)
                    .setNull(MEDIA_LINK_RELEASE.VERSION_ID)
                    .where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.`in`(ids))
                    .awaitFirstOrNull()
            }
            tx.saveFileVersion(release)
            chosen.forEach { tx.keepFile(versionId, it) }
            emptyList()
        }
    }

    private suspend fun DSLContext.findTitle(versionId: WantedVersionId): MetadataId? =
        select(WANTED_VERSION.METADATA_ID)
            .from(WANTED_VERSION)
            .where(WANTED_VERSION.ID.eq(versionId))
            .awaitFirstOrNull()
            ?.value1()

    private suspend fun DSLContext.findEpisodes(id: MediaLinkId): Set<MetadataId> {
        val first = select(MEDIA_LINK.METADATA_ID)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(id))
            .awaitFirstOrNull()
            ?.value1()
        val all = select(MEDIA_LINK_EPISODE.METADATA_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(id))
            .awaitInto<MetadataId>()
        return setOfNotNull(first) + all
    }

    private suspend fun DSLContext.isPresent(id: MediaLinkId): Boolean =
        fetchCountAsync(MEDIA_LINK, MEDIA_LINK.ID.eq(id), MEDIA_LINK.MISSING_SINCE.isNull) > 0

    /**
     * The present file of these versions isn't replaced by itself anymore.
     *
     * @return those that have changed.
     */
    suspend fun keepFiles(
        versionIds: Collection<WantedVersionId>,
        metadataId: MetadataId,
    ): List<WantedVersionId> =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            versionIds
                .filterNot { id ->
                    val present = tx.selectFrom(WANTED_ITEM).where(isItem(id, metadataId)).awaitFirstOrNullInto<WantedItemRow>()
                    present?.keepsFile == true
                }.onEach { tx.keepFile(it, metadataId) }
        }

    private suspend fun DSLContext.keepFile(
        versionId: WantedVersionId,
        metadataId: MetadataId,
    ) {
        // The rest is found out later, nothing is searched without a date.
        addItem(
            WantedItemRow(
                versionId = versionId,
                metadataId = metadataId,
                availabilityBasis = AvailabilityBasis.NO_DATE,
                fileState = WantedFileState.NONE,
                keepsFile = true,
                // An episode isn't searched before the choices of its show say so.
                isMonitored = findTitle(versionId) == metadataId,
            ),
        )
        update(WANTED_ITEM).set(WANTED_ITEM.KEEPS_FILE, true).where(isItem(versionId, metadataId)).awaitFirstOrNull()
    }

    private suspend fun DSLContext.findFileVersion(id: MediaLinkId): WantedVersionId? =
        select(MEDIA_LINK_RELEASE.VERSION_ID)
            .from(MEDIA_LINK_RELEASE)
            .where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(id))
            .awaitFirstOrNull()
            ?.value1()

    private suspend fun DSLContext.saveFileVersion(release: MediaLinkReleaseRow) {
        insertInto(MEDIA_LINK_RELEASE)
            .set(MediaLinkReleaseRecord(release))
            .onConflict(MEDIA_LINK_RELEASE.MEDIA_LINK_ID)
            .doUpdate()
            .set(MEDIA_LINK_RELEASE.VERSION_ID, release.versionId)
            .awaitFirstOrNull()
    }

    private fun isItem(
        versionId: WantedVersionId,
        metadataId: MetadataId,
    ): Condition = WANTED_ITEM.VERSION_ID.eq(versionId).and(WANTED_ITEM.METADATA_ID.eq(metadataId))
}

/** Why something is only suggested that came out before somebody wanted it. */
private val REASONS_OF_OLD = setOf(SuggestReason.EXISTING, SuggestReason.ADDED_LATER)

private val STATES_WITHOUT_FILE = setOf(WantedFileState.NONE, WantedFileState.GONE)

/**
 * Like [saveChanges], and adds those of [added] that aren't there yet. A request can have ended since a change was worked out, so an item
 * only gets a grant that is still there.
 *
 * @return all of them as they are now.
 */
internal suspend fun DSLContext.saveItems(
    versionId: WantedVersionId,
    present: List<WantedItemRow>,
    added: Collection<WantedItemRow>,
    change: (WantedItemRow) -> WantedItemRow,
): List<WantedItemRow> {
    val changes = present.map { it to change(it).copy(versionId = versionId, metadataId = it.metadataId) } +
        added.map { null to it.copy(versionId = versionId) }
    val hasNewGrant = changes.any { (old, new) -> new.requestGrantedAt.let { it != null && it != old?.requestGrantedAt } }
    val grants = if (hasNewGrant) findGrantTimes(versionId) else emptySet()
    val checked = changes.map { (old, new) ->
        val isKnown = new.requestGrantedAt.let { it == null || it == old?.requestGrantedAt || it in grants }
        old to if (isKnown) new else new.copy(requestGrantedAt = old?.requestGrantedAt)
    }
    val (later, now) = checked.partition { (_, new) -> new.requestGrantedAt != null && new.suggestsBecause in REASONS_OF_OLD }
    val arrived = now.filter { (old, new) ->
        old?.requestGrantedAt != null && new.requestGrantedAt == null && new.suggestsBecause == null &&
            new.fileState !in STATES_WITHOUT_FILE
    }
    val heldBack = if (arrived.isEmpty()) emptyMap() else takeHeldBack(versionId, arrived.map { (_, new) -> new.metadataId }.toSet())
    val present = now.map { (old, new) -> old to (heldBack[new.metadataId]?.let { new.copy(suggestsBecause = it) } ?: new) }
    val all = present + later.map { (old, new) -> old to new.copy(suggestsBecause = null) }
    all.forEach { (old, new) ->
        when {
            old == null -> addItem(new)
            new != old -> saveItem(new)
        }
    }
    if (later.isNotEmpty()) holdBackLater(versionId, later.associate { (_, new) -> new.metadataId to new.suggestsBecause!! })
    return all.map { (_, new) -> new }
}

private suspend fun DSLContext.addItem(item: WantedItemRow) {
    insertInto(WANTED_ITEM).set(WantedItemRecord(item)).onConflictDoNothing().awaitFirstOrNull()
}

/** Writes only what [change] makes different. */
internal suspend fun DSLContext.saveChanges(
    items: List<WantedItemRow>,
    change: (WantedItemRow) -> WantedItemRow,
) {
    items.forEach { present ->
        val changed = change(present).copy(versionId = present.versionId, metadataId = present.metadataId)
        if (changed != present) saveItem(changed)
    }
}

internal suspend fun DSLContext.saveItem(item: WantedItemRow) {
    val record = WantedItemRecord(item)
    insertInto(WANTED_ITEM)
        .set(record)
        .onConflict(WANTED_ITEM.VERSION_ID, WANTED_ITEM.METADATA_ID)
        .doUpdate()
        .set(record)
        .awaitFirstOrNull()
}
