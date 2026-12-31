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
package anystream.acquisition.wanted

import anystream.acquisition.SecretStore
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.SearchedRelease
import anystream.acquisition.search.hasThanked
import anystream.acquisition.search.toLocation
import anystream.acquisition.search.toRows
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchRow
import anystream.models.RequestPurpose
import anystream.models.StoredSearchPurpose
import anystream.models.WantedItemRow
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionRow
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Instant

private const val KEPT_RELEASES = 50

/** Releases that are kept for wanted movies and episodes, because they wait for something or for a person. */
@SingleIn(ServerScope::class)
@Inject
class StoredReleases(
    private val storedDao: StoredReleaseDao,
    private val searchDao: ReleaseSearchDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val providers: ReleaseProviders,
    private val secrets: SecretStore,
) {
    /** Of the movies and shows whose releases are decided about. Not those of the imports, which can take long. */
    internal val locks = TitleLocks()
    private val changeFlow = MutableSharedFlow<MetadataId>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The movies and shows whose stored releases have changed. */
    val changes: SharedFlow<MetadataId> = changeFlow.asSharedFlow()

    internal fun reportChange(titleId: MetadataId) {
        changeFlow.tryEmit(titleId)
    }

    internal suspend fun findGroup(id: ReleaseSearchId): WantedGroup? {
        val items = itemDao.findAllByStoredSearch(id).ifEmpty { return null }
        val version = wantedDao.findVersion(items.first().versionId) ?: return null
        return WantedGroup(version, items.filter { it.versionId == version.id }, searchDao.find(id) ?: return null)
    }

    internal suspend fun find(id: ReleaseSearchId): ReleaseSearchRow? = searchDao.find(id)

    internal suspend fun findItems(version: WantedVersionRow): List<WantedItemRow> = itemDao.findByVersions(listOf(version.id))

    internal suspend fun findItems(
        version: WantedVersionRow,
        ids: Set<MetadataId>,
    ): List<WantedItemRow> = if (ids.isEmpty()) emptyList() else findItems(version).filter { it.metadataId in ids }

    /** Without those of sites that are off. */
    internal suspend fun load(
        stored: ReleaseSearchRow,
        purpose: RequestPurpose = RequestPurpose.PLANNED,
    ): List<LocatedRelease> {
        val rows = searchDao.findResults(stored.id)
        val sites = rows
            .map { it.providerId }
            .distinct()
            .mapNotNull { providers.find(it, purpose) }
            .associateBy { it.id }
        return rows.mapNotNull { row -> sites[row.providerId]?.let { row.toLocation(it, secrets) } }
    }

    /** The sites of the [release] that thanks could have been posted at for it, which the server doesn't load it from again. */
    internal suspend fun findThanked(release: SearchedRelease): List<LocatedRelease> = release.locations.filter { providers.hasThanked(it) }

    /** With a refusal when the server has nothing left to load it from: each site wants thanks first or could have got them already. */
    internal suspend fun leaveThankedToPerson(release: SearchedRelease): SearchedRelease {
        val thanked = findThanked(release)
        val isLeft = thanked.isNotEmpty() && release.locations.all { it.rules.needsThanks || it in thanked }
        return if (isLeft && !release.has(RefusalReason.THANKS_NEEDED)) {
            release.withRefusals(release.refusals + Refusal(RefusalReason.THANKS_NEEDED))
        } else {
            release
        }
    }

    /** What was found now together with what was [stored] before. */
    internal suspend fun addTo(
        found: List<LocatedRelease>,
        stored: List<ReleaseSearchRow>,
    ): List<LocatedRelease> {
        val present = found.map { it.providerId to it.match.id }.toSet()
        // The newer one knows the present number of seeders.
        return found + stored.flatMap { load(it) }.filter { (it.providerId to it.match.id) !in present }
    }

    /** What was stored stays for the others. */
    internal suspend fun leave(
        version: WantedVersionRow,
        items: List<WantedItemRow>,
    ) {
        if (items.isEmpty()) return
        storedDao.leave(items.map { it.key })
        reportChange(version.metadataId)
    }

    internal suspend fun forget(group: WantedGroup) {
        if (group.items.any { it.storedSearchId != null }) leave(group.version, group.items)
    }

    internal suspend fun changePurpose(
        group: WantedGroup,
        purpose: StoredSearchPurpose,
        decideAt: Instant?,
    ) {
        storedDao.setPurpose(checkNotNull(group.stored).id, purpose, decideAt)
        reportChange(group.titleId)
    }

    /**
     * People see the first release and decide about the search, so it only keeps its id as long as that's the same one. Nothing is stored
     * of an account that was removed while its releases were decided about.
     */
    internal suspend fun save(
        group: WantedGroup,
        found: OfferedReleases,
        purpose: StoredSearchPurpose,
        decideAt: Instant? = null,
    ) {
        val releases = found.releases.mapNotNull { it.withoutRemovedSites() }.take(KEPT_RELEASES)
        if (releases.isEmpty()) {
            storedDao.leave(group.keys)
            return reportChange(group.titleId)
        }
        val stored = group.stored
        val first = releases.first().locations.map { it.providerId to it.match.id }
        val oldFirst = stored?.let { searchDao.findResults(it.id).firstOrNull() }
        val isSame = oldFirst != null && (oldFirst.providerId to oldFirst.releaseKey) in first
        val search = ReleaseSearchRow(
            id = stored?.id?.takeIf { isSame } ?: ReleaseSearchId(ObjectId.next()),
            metadataId = group.titleId,
            libraryId = group.version.libraryId,
            versionId = group.version.id,
            itemIds = group.itemIds,
            keepsOthers = false,
            userId = found.userId,
            searchedAt = found.searchedAt,
            purpose = purpose,
            chosenBy = found.chosenBy,
            foundAt = found.foundAt,
            decideAt = decideAt,
        )
        storedDao.save(group.keys, search, releases.toRows(search.id, secrets).take(KEPT_RELEASES))
        // One was removed at the same time.
        if (releases.any { it.withoutRemovedSites() !== it }) return save(group, found, purpose, decideAt)
        if (purpose == StoredSearchPurpose.WAITING && releases.first().has(RefusalReason.UNKNOWN_FILE)) {
            // Somebody has to do something about it, so it's told.
            for (item in group.items) {
                itemDao.update(item.versionId, item.metadataId) {
                    val seenCount = it.lastResult?.seenCount ?: releases.size
                    it.copy(
                        lastResult = WantedSearchResult(seenCount, RefusalReason.UNKNOWN_FILE, isSeason = it.lastResult?.isSeason == true),
                    )
                }
            }
        }
        reportChange(group.titleId)
    }

    /** Null when nothing is left. */
    private fun SearchedRelease.withoutRemovedSites(): SearchedRelease? {
        val left = locations.filterNot { providers.isRemoved(it.providerId) }
        return when {
            left.size == locations.size -> this
            left.isEmpty() -> null
            else -> withRefusals(refusals, left)
        }
    }
}
