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
package anystream.acquisition.tracking

import anystream.acquisition.decision.toText
import anystream.acquisition.download.toModel
import anystream.acquisition.importing.CopyActivity
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionEntry
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemRow
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.DownloadProtocol
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.LoadingEpisodes
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Usenet downloads can't be stopped anymore once they are repaired and unpacked. */
private val PAUSABLE_USENET_STATES = setOf(
    ClientDownloadState.QUEUED,
    ClientDownloadState.DOWNLOADING,
    ClientDownloadState.CHECKING,
    ClientDownloadState.WAITING_FOR_START,
    ClientDownloadState.PAUSED,
)

/** Describes downloads for the API. */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionInfos(
    private val metadataDao: MetadataDao,
    private val libraryDao: LibraryDao,
    private val wantedDao: WantedTitleDao,
    private val clientDao: DownloadClientDao,
    private val downloads: TrackedDownloads,
    private val copies: CopyActivity,
    private val dao: AcquisitionDao,
) {
    /** With what the clients said the last time, they aren't asked for it. */
    internal suspend fun create(
        entries: List<AcquisitionEntry>,
        blockedReason: AcquisitionReason? = null,
    ): List<AcquisitionInfo> {
        if (entries.isEmpty()) return emptyList()
        val titles = metadataDao
            .findAllByIds(entries.flatMap { entry -> entry.items.map { it.metadataId } }.distinct())
            .associateBy { it.id }
        val libraryNames = libraryDao.fetchLibraries().associate { it.id to it.name }
        val clients = clientDao.findAll().associateBy { it.id }
        val labels = wantedDao
            .findAll(entries.mapNotNull { it.acquisition.metadataId }.distinct())
            .filter { it.versions.size > 1 }
            .flatMap { it.versions }
            .associate { it.id to it.label }
        val otherReleases = findOtherReleases(entries.map { it.acquisition })
        return entries.map { (acquisition, items) ->
            val client = acquisition.clientId?.let(clients::get)
            val download = downloads.findLast(acquisition).takeUnless { acquisition.state.isFinal }
            val clientState = download?.state?.toModel() ?: acquisition.clientState
            val hasLiveSize = download != null && download.sizeBytes > 0
            val isPrivate = download?.isPrivate ?: acquisition.isPrivate
            val isSeeded = client == null || acquisition.isSeeded(client, isPrivate)
            val goal = client?.takeIf { isSeeded }?.let { acquisition.findGoal(it, isPrivate) }
            val copying = copies.find(acquisition.id)?.takeIf { acquisition.state == AcquisitionState.IMPORTING }
            AcquisitionInfo(
                id = acquisition.id,
                protocol = acquisition.protocol,
                metadataId = acquisition.metadataId,
                title = acquisition.title,
                episodes = findEpisodes(items, titles),
                libraryId = acquisition.libraryId,
                libraryName = acquisition.libraryId?.let(libraryNames::get),
                versionId = acquisition.versionId,
                versionLabel = acquisition.versionId?.let(labels::get),
                state = acquisition.state,
                clientState = clientState,
                reason = acquisition.reason,
                reasonDetail = acquisition.reasonDetail,
                action = acquisition.findAction(),
                // It goes on again.
                waiting = acquisition.waitingReason.takeIf { copying == null },
                waitingAt = acquisition.waitingAt.takeIf { copying == null },
                blockedReason = blockedReason,
                releaseTitle = acquisition.releaseTitle,
                quality = acquisition.readRelease()?.quality?.toText(),
                providerName = acquisition.providerName,
                clientId = acquisition.clientId,
                clientName = client?.name,
                sizeBytes = if (hasLiveSize) download.sizeBytes else acquisition.sizeBytes,
                leftBytes = if (hasLiveSize) download.leftBytes else acquisition.leftBytes.takeIf { acquisition.isLeftKnown },
                bytesPerSecond = download?.bytesPerSecond ?: 0,
                uploadBytesPerSecond = download?.uploadBytesPerSecond ?: 0,
                secondsLeft = download?.secondsLeft,
                seeders = download?.seeders,
                ratio = download?.ratio,
                seededSeconds = download?.seededSeconds,
                // The site's minimum has to be reached as well: its time, or its ratio without one.
                ratioGoal = listOfNotNull(goal?.target?.ratio, goal?.minimum?.run { ratio.takeIf { time == null } }).maxOrNull(),
                seedMinutesGoal = listOfNotNull(goal?.target?.time, goal?.minimum?.time).maxOrNull()?.inWholeMinutes?.toInt(),
                isPrivate = isPrivate,
                seeds = isSeeded,
                keptReason = when {
                    client == null || acquisition.state.isFinal || !acquisition.isUnwantedToSeed(client) -> {
                        acquisition.keptReason
                    }

                    // Clients only know it once they have the torrent.
                    isSeeded -> {
                        acquisition.keptReason
                            ?: AcquisitionKeptReason.PRIVATE_TRACKER.takeIf { acquisition.completedAt != null || isPrivate == true }
                    }

                    !client.removesFinished -> {
                        AcquisitionKeptReason.REMOVAL_TURNED_OFF
                    }

                    else -> {
                        acquisition.keptReason
                    }
                },
                otherRelease = otherReleases[acquisition.id],
                copyStep = copying?.step,
                copyProgress = copying?.progress,
                isBorrowed = acquisition.isBorrowed,
                isSuperseded = acquisition.isSuperseded,
                previousId = acquisition.previousId,
                startedBy = acquisition.startedBy,
                chosenBy = acquisition.chosenBy,
                canPause = acquisition.canPause(clientState),
                createdAt = acquisition.createdAt,
                completedAt = acquisition.completedAt,
                importedAt = acquisition.importedAt,
                finishedAt = acquisition.finishedAt,
            )
        }
    }

    /** For those that can't be used and have no other one yet. */
    internal suspend fun findOtherReleases(acquisitions: List<AcquisitionRow>): Map<AcquisitionId, OtherReleaseState> {
        val unusable = acquisitions.filter { it.searchId != null && (it.isSuperseded || it.state == AcquisitionState.FAILED) }
        if (unusable.isEmpty()) return emptyMap()
        val searched = dao.findWithoutNext(unusable.map { it.id })
        return unusable
            .mapNotNull { acquisition ->
                when {
                    acquisition.id in searched -> acquisition.id to OtherReleaseState.SEARCHING
                    acquisition.gaveUpAt != null -> acquisition.id to OtherReleaseState.NOT_FOUND
                    else -> null
                }
            }.toMap()
    }

    /** What each of the downloads still has to bring, in viewing order. Without movies. */
    internal suspend fun findOpenEpisodes(entries: List<AcquisitionEntry>): Map<AcquisitionId, List<LoadingEpisodes>> {
        val open = entries.associate { (acquisition, items) ->
            acquisition.id to items.filter { it.state == AcquisitionItemState.WANTED && it.metadataId != acquisition.metadataId }
        }
        val ids = open.values
            .flatten()
            .map { it.metadataId }
            .distinct()
        if (ids.isEmpty()) return emptyMap()
        val titles = metadataDao.findAllByIds(ids).associateBy { it.id }
        return open.mapValues { (_, items) ->
            findEpisodes(items, titles)
                .groupBy({ it.season }, { it.number })
                .map { (season, numbers) -> LoadingEpisodes(season, numbers) }
        }
    }

    private fun findEpisodes(
        items: List<AcquisitionItemRow>,
        titles: Map<MetadataId, Metadata>,
    ): List<AcquisitionEpisode> =
        items
            .mapNotNull { item ->
                val episode = titles[item.metadataId]?.takeIf { it.mediaType == MediaType.TV_EPISODE } ?: return@mapNotNull null
                AcquisitionEpisode(episode.id, episode.parentIndex ?: 0, episode.index ?: 0, episode.title, item.state)
            }.sortedWith(compareBy({ it.season }, { it.number }))
}

