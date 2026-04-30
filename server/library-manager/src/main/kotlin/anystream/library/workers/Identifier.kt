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
package anystream.library.workers

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.library.CommandCoordinator
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobRow
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderQuery
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.Stage
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem

/**
 * `IDENTIFY` stage worker. Resolves a [MediaLink] to a metadata row and links
 * it. Show / movie metadata is imported through a queue-coalesced
 * `REFRESH_METADATA` job (plan §2.4); the IDENTIFY job for the media link is
 * re-enqueued with `parent_job_id` so it resumes after the refresh completes.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<Worker>())
@Inject
class Identifier(
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val queue: JobQueue,
    private val coordinator: CommandCoordinator,
    private val core: CoreMetadataService,
    private val fs: FileSystem,
    private val lifecycle: LifecyclePublisher,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val movieParser = MovieFileNameParser()
    private val tvParser = TvFileNameParser()

    override val stage: Stage = Stage.IDENTIFY
    override val workerId: String = "identifier-1"

    override suspend fun run(job: ClaimedJob): WorkerOutcome<Unit> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        return try {
            when (job.row.targetKind) {
                TargetKind.MEDIA_LINK -> identifyMediaLink(MediaLinkId(job.row.targetId), job.row)
                TargetKind.DIRECTORY -> fanOutDirectory(DirectoryId(job.row.targetId))
                else -> WorkerOutcome.Failure.UnsupportedMediaKind
            }
        } catch (t: Throwable) {
            logger.error("Identifier failed on ${job.row.targetKind}/${job.row.targetId}", t)
            WorkerOutcome.Failure.IoFailure(cause = t, message = t.message)
        }
    }

    private suspend fun identifyMediaLink(
        linkId: MediaLinkId,
        jobRow: JobRow,
    ): WorkerOutcome<Unit> {
        val link = mediaLinkDao.findById(linkId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget
        if (link.descriptor != Descriptor.VIDEO && link.descriptor != Descriptor.AUDIO) {
            return WorkerOutcome.Success(Unit)
        }

        // Resume path: a held job just unblocked and carries the resolved id.
        val resume = jobRow.payload.decodeJobPayload<JobPayload.Identify>()
        if (resume != null) {
            return resumeAfterRefresh(link, resume)
        }

        return when (link.mediaKind) {
            MediaKind.MOVIE -> {
                identifyMovie(link)
            }

            MediaKind.TV -> {
                identifyEpisode(link)
            }

            else -> {
                markFailed(link.id, "no processor for ${link.mediaKind}")
                lifecycle.emit(
                    LifecycleEvent.IdentifyFailed(
                        mediaLinkId = link.id,
                        failure = WorkerOutcome.Failure.UnsupportedMediaKind,
                    ),
                )
                WorkerOutcome.Failure.UnsupportedMediaKind
            }
        }
    }

    private suspend fun identifyMovie(link: MediaLink): WorkerOutcome<Unit> {
        val filePath = link.filePath
            ?: return parseFailed(link.id, "media link has no filePath")
        val parsed = movieParser.parseFileName(fs.getPath(filePath))
        val movieFile = parsed as? ParsedFileNameResult.MovieFile
            ?: return parseFailed(link.id, "movie filename parse failed: $parsed")

        val match = firstSearchMatch(
            ProviderQuery(
                mediaKind = MediaKind.MOVIE,
                text = movieFile.name,
                year = movieFile.year,
                firstResultOnly = true,
            ),
        ) ?: return matchFailed(link.id, "no provider match for movie '${movieFile.name}'")

        // Prefer an existing local row by remote_id; otherwise drive an
        // import via REFRESH_METADATA. The refresh target carries the
        // RemoteId form so the refresher can fetch & insert before this
        // IDENTIFY job re-runs and re-resolves the row.
        val existing = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (existing != null) {
            return linkAndAnalyze(link, targetId = existing.id, rootId = existing.id)
        }
        val refreshJob = enqueueRefresh(
            LibraryCommand.RefreshMetadata(
                target = MetadataTarget.Movie(MetadataId(match.remoteId.canonical)),
                depth = RefreshDepth.SELF_ONLY,
            ),
        ) ?: return matchFailed(link.id, "refresh of ${match.remoteId} rejected")
        reEnqueueWithParent(link, refreshJob, JobPayload.Identify(rootRemoteId = match.remoteId))
        return WorkerOutcome.Success(Unit)
    }

    private suspend fun identifyEpisode(link: MediaLink): WorkerOutcome<Unit> {
        val filePath = link.filePath
            ?: return parseFailed(link.id, "media link has no filePath")
        val episodeFile = tvParser.parseFileName(fs.getPath(filePath)) as? ParsedFileNameResult.Tv.EpisodeFile
            ?: return parseFailed(link.id, "episode filename parse failed")
        val seasonNumber = episodeFile.seasonNumber
            ?: return parseFailed(link.id, "episode missing season number")
        val episodeNumber = episodeFile.episodeNumber

        val seasonDir = libraryDao.fetchDirectory(link.directoryId)
            ?: return matchFailed(link.id, "season directory not found")
        val showDirId = seasonDir.parentId
            ?: return matchFailed(link.id, "season directory has no parent show directory")
        val showDir = libraryDao.fetchDirectory(showDirId)
            ?: return matchFailed(link.id, "show directory not found")
        val showFolder = tvParser.parseFileName(fs.getPath(showDir.filePath))
            as? ParsedFileNameResult.Tv.ShowFolder
            ?: return parseFailed(link.id, "show folder parse failed for ${showDir.filePath}")

        val match = firstSearchMatch(
            ProviderQuery(
                mediaKind = MediaKind.TV,
                text = showFolder.name,
                year = showFolder.year,
                firstResultOnly = true,
            ),
        ) ?: return matchFailed(link.id, "no provider match for show '${showFolder.name}'")

        val existingShow = metadataDao.findByRemoteId(match.remoteId.canonical)
        val episodeId = if (existingShow != null) {
            findEpisodeId(existingShow.id, seasonNumber, episodeNumber)
        } else {
            null
        }

        if (episodeId != null && existingShow != null) {
            return linkAndAnalyze(link, targetId = episodeId, rootId = existingShow.id)
        }

        // Show row missing (or episode row missing under it). Defer to the
        // REFRESH_METADATA worker; the policy resolver coalesces concurrent
        // refresh requests for the same show.
        val refreshJob = enqueueRefresh(
            LibraryCommand.RefreshMetadata(
                target = MetadataTarget.Show(MetadataId(match.remoteId.canonical)),
                depth = RefreshDepth.SELF_AND_DESCENDANTS,
            ),
        ) ?: return matchFailed(link.id, "refresh of ${match.remoteId} rejected")
        reEnqueueWithParent(
            link = link,
            parentJobId = refreshJob,
            payload = JobPayload.Identify(
                rootRemoteId = match.remoteId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
            ),
        )
        return WorkerOutcome.Success(Unit)
    }

    private suspend fun resumeAfterRefresh(
        link: MediaLink,
        resume: JobPayload.Identify,
    ): WorkerOutcome<Unit> {
        val rootRecord = metadataDao.findByRemoteId(resume.rootRemoteId.canonical)
            ?: return matchFailed(link.id, "metadata ${resume.rootRemoteId} still missing after refresh")
        val rootId = rootRecord.id
        val targetId = if (resume.seasonNumber != null) {
            findEpisodeId(rootId, resume.seasonNumber, resume.episodeNumber!!)
                ?: return matchFailed(
                    link.id,
                    "episode S${resume.seasonNumber}E${resume.episodeNumber} not found under $rootId",
                )
        } else {
            rootId
        }
        return linkAndAnalyze(link, targetId = targetId, rootId = rootId)
    }

    private suspend fun findEpisodeId(
        showId: MetadataId,
        seasonNumber: Int,
        episodeNumber: Int,
    ): MetadataId? {
        val episodes = metadataDao.findAllByRootIdAndParentIndexAndType(
            rootId = showId,
            parentIndex = seasonNumber,
            type = MediaType.TV_EPISODE,
        )
        return episodes.firstOrNull { it.index == episodeNumber }?.id
    }

    private suspend fun firstSearchMatch(query: ProviderQuery) =
        when (val result = core.search(query)) {
            is WorkerOutcome.Success -> {
                result.value.firstOrNull()
            }

            is WorkerOutcome.Failure -> {
                logger.debug("Provider search failed for ${query.text}: $result")
                null
            }
        }

    private suspend fun enqueueRefresh(command: LibraryCommand.RefreshMetadata): JobId? =
        when (val acceptance = coordinator.submit(command)) {
            is CommandAcceptance.Accepted -> {
                acceptance.jobId
            }

            is CommandAcceptance.Coalesced -> {
                acceptance.jobId
            }

            is CommandAcceptance.Replaced -> {
                acceptance.jobId
            }

            is CommandAcceptance.Rejected -> {
                logger.warn("Refresh rejected: ${acceptance.reason}")
                null
            }
        }

    private suspend fun reEnqueueWithParent(
        link: MediaLink,
        parentJobId: JobId,
        payload: JobPayload.Identify,
    ) {
        queue.submit(
            NewJobRow(
                stage = Stage.IDENTIFY,
                targetKind = TargetKind.MEDIA_LINK,
                targetId = link.id.value,
                targetPath = "/${link.directoryId.value}/${link.id.value}",
                payload = payload.encode(),
                parentJobId = parentJobId,
                nextAttemptAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun linkAndAnalyze(
        link: MediaLink,
        targetId: MetadataId,
        rootId: MetadataId,
    ): WorkerOutcome<Unit> {
        mediaLinkDao.updateMetadataIds(
            MediaLinkMetadataUpdate(
                mediaLinkId = link.id,
                metadataId = targetId,
                rootMetadataId = rootId,
            ),
        )
        mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED)
        lifecycle.emit(LifecycleEvent.Identified(link.id, targetId))
        queue.submit(
            NewJobRow(
                stage = Stage.ANALYZE,
                targetKind = TargetKind.MEDIA_LINK,
                targetId = link.id.value,
                targetPath = "/${link.directoryId.value}/${link.id.value}",
                nextAttemptAt = System.currentTimeMillis(),
            ),
        )
        return WorkerOutcome.Success(Unit)
    }

    private suspend fun parseFailed(
        linkId: MediaLinkId,
        reason: String,
    ): WorkerOutcome.Failure {
        markFailed(linkId, reason)
        val failure = WorkerOutcome.Failure.ParserFailure(reason)
        lifecycle.emit(LifecycleEvent.IdentifyFailed(linkId, failure))
        return failure
    }

    private suspend fun matchFailed(
        linkId: MediaLinkId,
        reason: String,
    ): WorkerOutcome.Failure {
        markFailed(linkId, reason)
        val failure = WorkerOutcome.Failure.ParserFailure(reason)
        lifecycle.emit(LifecycleEvent.IdentifyFailed(linkId, failure))
        return failure
    }

    private suspend fun markFailed(
        linkId: MediaLinkId,
        reason: String,
    ) {
        mediaLinkDao.setLifecycleState(
            mediaLinkId = linkId,
            state = LifecycleState.FAILED,
            error = reason,
        )
    }

    private suspend fun fanOutDirectory(directoryId: DirectoryId): WorkerOutcome<Unit> {
        val directory = libraryDao.fetchDirectory(directoryId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget
        val children = mediaLinkDao
            .findByBasePath(directory.filePath)
            .filter { it.metadataId == null }
        children.forEach { link ->
            queue.submit(
                NewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = link.id.value,
                    targetPath = "/${link.directoryId.value}/${link.id.value}",
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }
        return WorkerOutcome.Success(Unit)
    }
}
