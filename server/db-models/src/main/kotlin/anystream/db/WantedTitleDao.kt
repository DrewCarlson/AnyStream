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

import anystream.db.tables.records.WantedTitleRecord
import anystream.db.tables.records.WantedVersionRecord
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.RELEASE_SEARCH
import anystream.db.tables.references.SHOW_ORDER
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_TITLE
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.LibraryId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.QualityProfileId
import anystream.models.ReleaseSearchId
import anystream.models.ShowStatus
import anystream.models.StoredSearchPurpose
import anystream.models.SuggestReason
import anystream.models.TitleAvailability
import anystream.models.WantedItemRow
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.value
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** A version that was searched since then keeps its plan when it's monitored again. */
private val SEARCHED_RECENTLY = 30.days

/** @property versions the oldest first, never empty. */
data class WantedTitle(
    val title: WantedTitleRow,
    val versions: List<WantedVersionRow>,
)

/** What is needed of an episode to decide about it, as a show can have a thousand of them. */
class WantedEpisode(
    val id: MetadataId,
    val showId: MetadataId,
    val season: Int?,
    val number: Int?,
    val title: String?,
    val runtime: Duration?,
    val airsAt: Instant?,
)

/** The movies and shows that the server downloads, and in which versions. */
@SingleIn(ServerScope::class)
@Inject
class WantedTitleDao(
    private val db: DSLContext,
) {
    /** Limited users only get the versions in their libraries, and null when there is none. */
    suspend fun find(
        metadataId: MetadataId,
        access: ContentAccess = ContentAccess.All,
    ): WantedTitle? = findAll(listOf(metadataId), access).firstOrNull()

    suspend fun findAll(
        metadataIds: Collection<MetadataId>,
        access: ContentAccess = ContentAccess.All,
    ): List<WantedTitle> = metadataIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids -> findAll(access) { it.`in`(ids) } }

    /** Movies and shows, also those that aren't monitored. */
    suspend fun findAllWanted(access: ContentAccess = ContentAccess.All): List<WantedTitle> = findAll(access) { noCondition() }

    /** All that are wanted, also those that aren't monitored. */
    suspend fun findMovies(access: ContentAccess = ContentAccess.All): List<WantedTitle> =
        findAll(access) { it.`in`(select(METADATA.ID).from(METADATA).where(METADATA.MEDIA_TYPE.eq(MediaType.MOVIE))) }

    private suspend fun findAll(
        access: ContentAccess,
        isTitle: (Field<MetadataId?>) -> Condition,
    ): List<WantedTitle> {
        val versions = db
            .selectFrom(WANTED_VERSION)
            .where(
                isTitle(WANTED_VERSION.METADATA_ID),
                access.allowsDownload(WANTED_VERSION.LIBRARY_ID, WANTED_VERSION.METADATA_ID),
            ).awaitInto<WantedVersionRow>()
            .sortedBy { it.createdAt }
            .groupBy { it.metadataId }
        return db
            .selectFrom(WANTED_TITLE)
            .where(isTitle(WANTED_TITLE.METADATA_ID))
            .awaitInto<WantedTitleRow>()
            .mapNotNull { title -> versions[title.metadataId]?.let { WantedTitle(title, it) } }
    }

    /** The movies and shows that these movies, shows, seasons and episodes belong to. Ids that nobody knows stay. */
    suspend fun findTitleIds(ids: Collection<MetadataId>): Set<MetadataId> {
        val distinct = ids.toSet()
        val roots = distinct
            .chunked(WANTED_QUERY_IDS)
            .flatMap { some ->
                db
                    .select(METADATA.ID, METADATA.ROOT_ID)
                    .from(METADATA)
                    .where(METADATA.ID.`in`(some), METADATA.ROOT_ID.isNotNull)
                    .fetchAsync()
                    .await()
                    .map { record -> record.value1()!! to record.value2()!! }
            }.toMap()
        return distinct.mapTo(LinkedHashSet()) { roots[it] ?: it }
    }

    /** Whether the metadata says that no more episodes of the show follow. */
    suspend fun hasEnded(showId: MetadataId): Boolean =
        db.fetchCountAsync(METADATA, METADATA.ID.eq(showId), METADATA.SHOW_STATUS.eq(ShowStatus.ENDED)) > 0

    /** All of these shows, sorted by their seasons and numbers. */
    suspend fun findEpisodes(showIds: Collection<MetadataId>): List<WantedEpisode> =
        showIds.distinct().chunked(WANTED_QUERY_IDS).flatMap { ids ->
            db
                .select(
                    METADATA.ID,
                    METADATA.ROOT_ID,
                    METADATA.PARENT_INDEX,
                    METADATA.INDEX,
                    METADATA.TITLE,
                    METADATA.RUNTIME,
                    METADATA.FIRST_AVAILABLE_AT,
                ).from(METADATA)
                .where(METADATA.ROOT_ID.`in`(ids), METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
                .orderBy(METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.ID)
                .fetchAsync()
                .await()
                .map { record ->
                    WantedEpisode(
                        id = record.value1()!!,
                        showId = record.value2()!!,
                        season = record.value3(),
                        number = record.value4(),
                        title = record.value5(),
                        runtime = record.value6(),
                        airsAt = record.value7(),
                    )
                }
        }

    /** Of these movies and the episodes of these shows. An episode without one gets the usual one of its show, and 0 is none. */
    suspend fun findRuntimes(titleIds: Collection<MetadataId>): Map<MetadataId, Duration> =
        titleIds
            .distinct()
            .chunked(WANTED_QUERY_IDS)
            .flatMap { ids ->
                val show = METADATA.`as`("show")
                db
                    .select(METADATA.ID, METADATA.RUNTIME, show.RUNTIME)
                    .from(METADATA)
                    .leftJoin(show)
                    .on(show.ID.eq(METADATA.ROOT_ID))
                    .where(METADATA.ID.`in`(ids).or(METADATA.ROOT_ID.`in`(ids).and(METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))))
                    .fetchAsync()
                    .await()
                    .mapNotNull { record ->
                        val runtime = listOfNotNull(record.value2(), record.value3()).firstOrNull(Duration::isPositive)
                        runtime?.let { record.value1()!! to it }
                    }
            }.toMap()

    /** The orders that the seasons of these shows have, without those in the usual one. */
    suspend fun findAppliedOrders(showIds: Collection<MetadataId>): Map<MetadataId, String> =
        showIds
            .distinct()
            .chunked(WANTED_QUERY_IDS)
            .flatMap { ids ->
                db
                    .select(SHOW_ORDER.METADATA_ID, SHOW_ORDER.APPLIED_ORDER)
                    .from(SHOW_ORDER)
                    .where(SHOW_ORDER.METADATA_ID.`in`(ids), SHOW_ORDER.APPLIED_ORDER.isNotNull)
                    .fetchAsync()
                    .await()
                    .map { record -> record.value1()!! to record.value2()!! }
            }.toMap()

    /** See [MonitoringChoiceDao.findAll]. */
    suspend fun findChoices(showIds: Collection<MetadataId>): Map<MetadataId, StoredChoices> = MonitoringChoiceDao(db).findAll(showIds)

    suspend fun findVersion(id: WantedVersionId): WantedVersionRow? =
        db.selectFrom(WANTED_VERSION).where(WANTED_VERSION.ID.eq(id)).awaitFirstOrNullInto()

    suspend fun findVersions(ids: Collection<WantedVersionId>): List<WantedVersionRow> =
        ids.distinct().chunked(WANTED_QUERY_IDS).flatMap { chunk ->
            db.selectFrom(WANTED_VERSION).where(WANTED_VERSION.ID.`in`(chunk)).awaitInto<WantedVersionRow>()
        }

    /** Those that were added together with one of these, like a copy in 4K. */
    suspend fun findSecondVersions(ids: Collection<WantedVersionId>): List<WantedVersionRow> =
        ids.distinct().chunked(WANTED_QUERY_IDS).flatMap { chunk ->
            db.selectFrom(WANTED_VERSION).where(WANTED_VERSION.FOLLOWS_ID.`in`(chunk)).awaitInto<WantedVersionRow>()
        }

    /**
     * Those that nobody has wanted yet and that have no file, so that they can get a second version. Trailers and other
     * extras don't count, but files that are missing at the moment do, as they can come back.
     */
    suspend fun findNew(ids: Collection<MetadataId>): Set<MetadataId> {
        val present = ids.distinct().chunked(WANTED_QUERY_IDS).flatMap { some ->
            val isTitle = MEDIA_LINK.METADATA_ID.`in`(some).or(MEDIA_LINK.ROOT_METADATA_ID.`in`(some))
            val withFile = db
                .select(MEDIA_LINK.METADATA_ID, MEDIA_LINK.ROOT_METADATA_ID)
                .from(MEDIA_LINK)
                .where(isTitle, MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO), MEDIA_LINK.EXTRA_TYPE.isNull)
                .fetchAsync()
                .await()
                .flatMap { listOfNotNull(it.value1(), it.value2()) }
            val wanted = db
                .select(WANTED_TITLE.METADATA_ID)
                .from(WANTED_TITLE)
                .where(WANTED_TITLE.METADATA_ID.`in`(some))
                .awaitInto<MetadataId>()
            withFile + wanted
        }
        return ids.toSet() - present.toSet()
    }

    /**
     * Adds the title when it isn't wanted yet, and the version when the title has none in its library.
     *
     * @return the version of that library.
     */
    suspend fun add(
        title: WantedTitleRow,
        version: WantedVersionRow,
    ): WantedVersionRow =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.addTitle(title)
            val present = tx
                .selectFrom(WANTED_VERSION)
                .where(WANTED_VERSION.METADATA_ID.eq(title.metadataId), WANTED_VERSION.LIBRARY_ID.eq(version.libraryId))
                .awaitInto<WantedVersionRow>()
                .minByOrNull { it.createdAt }
            if (present != null) return@transactionCoroutine present
            tx.insertInto(WANTED_VERSION).set(WantedVersionRecord(version)).awaitFirstOrNull()
            version
        }

    /** Like [add], but the title gets the version even when it has another one in the same library. */
    suspend fun addVersion(
        title: WantedTitleRow,
        version: WantedVersionRow,
    ): WantedVersionRow =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.addTitle(title)
            tx.insertInto(WANTED_VERSION).set(WantedVersionRecord(version)).awaitFirstOrNull()
            version
        }

    private suspend fun DSLContext.addTitle(title: WantedTitleRow) {
        insertInto(WANTED_TITLE).set(WantedTitleRecord(title)).onConflictDoNothing().awaitFirstOrNull()
    }

    /**
     * Whether files are replaced that the server didn't download. The time stays when that was already so.
     *
     * @return false when it isn't wanted.
     */
    suspend fun setReplacesOwnFiles(
        metadataId: MetadataId,
        replacesOwnFiles: Boolean,
        now: Instant = Clock.System.now(),
    ): Boolean {
        val time = value(now.takeIf { replacesOwnFiles }, WANTED_TITLE.REPLACES_OWN_FILES_AT)
        return db
            .update(WANTED_TITLE)
            .set(WANTED_TITLE.REPLACES_OWN_FILES, replacesOwnFiles)
            .set(WANTED_TITLE.REPLACES_OWN_FILES_AT, if (replacesOwnFiles) coalesce(WANTED_TITLE.REPLACES_OWN_FILES_AT, time) else time)
            .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull() == 1
    }

    /**
     * Everything but what [setReplacesOwnFiles] sets, as the title can have been read before somebody turned that off.
     *
     * @return false when it isn't wanted.
     */
    suspend fun update(title: WantedTitleRow): Boolean =
        db
            .update(WANTED_TITLE)
            .set(
                WantedTitleRecord(title).apply {
                    reset(WANTED_TITLE.REPLACES_OWN_FILES)
                    reset(WANTED_TITLE.REPLACES_OWN_FILES_AT)
                },
            ).where(WANTED_TITLE.METADATA_ID.eq(title.metadataId))
            .awaitFirstOrNull() == 1

    /**
     * The episode order that releases of the show use from now on.
     *
     * @return false when it isn't wanted.
     */
    suspend fun setConfirmedOrder(
        metadataId: MetadataId,
        order: String,
    ): Boolean =
        db
            .update(WANTED_TITLE)
            .set(WANTED_TITLE.CONFIRMED_ORDER, order)
            .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull() == 1

    /**
     * Whether sites have another show with the same name.
     *
     * @return false when it isn't wanted.
     */
    suspend fun setNamesake(
        metadataId: MetadataId,
        namesake: Namesake,
    ): Boolean =
        db
            .update(WANTED_TITLE)
            .set(WANTED_TITLE.NAMESAKE, namesake)
            .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull() == 1

    /**
     * Makes these the only versions of the title. Those that stay keep their time and folder, unless they move into another
     * library or folder, the program that takes care of them, and what only [turnOn] sets. Whether they're monitored changes like in
     * [setMonitored].
     */
    suspend fun saveVersions(
        metadataId: MetadataId,
        versions: List<WantedVersionRow>,
        now: Instant = Clock.System.now(),
    ) {
        require(versions.isNotEmpty())
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx
                .selectFrom(WANTED_VERSION)
                .where(WANTED_VERSION.METADATA_ID.eq(metadataId))
                .awaitInto<WantedVersionRow>()
                .associateBy { it.id }
            tx
                .deleteFrom(WANTED_VERSION)
                .where(WANTED_VERSION.METADATA_ID.eq(metadataId), WANTED_VERSION.ID.notIn(versions.map { it.id }))
                .awaitFirstOrNull()
            val left = versions.map { it.id }.toSet()
            versions.forEach { version ->
                val old = present[version.id]
                if (old == null) {
                    tx.insertInto(WANTED_VERSION).set(WantedVersionRecord(version.copy(metadataId = metadataId))).awaitFirstOrNull()
                } else {
                    val hasMoved = old.libraryId != version.libraryId || old.directoryId != version.directoryId
                    val changed = version.copy(
                        metadataId = metadataId,
                        createdAt = old.createdAt,
                        folder = if (hasMoved) version.folder else version.folder ?: old.folder,
                        managedBy = old.managedBy,
                        followsId = old.followsId?.takeIf { it in left },
                        isMonitored = old.isMonitored,
                        monitoredAt = old.monitoredAt,
                        takesOldUntil = old.takesOldUntil,
                    )
                    tx
                        .update(WANTED_VERSION)
                        .set(WantedVersionRecord(changed))
                        .where(WANTED_VERSION.ID.eq(version.id))
                        .awaitFirstOrNull()
                }
            }
            val (monitored, others) = versions.filter { it.id in present }.partition { it.isMonitored == true }
            tx.changeMonitoring(monitored.map { it.id }, true, now)
            tx.changeMonitoring(others.map { it.id }, false, now)
        }
    }

    /**
     * Whether the server looks for them by itself. Turning it on again after a short time doesn't repeat the searches of new
     * titles, but what was cancelled or failed before doesn't count anymore. Turning it off also ends what a person has asked
     * for with "Search now", and what requests let the server download.
     */
    suspend fun setMonitored(
        ids: Collection<WantedVersionId>,
        isMonitored: Boolean,
        now: Instant,
    ) = db.transactionCoroutine { configuration ->
        val tx = configuration.dsl()
        tx.changeMonitoring(ids, isMonitored, now)
        // Also of those that weren't monitored.
        if (!isMonitored) tx.forgetRequests(ids)
    }

    /**
     * Changes many at once, what is null stays.
     *
     * @param titleIds whose [availability] is changed.
     */
    suspend fun changeAll(
        ids: Collection<WantedVersionId>,
        titleIds: Collection<MetadataId>,
        isMonitored: Boolean?,
        qualityProfileId: QualityProfileId?,
        availability: TitleAvailability?,
        now: Instant,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            if (qualityProfileId != null) {
                tx
                    .update(WANTED_VERSION)
                    .set(WANTED_VERSION.QUALITY_PROFILE_ID, qualityProfileId)
                    .where(WANTED_VERSION.ID.`in`(ids))
                    .awaitFirstOrNull()
            }
            if (availability != null) {
                tx
                    .update(WANTED_TITLE)
                    .set(WANTED_TITLE.AVAILABILITY, availability)
                    .where(WANTED_TITLE.METADATA_ID.`in`(titleIds))
                    .awaitFirstOrNull()
            }
            if (isMonitored != null) tx.changeMonitoring(ids, isMonitored, now)
            if (isMonitored == false) tx.forgetRequests(ids)
        }
    }

    private suspend fun DSLContext.changeMonitoring(
        ids: Collection<WantedVersionId>,
        isMonitored: Boolean,
        now: Instant,
    ) {
        val changed = select(WANTED_VERSION.ID)
            .from(WANTED_VERSION)
            .where(WANTED_VERSION.ID.`in`(ids), WANTED_VERSION.IS_MONITORED.ne(isMonitored))
            .awaitInto<WantedVersionId>()
        if (changed.isEmpty()) return
        if (isMonitored) {
            val wasSearched = select(WANTED_ITEM.VERSION_ID)
                .from(WANTED_ITEM)
                .where(WANTED_ITEM.VERSION_ID.`in`(changed), WANTED_ITEM.LAST_SEARCH_AT.gt(now - SEARCHED_RECENTLY))
            update(WANTED_VERSION)
                .set(WANTED_VERSION.MONITORED_AT, now)
                .where(WANTED_VERSION.ID.`in`(changed), WANTED_VERSION.MONITORED_AT.isNull.or(WANTED_VERSION.ID.notIn(wasSearched)))
                .awaitFirstOrNull()
            update(WANTED_ITEM)
                .setNull(WANTED_ITEM.SUGGESTS_BECAUSE)
                .set(WANTED_ITEM.ATTEMPTS_RESET_AT, now)
                .where(
                    WANTED_ITEM.VERSION_ID.`in`(changed),
                    WANTED_ITEM.SUGGESTS_BECAUSE.`in`(SuggestReason.CANCELLED, SuggestReason.TOO_MANY_ATTEMPTS),
                ).awaitFirstOrNull()
        } else {
            forgetRequests(changed)
        }
        update(WANTED_VERSION).set(WANTED_VERSION.IS_MONITORED, isMonitored).where(WANTED_VERSION.ID.`in`(changed)).awaitFirstOrNull()
    }

    /**
     * Turns on a show, or a part of it, together with everything that decides what is searched then. Nothing in between can be seen by
     * others.
     *
     * @param versionIds that are monitored from now on, also those that are already. Empty when only the [choices] turn something on.
     * @param takesOldUntil of these versions, null when only what airs from now on is wanted.
     * @param changeItem gets each item of all versions, with the versions as they are then. Rows that are missing aren't created.
     * @return false when the show isn't wanted. Nothing changes then.
     */
    suspend fun turnOn(
        metadataId: MetadataId,
        versionIds: Collection<WantedVersionId>,
        now: Instant,
        takesOldUntil: Instant? = null,
        choices: MonitoringChange = MonitoringChange(),
        changeTitle: (WantedTitleRow) -> WantedTitleRow = { it },
        changeItem: (WantedVersionRow, WantedItemRow) -> WantedItemRow,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val title = tx
                .selectFrom(WANTED_TITLE)
                .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
                .awaitFirstOrNullInto<WantedTitleRow>()
                ?: return@transactionCoroutine false
            val changedTitle = changeTitle(title).copy(metadataId = metadataId)
            if (changedTitle != title) {
                tx
                    .update(WANTED_TITLE)
                    .set(WantedTitleRecord(changedTitle))
                    .where(WANTED_TITLE.METADATA_ID.eq(metadataId))
                    .awaitFirstOrNull()
            }
            tx.changeChoices(metadataId, choices)
            val isTurnedOn = WANTED_VERSION.METADATA_ID.eq(metadataId).and(WANTED_VERSION.ID.`in`(versionIds))
            // Also after a recent search: what has aired while it was off must not look new.
            tx
                .update(WANTED_VERSION)
                .set(WANTED_VERSION.MONITORED_AT, now)
                .where(isTurnedOn, WANTED_VERSION.IS_MONITORED.isFalse)
                .awaitFirstOrNull()
            tx
                .update(WANTED_VERSION)
                .set(WANTED_VERSION.IS_MONITORED, true)
                .set(WANTED_VERSION.TAKES_OLD_UNTIL, takesOldUntil)
                .where(isTurnedOn)
                .awaitFirstOrNull()
            val versions = tx.selectFrom(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.eq(metadataId)).awaitInto<WantedVersionRow>()
            versions.forEach { version ->
                val items = tx.selectFrom(WANTED_ITEM).where(WANTED_ITEM.VERSION_ID.eq(version.id)).awaitInto<WantedItemRow>()
                tx.saveItems(version.id, items, emptyList()) { changeItem(version, it) }
            }
            true
        }

    /**
     * Ends "Search now" for these items, and what waits because of it. Releases that wait for others too only wait for those from
     * then on.
     */
    suspend fun forgetRequests(items: Collection<WantedKey>) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val present = tx.findItems(items)
            present.filter { it.searchRequestedAt != null }.forEach {
                tx
                    .update(WANTED_ITEM)
                    .setNull(WANTED_ITEM.SEARCH_REQUESTED_AT)
                    .setNull(WANTED_ITEM.SEARCH_REQUESTED_BY)
                    .where(WANTED_ITEM.VERSION_ID.eq(it.versionId), WANTED_ITEM.METADATA_ID.eq(it.metadataId))
                    .awaitFirstOrNull()
            }
            val requested = present
                .mapNotNull { it.storedSearchId }
                .distinct()
                .chunked(WANTED_QUERY_IDS)
                .flatMap { ids ->
                    tx
                        .select(RELEASE_SEARCH.ID)
                        .from(RELEASE_SEARCH)
                        .where(
                            RELEASE_SEARCH.ID.`in`(ids),
                            RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.WAITING),
                            RELEASE_SEARCH.CHOSEN_BY.eq(ChosenBy.SEARCH_NOW),
                        ).awaitInto<ReleaseSearchId>()
                }.toSet()
            tx.leaveStoredSearches(present.filter { it.storedSearchId in requested })
        }
    }

    /** What is only suggested for these items is judged again soon, unless it's also suggested for others. */
    suspend fun decideAgain(
        items: Collection<WantedKey>,
        now: Instant,
    ) {
        val keys = items.toSet()
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val stored = tx.findItems(keys).mapNotNull { it.storedSearchId }.distinct()
            stored.chunked(WANTED_QUERY_IDS).forEach { ids ->
                val shared = tx
                    .selectFrom(WANTED_ITEM)
                    .where(WANTED_ITEM.STORED_SEARCH_ID.`in`(ids))
                    .awaitInto<WantedItemRow>()
                    .filter { it.key !in keys }
                    .mapNotNull { it.storedSearchId }
                    .toSet()
                tx
                    .update(RELEASE_SEARCH)
                    .set(RELEASE_SEARCH.PURPOSE, StoredSearchPurpose.WAITING)
                    .set(RELEASE_SEARCH.DECIDE_AT, now)
                    .where(RELEASE_SEARCH.ID.`in`(ids - shared), RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.SUGGESTED))
                    .awaitFirstOrNull()
            }
        }
    }

    /** "Search now", and what users have requested. */
    private suspend fun DSLContext.forgetRequests(ids: Collection<WantedVersionId>) {
        endGrantsOfVersions(ids)
        update(WANTED_ITEM)
            .setNull(WANTED_ITEM.SEARCH_REQUESTED_AT)
            .setNull(WANTED_ITEM.SEARCH_REQUESTED_BY)
            .where(WANTED_ITEM.VERSION_ID.`in`(ids))
            .awaitFirstOrNull()
        deleteFrom(RELEASE_SEARCH)
            .where(
                RELEASE_SEARCH.VERSION_ID.`in`(ids),
                RELEASE_SEARCH.PURPOSE.eq(StoredSearchPurpose.WAITING),
                RELEASE_SEARCH.CHOSEN_BY.eq(ChosenBy.SEARCH_NOW),
            ).awaitFirstOrNull()
    }

    /** The folder of the title was named. Doesn't change one that has a name. */
    suspend fun setFolder(
        id: WantedVersionId,
        folder: String,
    ) {
        db
            .update(WANTED_VERSION)
            .set(WANTED_VERSION.FOLDER, folder)
            .where(WANTED_VERSION.ID.eq(id), WANTED_VERSION.FOLDER.isNull)
            .awaitFirstOrNull()
    }

    /**
     * Its files and downloads stay.
     *
     * @param libraryIds only the versions in these libraries, null for all of them. The title goes with its last one.
     * @return false when it isn't wanted.
     */
    suspend fun delete(
        metadataId: MetadataId,
        libraryIds: Set<LibraryId>? = null,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isInLibrary = libraryIds?.let(WANTED_VERSION.LIBRARY_ID::`in`) ?: noCondition()
            val deleted = tx.deleteFrom(WANTED_VERSION).where(WANTED_VERSION.METADATA_ID.eq(metadataId), isInLibrary).awaitFirstOrNull()
            if (tx.fetchCountAsync(WANTED_VERSION, WANTED_VERSION.METADATA_ID.eq(metadataId)) == 0) {
                tx.deleteFrom(WANTED_TITLE).where(WANTED_TITLE.METADATA_ID.eq(metadataId)).awaitFirstOrNull()
            }
            (deleted ?: 0) > 0
        }
}
