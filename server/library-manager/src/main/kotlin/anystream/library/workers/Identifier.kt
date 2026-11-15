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
import anystream.library.jobs.ItemChange
import anystream.library.jobs.JobPayload
import anystream.library.jobs.JobProblem
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobResult
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobScope
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.ProblemCode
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
 * `IDENTIFY` stage worker. Resolves a [MediaLink] to a metadata row and
 * links it. Show / movie metadata is imported via a coalesced
 * `REFRESH_METADATA` job; the IDENTIFY job is re-enqueued with
 * `parent_job_id` so it resumes once the refresh completes.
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

    override suspend fun run(job: ClaimedJob): WorkerOutcome<JobResult> {
        if (queue.shouldCancel(job.row.id)) {
            return WorkerOutcome.Failure.Cancelled(byJobId = job.row.id)
        }
        val rootJobId = job.rootJobIdForChildren
        val scope = JobScope(job.row.libraryId, job.row.directoryId)
        val trigger = job.row.trigger
        return try {
            when (job.row.targetKind) {
                TargetKind.MEDIA_LINK -> identifyMediaLink(MediaLinkId(job.row.targetId), job.row, rootJobId, scope, trigger)
                TargetKind.DIRECTORY -> fanOutDirectory(DirectoryId(job.row.targetId), rootJobId, scope, trigger)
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
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val link = mediaLinkDao.findById(linkId)
            ?: return WorkerOutcome.Failure.NoLibraryForTarget
        if (link.descriptor != Descriptor.VIDEO && link.descriptor != Descriptor.AUDIO) {
            return WorkerOutcome.Success(JobResult.None)
        }

        jobRow.payload.decodeJobPayload<JobPayload.ManualMatch>()?.let { chosen ->
            val remote = chosen.remoteId
            if (remote.kind != link.mediaKind) {
                return matchFailed(link.id, ProblemCode.WRONG_MEDIA_TYPE, "Selected match has the wrong media type")
            }
            val episode = if (link.mediaKind == MediaKind.TV) {
                link.filePath?.let {
                    tvParser.parseFileName(fs.getPath(it)) as? ParsedFileNameResult.Tv.EpisodeFile
                }
            } else {
                null
            }
            val extras = remote.extras as? anystream.models.RemoteIdExtras.TvShowExtras
            val season = extras?.seasonNumber ?: episode?.seasonNumber
            val number = extras?.episodeNumber ?: episode?.episodeNumber
            if (link.mediaKind == MediaKind.TV && (season == null || number == null)) {
                return matchFailed(link.id, ProblemCode.NEEDS_EPISODE, "Choose a season and episode for this file")
            }
            val rootRemote = if (link.mediaKind == MediaKind.TV) anystream.models.RemoteId("${remote.provider}:tv:${remote.id}") else remote
            val resume = JobPayload.Identify(rootRemote, season, number, force = true)
            if (metadataDao.findByRemoteId(rootRemote.canonical) != null) {
                return resumeAfterRefresh(link, resume, rootJobId, scope, trigger)
            }
            val target = if (link.mediaKind == MediaKind.TV) {
                MetadataTarget.Show(MetadataId(rootRemote.canonical))
            } else {
                MetadataTarget.Movie(MetadataId(rootRemote.canonical))
            }
            val refreshJob = enqueueRefresh(LibraryCommand.RefreshMetadata(target, RefreshDepth.SELF_ONLY), rootJobId, scope, trigger)
                ?: return matchFailed(link.id, ProblemCode.INTERNAL, "Metadata refresh was rejected")
            reEnqueueWithParent(link, refreshJob, resume, rootJobId, scope, trigger)
            return WorkerOutcome.Success(JobResult.None)
        }

        // Already identified by a prior pass (e.g. recovered after restart
        // or a stale resume) — skip the search/link/analyze chain.
        if (jobRow.payload.decodeJobPayload<JobPayload.Identify>()?.force != true && link.metadataId != null &&
            link.lifecycleState in IDENTIFIED_LIFECYCLE_STATES
        ) {
            return WorkerOutcome.Success(JobResult.None)
        }

        // Resume path: a held job just unblocked and carries the resolved id.
        val resume = jobRow.payload.decodeJobPayload<JobPayload.Identify>()
        if (resume != null) {
            return resumeAfterRefresh(link, resume, rootJobId, scope, trigger)
        }

        return when (link.mediaKind) {
            MediaKind.MOVIE -> {
                identifyMovie(link, rootJobId, scope, trigger)
            }

            MediaKind.TV -> {
                identifyEpisode(link, rootJobId, scope, trigger)
            }

            else -> {
                markFailed(link.id)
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

    private suspend fun identifyMovie(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val filePath = link.filePath
            ?: return parseFailed(link.id, "media link has no filePath")
        val parsed = movieParser.parseFileName(fs.getPath(filePath))
        val movieFile = parsed as? ParsedFileNameResult.MovieFile
            ?: return parseFailed(link.id, "movie filename parse failed: $parsed")

        val search = core.search(
            ProviderQuery(
                mediaKind = MediaKind.MOVIE,
                text = movieFile.name,
                year = movieFile.year,
                firstResultOnly = true,
            ),
        )
        val match = when (search) {
            is WorkerOutcome.Failure -> return search
            is WorkerOutcome.Success -> search.value.firstOrNull()
        } ?: return unmatched(link.id)
        val uncertain = isUncertain(movieFile.name, movieFile.year, match)

        // Prefer an existing local row by remote_id; otherwise drive an
        // import via REFRESH_METADATA. The refresh target carries the
        // RemoteId form so the refresher can fetch & insert before this
        // IDENTIFY job re-runs and re-resolves the row.
        val existing = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (existing != null) {
            return linkAndAnalyze(
                link,
                targetId = existing.id,
                rootId = existing.id,
                rootJobId = rootJobId,
                scope = scope,
                trigger = trigger,
                uncertain = uncertain,
            )
        }
        val refreshJob = enqueueRefresh(
            LibraryCommand.RefreshMetadata(
                target = MetadataTarget.Movie(MetadataId(match.remoteId.canonical)),
                depth = RefreshDepth.SELF_ONLY,
            ),
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
        ) ?: return matchFailed(link.id, ProblemCode.INTERNAL, "refresh of ${match.remoteId} rejected")
        reEnqueueWithParent(
            link,
            refreshJob,
            JobPayload.Identify(rootRemoteId = match.remoteId, uncertain = uncertain),
            rootJobId,
            scope,
            trigger,
        )
        return WorkerOutcome.Success(JobResult.None)
    }

    private suspend fun identifyEpisode(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val filePath = link.filePath
            ?: return parseFailed(link.id, "media link has no filePath")
        val episodeFile = tvParser.parseFileName(fs.getPath(filePath)) as? ParsedFileNameResult.Tv.EpisodeFile
            ?: return parseFailed(link.id, "episode filename parse failed")
        val seasonNumber = episodeFile.seasonNumber
            ?: return parseFailed(link.id, "episode missing season number")
        val episodeNumber = episodeFile.episodeNumber

        val seasonDir = libraryDao.fetchDirectory(link.directoryId)
            ?: return matchFailed(link.id, ProblemCode.INTERNAL, "season directory not found")
        val showDirId = seasonDir.parentId
            ?: return matchFailed(link.id, ProblemCode.NO_MATCH, "Episode files must be inside a season folder of a show folder")
        val showDir = libraryDao.fetchDirectory(showDirId)
            ?: return matchFailed(link.id, ProblemCode.INTERNAL, "show directory not found")

        // Local fast path: if a sibling under the show directory already
        // resolved the show, reuse that id rather than calling the provider.
        val knownShowId = mediaLinkDao
            .findByBasePathAndDescriptors(showDir.filePath, listOf(Descriptor.VIDEO, Descriptor.AUDIO))
            .firstNotNullOfOrNull { it.rootMetadataId }
        if (knownShowId != null) {
            val show = metadataDao.find(knownShowId)
                ?: return matchFailed(link.id, ProblemCode.INTERNAL, "linked show $knownShowId no longer present")
            return linkEpisodeOrFail(link, show.id, show.remoteId, seasonNumber, episodeNumber, rootJobId, scope, trigger)
        }

        val showFolder = tvParser.parseFileName(fs.getPath(showDir.filePath))
            as? ParsedFileNameResult.Tv.ShowFolder
            ?: return parseFailed(link.id, "show folder parse failed for ${showDir.filePath}")
        val search = core.search(
            ProviderQuery(
                mediaKind = MediaKind.TV,
                text = showFolder.name,
                year = showFolder.year,
                firstResultOnly = true,
            ),
        )
        val match = when (search) {
            is WorkerOutcome.Failure -> return search
            is WorkerOutcome.Success -> search.value.firstOrNull()
        } ?: return unmatched(link.id)
        val uncertain = isUncertain(showFolder.name, showFolder.year, match)

        val existingShow = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (existingShow != null) {
            return linkEpisodeOrFail(
                link,
                existingShow.id,
                existingShow.remoteId,
                seasonNumber,
                episodeNumber,
                rootJobId,
                scope,
                trigger,
                uncertain,
            )
        }

        // First-time import: queue REFRESH_METADATA and hold this IDENTIFY
        // under it; concurrent requests for the same show coalesce.
        val refreshJob = enqueueRefresh(
            LibraryCommand.RefreshMetadata(
                target = MetadataTarget.Show(MetadataId(match.remoteId.canonical)),
                depth = RefreshDepth.SELF_AND_DESCENDANTS,
            ),
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
        ) ?: return matchFailed(link.id, ProblemCode.INTERNAL, "refresh of ${match.remoteId} rejected")
        reEnqueueWithParent(
            link = link,
            parentJobId = refreshJob,
            payload = JobPayload.Identify(
                rootRemoteId = match.remoteId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                uncertain = uncertain,
            ),
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
        )
        return WorkerOutcome.Success(JobResult.None)
    }

    private suspend fun linkEpisodeOrFail(
        link: MediaLink,
        showId: MetadataId,
        showRemoteId: String?,
        seasonNumber: Int,
        episodeNumber: Int,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        uncertain: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val episodeId = findEpisodeId(showId, seasonNumber, episodeNumber) ?: return matchFailed(
            link.id,
            ProblemCode.NEEDS_EPISODE,
            formatEpisodeMissingError(showRemoteId ?: showId.value, seasonNumber, episodeNumber),
        )
        return linkAndAnalyze(
            link,
            targetId = episodeId,
            rootId = showId,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            uncertain = uncertain,
        )
    }

    private suspend fun resumeAfterRefresh(
        link: MediaLink,
        resume: JobPayload.Identify,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val rootRecord = metadataDao.findByRemoteId(resume.rootRemoteId.canonical)
            ?: return matchFailed(link.id, ProblemCode.INTERNAL, "metadata ${resume.rootRemoteId} still missing after refresh")
        val rootId = rootRecord.id
        val targetId = if (resume.seasonNumber != null) {
            findEpisodeId(rootId, resume.seasonNumber, resume.episodeNumber!!)
                ?: return matchFailed(
                    link.id,
                    ProblemCode.NEEDS_EPISODE,
                    formatEpisodeMissingError(
                        resume.rootRemoteId.canonical,
                        resume.seasonNumber,
                        resume.episodeNumber,
                    ),
                )
        } else {
            rootId
        }
        return linkAndAnalyze(
            link,
            targetId = targetId,
            rootId = rootId,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            manual = resume.force,
            uncertain = resume.uncertain,
        )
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

    private suspend fun unmatched(linkId: MediaLinkId): WorkerOutcome<JobResult> {
        mediaLinkDao.setLifecycleState(linkId, LifecycleState.SCANNED)
        lifecycle.emit(LifecycleEvent.Discovered(linkId))
        return WorkerOutcome.Success(JobResult(problem = JobProblem(ProblemCode.NO_MATCH)))
    }

    private suspend fun enqueueRefresh(
        command: LibraryCommand.RefreshMetadata,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): JobId? =
        when (val acceptance = coordinator.submit(command, rootJobId = rootJobId, scopeOverride = scope, trigger = trigger)) {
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
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ) {
        queue.submit(
            NewJobRow(
                stage = Stage.IDENTIFY,
                targetKind = TargetKind.MEDIA_LINK,
                targetId = link.id.value,
                targetPath = "/${link.directoryId.value}/${link.id.value}",
                libraryId = scope.libraryId,
                directoryId = scope.directoryId,
                trigger = trigger,
                payload = payload.encode(),
                parentJobId = parentJobId,
                rootJobId = rootJobId,
                nextAttemptAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun linkAndAnalyze(
        link: MediaLink,
        targetId: MetadataId,
        rootId: MetadataId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        manual: Boolean = false,
        uncertain: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val kind = when {
            manual -> ItemChangeKind.MANUALLY_MATCHED
            link.metadataId == null -> ItemChangeKind.MATCHED
            link.metadataId != targetId -> ItemChangeKind.MATCH_CHANGED
            else -> null
        }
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
                libraryId = scope.libraryId,
                directoryId = scope.directoryId,
                trigger = trigger,
                rootJobId = rootJobId,
                nextAttemptAt = System.currentTimeMillis(),
            ),
        )
        val title = matchTitle(targetId, rootId)
        return WorkerOutcome.Success(
            JobResult(
                change = kind?.let { ItemChange(it, title) },
                problem = JobProblem(ProblemCode.UNCERTAIN_MATCH, title, target = UNCERTAIN_TARGET).takeIf { uncertain && !manual },
            ),
        )
    }

    private suspend fun matchTitle(
        targetId: MetadataId,
        rootId: MetadataId,
    ): String? {
        val target = metadataDao.find(targetId) ?: return null
        val root = if (rootId != targetId) metadataDao.find(rootId) else null
        return listOfNotNull(root?.title, target.title).joinToString(" · ").ifBlank { null }
    }

    private fun isUncertain(
        parsedName: String,
        parsedYear: Int?,
        match: ProviderMatch,
    ): Boolean {
        // The year in "Wonder.Woman.1984" belongs to its title.
        if (parsedYear != null && match.title.normalizedTitle() == "$parsedName $parsedYear".normalizedTitle()) return false
        val matchYear = match.year
        val yearsDiffer = parsedYear != null && matchYear != null && kotlin.math.abs(parsedYear - matchYear) > 1
        val parsed = parsedName.normalizedTitle()
        val found = match.title.normalizedTitle()
        val namesDiffer = parsed.isNotEmpty() && found.isNotEmpty() && !parsed.contains(found) && !found.contains(parsed)
        return yearsDiffer || namesDiffer
    }

    private fun String.normalizedTitle(): String = lowercase().filter(Char::isLetterOrDigit)

    private suspend fun parseFailed(
        linkId: MediaLinkId,
        reason: String,
    ): WorkerOutcome.Failure = matchFailed(linkId, ProblemCode.NO_MATCH, reason)

    private suspend fun matchFailed(
        linkId: MediaLinkId,
        code: ProblemCode,
        reason: String,
    ): WorkerOutcome.Failure {
        markFailed(linkId)
        val failure = WorkerOutcome.Failure.Problem(code, reason)
        lifecycle.emit(LifecycleEvent.IdentifyFailed(linkId, failure))
        return failure
    }

    private suspend fun markFailed(linkId: MediaLinkId) {
        mediaLinkDao.setLifecycleState(mediaLinkId = linkId, state = LifecycleState.FAILED)
    }

    private suspend fun fanOutDirectory(
        directoryId: DirectoryId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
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
                    libraryId = scope.libraryId,
                    directoryId = scope.directoryId,
                    trigger = trigger,
                    rootJobId = rootJobId,
                    nextAttemptAt = System.currentTimeMillis(),
                ),
            )
        }
        return WorkerOutcome.Success(JobResult.None)
    }

    private fun formatEpisodeMissingError(
        showId: String,
        seasonNumber: Int,
        episodeNumber: Int,
    ): String = "S${seasonNumber}E$episodeNumber not present in $showId metadata"

    private companion object {
        const val UNCERTAIN_TARGET = "match"

        /** Lifecycle states that mean a successful match is already persisted. */
        val IDENTIFIED_LIFECYCLE_STATES: Set<String> = setOf(
            LifecycleState.MATCHED.name,
            LifecycleState.ANALYZED.name,
            LifecycleState.ENRICHED.name,
            LifecycleState.READY.name,
        )
    }
}