/** Whether it only stays for its site. The mark remains when a person has to look at it or its files are checked, which matters more. */
val AcquisitionRow.isOnlyKept: Boolean get() = isSuperseded && state == AcquisitionState.DOWNLOADING

/** Nobody follows a failed one, so it can have loaded more since when it wasn't stopped. */
private val AcquisitionRow.isLeftKnown: Boolean
    get() = state != AcquisitionState.FAILED || isStopped || completedAt != null || leftBytes == 0L

/** Whether it can be paused, or resumed when it's paused. */
fun AcquisitionRow.canPause(clientState: ClientDownloadState?): Boolean {
    val isInClient = clientKey != null && (state == AcquisitionState.DOWNLOADING || state == AcquisitionState.SEEDING)
    return isInClient && !isBorrowed && !isStopped && (protocol == DownloadProtocol.TORRENT || clientState in PAUSABLE_USENET_STATES)
}

/** What solves the problem of a download that needs attention. */
internal fun AcquisitionRow.findAction(): AcquisitionAction? {
    if (state != AcquisitionState.NEEDS_ATTENTION) return null
    return when (val problem = reason) {
        AcquisitionReason.FILES_UNCLEAR, AcquisitionReason.WRONG_CONTENT -> {
            AcquisitionAction.ASSIGN_FILES
        }

        AcquisitionReason.IMPORT_NOT_SET_UP -> {
            AcquisitionAction.SET_UP_IMPORT
        }

        AcquisitionReason.FILE_EXISTS -> {
            AcquisitionAction.REPLACE_FILE
        }

        AcquisitionReason.REMOVED_IN_CLIENT, AcquisitionReason.CLIENT_DELETED -> {
            AcquisitionAction.REMOVE
        }

        else -> {
            // Before the data is there, the same release would only be refused again.
            val isUseless = problem?.isFaultOfRelease == true && completedAt == null
            if (isUseless) AcquisitionAction.REMOVE else AcquisitionAction.TRY_AGAIN
        }
    }
}
