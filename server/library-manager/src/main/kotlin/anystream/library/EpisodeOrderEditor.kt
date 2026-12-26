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
package anystream.library

import anystream.commands.LibraryCommand
import anystream.commands.WorkerOutcome
import anystream.commands.map
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.ShowOrder
import anystream.db.ShowOrderDao
import anystream.di.ServerScope
import anystream.library.jobs.ExistingWork
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.TargetKind
import anystream.library.jobs.containing
import anystream.library.jobs.newJob
import anystream.library.workers.withFiles
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrders
import anystream.models.ContentAccess
import anystream.models.MediaLink
import anystream.models.Metadata
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.UserId
import anystream.models.api.ChooseEpisodeOrderBody
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrdersResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Lets administrators choose how the episodes of a show are arranged. */
@SingleIn(ServerScope::class)
@Inject
class EpisodeOrderEditor(
    private val core: CoreMetadataService,
    private val showOrderDao: ShowOrderDao,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val jobDao: JobDao,
    private val coordinator: CommandCoordinator,
) {
    /** The orders of the [show]. There are none when its provider only knows one. */
    suspend fun find(show: Metadata): WorkerOutcome<EpisodeOrdersResponse> =
        findOrders(show).map { orders ->
            val stored = showOrderDao.find(show.id)
            EpisodeOrdersResponse(
                options = orders?.run { listOf(default) + others }.orEmpty().map { it.toOption() },
                current = orders.idOf(stored.display),
                fileOrder = orders.idOf(stored.files),
                isChosen = stored.isChosen,
                isUpdating = stored.display != stored.applied &&
                    (stored.display == null || orders?.find(stored.display!!) != null) &&
                    // Nothing is refreshed until the show has a file.
                    mediaLinkDao.findByRootMetadataIds(listOf(show.id), ContentAccess.All).isNotEmpty(),
                sources = orders?.sources.orEmpty(),
            )
        }

    /** False when the [show] has no such order. Files only get other episodes when the [choice] says so. */
    suspend fun choose(
        show: Metadata,
        choice: ChooseEpisodeOrderBody,
        userId: UserId?,
    ): WorkerOutcome<Boolean> =
        findOrders(show).map { orders ->
            val order = if (choice.id == DEFAULT_EPISODE_ORDER) orders?.default else orders?.find(choice.id)
            if (order == null) return@map false
            val id = order.id.takeIf { it != DEFAULT_EPISODE_ORDER }
            val stored = showOrderDao.find(show.id)
            showOrderDao.save(show.id, ShowOrder(display = id, files = if (choice.matchFiles) id else stored.files, isChosen = true))
            refresh(show, userId)
            matchAgain(if (choice.matchFiles) findMatchedFiles(show) else emptyList(), show, userId)
            true
        }

    /** The [show] gets the order of its files again. */
    suspend fun reset(
        show: Metadata,
        userId: UserId?,
    ): WorkerOutcome<Unit> =
        findOrders(show).map { orders ->
            val stored = showOrderDao.find(show.id).copy(display = null, isChosen = false)
            val files = stored.files?.let { orders?.find(it) }
            showOrderDao.save(show.id, if (files == null) stored.copy(files = null) else stored.withFiles(files, orders!!))
            refresh(show, userId)
            // One of them is enough to compare all of them with the orders again.
            matchAgain(findMatchedFiles(show).take(1), show, userId)
        }

    private suspend fun findOrders(show: Metadata): WorkerOutcome<ProviderOrders?> {
        val remoteId = show.remoteId?.let(RemoteId::parse) ?: return WorkerOutcome.Success(null)
        return core.findOrders(remoteId)
    }

    private suspend fun refresh(
        show: Metadata,
        userId: UserId?,
    ) {
        coordinator.submit(
            command = LibraryCommand.RefreshMetadata(MetadataTarget.Show(show.id), RefreshDepth.SELF_AND_DESCENDANTS),
            trigger = JobTrigger.MANUAL,
            requestedBy = userId,
        )
    }

    private suspend fun findMatchedFiles(show: Metadata): List<MediaLink> =
        mediaLinkDao
            .findByRootMetadataIds(listOf(show.id), ContentAccess.All)
            .filter { it.metadataId != null && it.descriptor.isMediaFileLink() && it.chosenAt == null }

    /** Also looks for the episodes of the files that had none in the order before. */
    private suspend fun matchAgain(
        matched: List<MediaLink>,
        show: Metadata,
        userId: UserId?,
    ) {
        val files = matched.associateWith { JobPayload.Renumber } + mediaLinkDao.findFilesMissingEpisode(show.id).associateWith { null }
        if (files.isEmpty()) return
        val now = System.currentTimeMillis()
        val roots = libraryDao.fetchLibraryRootDirectories()
        val rows = files.mapNotNull { (link, payload) ->
            roots
                .containing(link.filePath)
                ?.newJob(
                    stage = Stage.IDENTIFY,
                    kind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    path = "/${link.directoryId.value}/${link.id.value}",
                    payload = payload,
                    now = now,
                    cause = RunCause.USER,
                )?.copy(trigger = JobTrigger.MANUAL, requestedBy = userId)
        }
        rows.groupBy { it.directoryId }.values.forEach { jobDao.enqueueRun(it, ExistingWork.REPLACE, now) }
    }

    /** The provider can have it with another id by now. */
    private fun ProviderOrders?.idOf(order: String?): String = order?.let { this?.find(it)?.id ?: it } ?: DEFAULT_EPISODE_ORDER

    private fun ProviderOrder.toOption() = EpisodeOrderOption(id, name, kind, source, seasonCount, episodeCount)
}
