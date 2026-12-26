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

import anystream.audiobook.AudiobookFileResult
import anystream.audiobook.AudiobookLibrary
import anystream.books.BookFileResult
import anystream.books.BookLibrary
import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.missingEpisodeSuffix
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
import anystream.media.file.ExtraClassifier
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.file.ReleaseName
import anystream.media.file.TvFileNameParser
import anystream.media.file.normalizedTitle
import anystream.media.file.titleFile
import anystream.media.processor.SupplementaryFileLinker
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.models.ContentAccess
import anystream.models.DirectoryId
import anystream.models.ItemChangeKind
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.ProblemCode
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import anystream.models.RemoteIdExtras
import anystream.models.Stage
import anystream.music.MusicFileResult
import anystream.music.MusicLibrary
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import kotlin.io.path.nameWithoutExtension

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
    private val scanner: MediaFileScanner,
    private val music: MusicLibrary,
    private val audiobooks: AudiobookLibrary,
    private val books: BookLibrary,
) : Worker {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val movieParser = MovieFileNameParser()
    private val extraLocator = ExtraLocator(libraryDao, mediaLinkDao, fs)

    /** The titles around an extra don't change while it is linked. */
    private val extrasLock = Mutex()
    private val showLocator = ShowLocator(libraryDao, mediaLinkDao, metadataDao, fs, TvFileNameParser())
    private val nfoMatcher = NfoMatcher(libraryDao, mediaLinkDao, metadataDao, core, fs, showLocator)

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
            currentCoroutineContext().ensureActive()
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
        if (!link.descriptor.isMediaFileLink()) {
            return WorkerOutcome.Success(JobResult.None)
        }

        jobRow.payload.decodeJobPayload<JobPayload.ManualMatch>()?.let { chosen ->
            val remote = chosen.remoteId
            if (remote.kind != link.mediaKind) {
                return matchFailed(link, ProblemCode.WRONG_MEDIA_TYPE, "The selected match has the wrong media type")
            }
            val episode = if (link.mediaKind == MediaKind.TV) {
                val chosenEpisode = chooseEpisode(link, remote.extras as? RemoteIdExtras.TvShowExtras)
                if (chosenEpisode == null &&
                    link.extraType == null
                ) {
                    return matchFailed(link, ProblemCode.NEEDS_EPISODE, "Choose a season and episode for this file")
                }
                chosenEpisode
            } else {
                null
            }
            val rootRemote = if (link.mediaKind == MediaKind.TV) RemoteId("${remote.provider}:tv:${remote.id}") else remote
            val resume = JobPayload.Identify(rootRemote, episode, force = true)
            if (metadataDao.findByRemoteId(rootRemote.canonical) != null) {
                return resumeAfterRefresh(link, resume, rootJobId, scope, trigger)
            }
            val target = if (link.mediaKind == MediaKind.TV) {
                MetadataTarget.Show(MetadataId(rootRemote.canonical))
            } else {
                MetadataTarget.Movie(MetadataId(rootRemote.canonical))
            }
            val refreshJob = enqueueRefresh(LibraryCommand.RefreshMetadata(target, RefreshDepth.SELF_ONLY), rootJobId, scope, trigger)
                ?: return matchFailed(link, ProblemCode.INTERNAL, "Couldn't refresh the metadata")
            reEnqueueWithParent(link, refreshJob, resume, rootJobId, scope, trigger)
            return WorkerOutcome.Success(JobResult.None)
        }

        if (link.mediaKind == MediaKind.MUSIC) return identifyTrack(link, rootJobId, scope, trigger)
        if (link.mediaKind == MediaKind.AUDIOBOOK) return identifyAudiobook(link, rootJobId, scope, trigger)
        if (link.mediaKind == MediaKind.BOOK) return identifyBook(link, rootJobId, scope, trigger)

        if (jobRow.payload.decodeJobPayload<JobPayload.NfoMatch>() != null) {
            val isReplaceable = link.metadataId != null && link.extraType == null
            if (!isReplaceable) return WorkerOutcome.Success(JobResult.None)
            return identifyByNfo(link, rootJobId, scope, trigger)
                ?: renumberByNfo(link, rootJobId, scope, trigger)
                ?: WorkerOutcome.Success(JobResult.None)
        }

        val resume = jobRow.payload.decodeJobPayload<JobPayload.Identify>()

        if (link.extraType != null && resume?.force != true) return identifyExtra(link, rootJobId, scope, trigger)

        // Only a manual match or a rename changes an existing link. When a later stage
        // failed, that stage is all that has to run again.
        if (resume?.force != true && resume?.replaces != true && link.metadataId != null && link.renamedAt == null) {
            if (link.lifecycleState in IDENTIFIED_LIFECYCLE_STATES) return WorkerOutcome.Success(JobResult.None)
            return keepTitle(link, rootJobId, scope, trigger)
        }

        // It can be played with the old title until the new name is looked up.
        if (link.isRenamed && resume?.force != true && link.lifecycleState !in IDENTIFIED_LIFECYCLE_STATES) {
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED, link.filePath)
            submit(Stage.ANALYZE, link, rootJobId, scope, trigger)
        }

        // Renamed since, another job looks up the new name.
        if (resume?.filePath != null && resume.filePath != link.filePath) return WorkerOutcome.Success(JobResult.None)
        val outcome = if (resume != null) {
            // Resume path: a held job just unblocked and carries the resolved id.
            resumeAfterRefresh(link, resume, rootJobId, scope, trigger)
        } else {
            identifyByNfo(link, rootJobId, scope, trigger) ?: identifyByName(link, rootJobId, scope, trigger)
        }
        val isRenamedMeanwhile = resume?.force != true && mediaLinkDao.findById(link.id)?.filePath != link.filePath
        return if (isRenamedMeanwhile) WorkerOutcome.Success(JobResult.None) else outcome
    }

    /** Extras are never looked up, they belong to the title of the files around them. */
    private suspend fun identifyExtra(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> =
        extrasLock.withLock {
            // It can have been linked meanwhile.
            val current = mediaLinkDao.findById(link.id)?.takeIf { it.extraType != null } ?: return WorkerOutcome.Success(JobResult.None)
            val titleId = current.rootMetadataId ?: extraLocator.findTitle(current)
            if (titleId == null) {
                // It is linked together with the first of these files.
                mediaLinkDao.setLifecycleState(current.id, LifecycleState.SCANNED, current.filePath)
                return WorkerOutcome.Success(JobResult.None)
            }
            if (current.rootMetadataId != null && current.lifecycleState in IDENTIFIED_LIFECYCLE_STATES) {
                return WorkerOutcome.Success(JobResult.None)
            }
            linkExtra(current, titleId, rootJobId, scope, trigger)
        }

    /** Only called with the [extrasLock]. */
    private suspend fun linkExtra(
        link: MediaLink,
        titleId: MetadataId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        manual: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val isUpdated = mediaLinkDao.updateMetadataIds(
            listOf(
                MediaLinkMetadataUpdate(
                    mediaLinkId = link.id,
                    rootMetadataId = titleId,
                    filePath = link.filePath.takeUnless { manual },
                    isChosen = manual,
                ),
            ),
        )
        if (!isUpdated) return WorkerOutcome.Success(JobResult.None)
        mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED, link.filePath.takeUnless { manual })
        submit(Stage.ANALYZE, link, rootJobId, scope, trigger)
        lifecycle.emit(LifecycleEvent.Identified(link.id, titleId))
        val kind = when {
            manual -> ItemChangeKind.MANUALLY_MATCHED
            link.rootMetadataId == null -> ItemChangeKind.MATCHED
            else -> null
        }
        return WorkerOutcome.Success(JobResult(change = kind?.let { ItemChange(it, matchTitle(listOf(titleId), titleId)) }))
    }

    /** The tags can be changed without another name. */
    private suspend fun identifyTrack(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        if (link.isIdentified) return WorkerOutcome.Success(JobResult.None)
        return when (val result = music.add(link)) {
            is MusicFileResult.Added -> {
                finishByFile(link, result.place.trackId, result.place.albumId, rootJobId, scope, trigger)
            }

            MusicFileResult.Outdated -> {
                WorkerOutcome.Success(JobResult.None)
            }

            MusicFileResult.Unreadable -> {
                matchFailed(link, ProblemCode.PROBE_FAILED, "Couldn't read the file, or it has no audio")
            }
        }
    }

    private suspend fun identifyAudiobook(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        if (link.isIdentified) return WorkerOutcome.Success(JobResult.None)
        return when (val result = audiobooks.add(link)) {
            is AudiobookFileResult.Added -> {
                finishByFile(link, result.bookId, result.bookId, rootJobId, scope, trigger)
            }

            AudiobookFileResult.Outdated -> {
                WorkerOutcome.Success(JobResult.None)
            }

            AudiobookFileResult.Unreadable -> {
                matchFailed(link, ProblemCode.PROBE_FAILED, "Couldn't read the file, or it has no audio")
            }
        }
    }

    private suspend fun identifyBook(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        if (link.isIdentified) return WorkerOutcome.Success(JobResult.None)
        return when (val result = books.add(link)) {
            is BookFileResult.Added -> finishByFile(link, result.bookId, result.bookId, rootJobId, scope, trigger)
            BookFileResult.Outdated -> WorkerOutcome.Success(JobResult.None)
            is BookFileResult.Unreadable -> matchFailed(link, ProblemCode.PROBE_FAILED, result.reason)
        }
    }

    private val MediaLink.isIdentified: Boolean
        get() = metadataId != null && renamedAt == null && lifecycleState in IDENTIFIED_LIFECYCLE_STATES

    /**
     * After a file told itself what it is, unlike videos that are looked up.
     *
     * @param rootId of the album or book.
     */
    private suspend fun finishByFile(
        link: MediaLink,
        metadataId: MetadataId,
        rootId: MetadataId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED, link.filePath)
        submit(Stage.ANALYZE, link, rootJobId, scope, trigger)
        lifecycle.emit(LifecycleEvent.Identified(link.id, metadataId))
        val kind = if (link.metadataId == null) ItemChangeKind.MATCHED else ItemChangeKind.MATCH_CHANGED
        val change = ItemChange(kind, matchTitle(listOf(metadataId), rootId)).takeIf { link.metadataId != metadataId }
        return WorkerOutcome.Success(JobResult(change = change))
    }

    /** Null when no NFO file tells the title of [link], or when the user chose another one. */
    private suspend fun identifyByNfo(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult>? {
        if (link.chosenAt != null) return null
        val match = when (val found = nfoMatcher.find(link)) {
            is WorkerOutcome.Failure -> return found
            is WorkerOutcome.Success -> found.value ?: return null
        }
        val replaces = link.metadataId != null
        val title = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (title != null) {
            return linkByNfo(link, title, match.episode, replaces, rootJobId, scope, trigger)
        }
        val id = MetadataId(match.remoteId.canonical)
        val command = if (match.episode == null) {
            LibraryCommand.RefreshMetadata(MetadataTarget.Movie(id), RefreshDepth.SELF_ONLY)
        } else {
            LibraryCommand.RefreshMetadata(MetadataTarget.Show(id), RefreshDepth.SELF_AND_DESCENDANTS)
        }
        val refreshJob = enqueueRefresh(command, rootJobId, scope, trigger) ?: return null
        val resume = JobPayload.Identify(match.remoteId, match.episode, filePath = link.filePath, replaces = replaces)
        reEnqueueWithParent(link, refreshJob, resume, rootJobId, scope, trigger)
        return WorkerOutcome.Success(JobResult.None)
    }

    /** Another episode of the show that [link] has, for shows without an NFO file of their own. */
    private suspend fun renumberByNfo(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult>? {
        if (link.chosenAt != null || link.mediaKind != MediaKind.TV) return null
        val episode = link.filePath?.let { nfoMatcher.findEpisode(fs.getPath(it)) } ?: return null
        val show = link.rootMetadataId?.let { metadataDao.find(it) } ?: return null
        return linkByNfo(link, show, episode, replaces = true, rootJobId, scope, trigger)
    }

    /** @param replaces whether [link] has a title already, which it keeps when [title] doesn't have the [episode]. */
    private suspend fun linkByNfo(
        link: MediaLink,
        title: Metadata,
        episode: EpisodeFile?,
        replaces: Boolean,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val targets = if (episode == null) listOf(title) else findEpisodes(title, episode)?.episodes
        if (replaces) {
            val current = listOfNotNull(link.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(link.id)
            if (link.isRenamed && targets == null) return keepTitle(link, rootJobId, scope, trigger)
            if (targets == null || (!link.isRenamed && targets.map(Metadata::id) == current)) return WorkerOutcome.Success(JobResult.None)
        }
        if (episode != null) return linkEpisodesOrFail(link, title, episode, rootJobId, scope, trigger)
        return linkAndAnalyze(link, listOf(title.id), title.id, rootJobId, scope, trigger)
    }

    private suspend fun identifyByName(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> =
        when (link.mediaKind) {
            MediaKind.MOVIE -> {
                identifyMovie(link, rootJobId, scope, trigger)
            }

            MediaKind.TV -> {
                identifyEpisode(link, rootJobId, scope, trigger)
            }

            else -> {
                markFailed(link)
                lifecycle.emit(
                    LifecycleEvent.IdentifyFailed(
                        mediaLinkId = link.id,
                        failure = WorkerOutcome.Failure.UnsupportedMediaKind,
                    ),
                )
                WorkerOutcome.Failure.UnsupportedMediaKind
            }
        }

    private suspend fun identifyMovie(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val filePath = link.filePath
            ?: return parseFailed(link, "media link has no filePath")
        val parsed = movieParser.parseFileName(fs.getPath(filePath).titleFile())
        val movieFile = parsed as? ParsedFileNameResult.MovieFile
        val names = listOfNotNull(movieFile?.let { ReleaseName(it.name, it.year) })
        val kept = keptTitle(link, names)
        if (kept != null && (kept.fit == TitleFit.SAME || movieFile == null)) {
            return keepTitle(link, rootJobId, scope, trigger, kept.fit)
        }
        if (movieFile == null) return parseFailed(link, "movie filename parse failed: $parsed")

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
        }
        val fit = match?.let { names.fitOf(it.title, it.year, it.otherTitles) } ?: TitleFit.UNCERTAIN
        val uncertain = fit == TitleFit.UNCERTAIN
        if (kept != null) {
            if (kept.isSameAs(match)) return keepTitle(link, rootJobId, scope, trigger, maxOf(fit, kept.fit))
            if (fit <= kept.fit) return keepTitle(link, rootJobId, scope, trigger, kept.fit, foundOther = match != null)
        }
        if (match == null) return unmatched(link)

        // Prefer an existing local row by remote_id; otherwise drive an
        // import via REFRESH_METADATA. The refresh target carries the
        // RemoteId form so the refresher can fetch & insert before this
        // IDENTIFY job re-runs and re-resolves the row.
        val existing = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (existing != null) {
            return linkAndAnalyze(
                link,
                targetIds = listOf(existing.id),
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
        ) ?: return matchFailed(link, ProblemCode.INTERNAL, "refresh of ${match.remoteId} rejected")
        reEnqueueWithParent(
            link,
            refreshJob,
            JobPayload.Identify(rootRemoteId = match.remoteId, uncertain = uncertain, filePath = filePath),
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
            ?: return parseFailed(link, "media link has no filePath")
        val directory = libraryDao.fetchDirectory(link.directoryId)
            ?: return matchFailed(link, ProblemCode.INTERNAL, "directory not found")
        val file = fs.getPath(filePath).titleFile()
        val names = showLocator.namesOfShow(directory, file)
        val kept = keptTitle(link, names)
        val episode = nfoMatcher.findEpisode(fs.getPath(filePath)) ?: showLocator.parseEpisode(directory, file)
        val location = showLocator.locate(directory, file, link.renamedAt)
        if (kept != null && (episode == null || location == null)) return keepTitle(link, rootJobId, scope, trigger, kept.fit)
        if (episode == null) return parseFailed(link, "episode filename parse failed")
        if (location == null) return matchFailed(link, ProblemCode.NO_MATCH, "Episodes must be in a folder named after their show")

        val (folder, parent) = when (location) {
            // Local fast path: no need to call the provider.
            is ShowLocation.Linked -> {
                val show = location.show
                if (kept != null && (show.id == kept.title.id || !replaces(location, kept, names))) {
                    val foundOther = show.id != kept.title.id || !location.isCertain
                    return keepTitle(link, rootJobId, scope, trigger, kept.fit, foundOther)
                }
                return linkEpisodesOrFail(link, show, episode, rootJobId, scope, trigger, uncertain = !location.isCertain)
            }

            is ShowLocation.Named -> {
                location
            }
        }
        if (kept?.fit == TitleFit.SAME) return keepTitle(link, rootJobId, scope, trigger, kept.fit)
        val matches = listOfNotNull(folder, parent).mapNotNull { showFolder ->
            val search = core.search(
                ProviderQuery(
                    mediaKind = MediaKind.TV,
                    text = showFolder.name,
                    year = showFolder.year,
                    firstResultOnly = true,
                ),
            )
            when (search) {
                is WorkerOutcome.Failure -> return search
                is WorkerOutcome.Success -> search.value.firstOrNull()?.let { showFolder to it }
            }
        }
        val exact = matches.filter { (showFolder, found) -> showFolder.isNamed(found.title, found.year, found.otherTitles) }
        val found = exact.firstOrNull() ?: matches.firstOrNull()
        // A category and an unknown season can have the name of another show.
        val uncertain = !location.isCertain || exact.size != 1 || found?.first != folder
        val match = found?.second
        // New files stay with the others of a renamed folder.
        val known = kept ?: location.renamedShow?.let { KeptTitle(it, names.fitOfKept(it)) }
        if (known != null) {
            val isSame = known.isSameAs(match)
            val fit = if (match == null || uncertain) TitleFit.UNCERTAIN else names.fitOf(match.title, match.year, match.otherTitles)
            if (isSame || fit <= known.fit) {
                val knownFit = if (isSame) maxOf(fit, known.fit) else known.fit
                val foundOther = match != null && !isSame
                if (kept != null) return keepTitle(link, rootJobId, scope, trigger, knownFit, foundOther)
                val isUncertain = isUncertain(knownFit, foundOther)
                return linkEpisodesOrFail(link, known.title, episode, rootJobId, scope, trigger, uncertain = isUncertain)
            }
        }
        if (match == null) return unmatched(link)

        val existingShow = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (existingShow != null) {
            return linkEpisodesOrFail(link, existingShow, episode, rootJobId, scope, trigger, uncertain = uncertain)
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
        ) ?: return matchFailed(link, ProblemCode.INTERNAL, "refresh of ${match.remoteId} rejected")
        reEnqueueWithParent(
            link = link,
            parentJobId = refreshJob,
            payload = JobPayload.Identify(match.remoteId, episode, uncertain = uncertain, filePath = filePath),
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
        )
        return WorkerOutcome.Success(JobResult.None)
    }

    /** The title that a renamed file has until its name is looked up, and how well it fits the new [names]. */
    private suspend fun keptTitle(
        link: MediaLink,
        names: List<ReleaseName>,
    ): KeptTitle? =
        link.metadataId
            ?.takeIf { link.isRenamed }
            ?.let { metadataDao.find(link.rootMetadataId ?: it) }
            ?.let { KeptTitle(it, names.fitOfKept(it)) }

    private class KeptTitle(
        val title: Metadata,
        val fit: TitleFit,
    ) {
        fun isSameAs(match: ProviderMatch?): Boolean = match != null && title.remoteId == match.remoteId.canonical
    }

    private val MediaLink.isRenamed: Boolean
        get() = metadataId != null && renamedAt != null

    private suspend fun List<ReleaseName>.fitOf(title: Metadata): TitleFit =
        listOf(title, metadataDao.findAsProvided(title)).maxOf { fitOf(it.title.orEmpty(), it.releaseYear) }

    /** Only the first name, the one of the show's own folder, makes a search unnecessary. The others often stay the same. */
    private suspend fun List<ReleaseName>.fitOfKept(show: Metadata): TitleFit =
        if (take(1).fitOf(show) == TitleFit.SAME) TitleFit.SAME else minOf(TitleFit.PARTIAL, fitOf(show))

    /** Whether a renamed file gets the show of the other files in its folder. */
    private suspend fun replaces(
        location: ShowLocation.Linked,
        kept: KeptTitle,
        names: List<ReleaseName>,
    ): Boolean =
        if (location.wasThere) {
            // The file was moved to them.
            location.isCertain || kept.fit != TitleFit.SAME
        } else {
            // The show of a folder can have another name.
            location.isCertain && maxOf(TitleFit.PARTIAL, names.fitOf(location.show)) > kept.fit
        }

    /** Whether the user should have a look at a title that isn't replaced by what was found for the name of its file. */
    private fun isUncertain(
        fit: TitleFit,
        foundOther: Boolean,
    ): Boolean = fit == TitleFit.UNCERTAIN || (foundOther && fit != TitleFit.SAME)

    /**
     * Goes on with the movie or episodes that [link] has already.
     *
     * @param fit of the title and the new name of the file, null when it wasn't renamed. An older notice about the match
     * stays unless it is the [TitleFit.SAME].
     */
    private suspend fun keepTitle(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        fit: TitleFit? = null,
        foundOther: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val metadataId = checkNotNull(link.metadataId)
        val outcome = linkAndAnalyze(
            link,
            targetIds = listOf(metadataId) + mediaLinkDao.findAdditionalEpisodeIds(link.id),
            rootId = link.rootMetadataId ?: metadataId,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            uncertain = fit != null && isUncertain(fit, foundOther),
        )
        val isResolved = fit == TitleFit.SAME && mediaLinkDao.hasProblem(link.id, ProblemCode.UNCERTAIN_MATCH)
        return if (isResolved) WorkerOutcome.Success(JobResult(change = ItemChange(ItemChangeKind.RESOLVED))) else outcome
    }

    /** The episode chosen by the user, or the one in the name of the file for what they left open. */
    private suspend fun chooseEpisode(
        link: MediaLink,
        chosen: RemoteIdExtras.TvShowExtras?,
    ): EpisodeFile? {
        // The name of an extra can contain its episode.
        val file = link.filePath?.let { fs.getPath(it).titleFile() }
        val isExtra = file?.let { path ->
            if (chosen?.seasonNumber == null) {
                ExtraClassifier.isNamedAsExtra(path, link.mediaKind)
            } else {
                ExtraClassifier.isTrailer(path, link.mediaKind)
            }
        }
        if (isExtra == true) return null
        val named = file?.let { path ->
            libraryDao.fetchDirectory(link.directoryId)?.let { showLocator.parseEpisode(it, path) }
        }
        val season = chosen?.seasonNumber ?: return named
        chosen.episodeNumber?.let { return EpisodeFile(season, it) }
        val number = named?.run { episodeNumber ?: absoluteNumber } ?: return null
        return EpisodeFile(season, number, named.lastEpisodeNumber)
    }

    private suspend fun linkEpisodesOrFail(
        link: MediaLink,
        show: Metadata,
        file: EpisodeFile,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        manual: Boolean = false,
        uncertain: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val found = findEpisodes(show, file) ?: return matchFailed(
            link,
            ProblemCode.NEEDS_EPISODE,
            formatEpisodeMissingError(show.remoteId ?: show.id.value, file),
        )
        return linkAndAnalyze(
            link,
            targetIds = found.episodes.map(Metadata::id),
            rootId = show.id,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            manual = manual,
            uncertain = uncertain || !found.isCertain,
        )
    }

    private suspend fun findEpisodes(
        show: Metadata,
        file: EpisodeFile,
    ): FoundEpisodes? {
        val season = file.seasonNumber.takeIf { file.episodeNumber != null }
        val episodes = if (season == null) {
            metadataDao.findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
        } else {
            metadataDao.findAllByRootIdAndParentIndexAndType(show.id, season, MediaType.TV_EPISODE)
        }
        return episodes.findEpisodes(file)
    }

    private suspend fun resumeAfterRefresh(
        link: MediaLink,
        resume: JobPayload.Identify,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        // The user can have chosen a title while the one of the NFO file was loaded.
        if (resume.replaces && link.chosenAt != null) return WorkerOutcome.Success(JobResult.None)
        val rootRecord = metadataDao.findByRemoteId(resume.rootRemoteId.canonical)
        if (rootRecord == null && resume.replaces) return WorkerOutcome.Success(JobResult.None)
        if (rootRecord == null) {
            return matchFailed(link, ProblemCode.INTERNAL, "metadata ${resume.rootRemoteId} still missing after refresh")
        }
        val episode = resume.episode
        if (resume.replaces) return linkByNfo(link, rootRecord, episode, replaces = true, rootJobId, scope, trigger)
        if (episode != null) {
            return linkEpisodesOrFail(link, rootRecord, episode, rootJobId, scope, trigger, resume.force, resume.uncertain)
        }
        if (link.extraType != null && !isMovie(link, rootRecord)) {
            return extrasLock.withLock { linkExtra(link, rootRecord.id, rootJobId, scope, trigger, manual = true) }
        }
        return linkAndAnalyze(
            link,
            targetIds = listOf(rootRecord.id),
            rootId = rootRecord.id,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            manual = resume.force,
            uncertain = resume.uncertain,
        )
    }

    /** Whether the user chose [movie] for a file that looks like an extra because it is the movie, not one of its extras. */
    private suspend fun isMovie(
        link: MediaLink,
        movie: Metadata,
    ): Boolean {
        val file = fs.getPath(link.filePath ?: return false).titleFile()
        if (link.mediaKind != MediaKind.MOVIE || ExtraClassifier.isTrailer(file, link.mediaKind)) return false
        if (file.nameWithoutExtension.normalizedTitle() == movie.title.orEmpty().normalizedTitle()) return true
        // Another version can be next to it, but the movie of an extra is outside of the folder with extras.
        val isNamedAsExtra = ExtraClassifier.isNamedAsExtra(file, link.mediaKind)
        return mediaLinkDao.findByMetadataId(movie.id, ContentAccess.All).none {
            it.id != link.id && it.descriptor.isMediaFileLink() &&
                (isNamedAsExtra || it.filePath?.let(fs::getPath)?.parent != file.parent)
        }
    }

    private suspend fun unmatched(link: MediaLink): WorkerOutcome<JobResult> {
        mediaLinkDao.setLifecycleState(link.id, LifecycleState.SCANNED, link.filePath)
        lifecycle.emit(LifecycleEvent.Discovered(link.id))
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

    /** @param targetIds a movie, or the episodes in the file. */
    private suspend fun linkAndAnalyze(
        link: MediaLink,
        targetIds: List<MetadataId>,
        rootId: MetadataId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        manual: Boolean = false,
        uncertain: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val targetId = targetIds.first()
        val additionalIds = targetIds.drop(1)
        val kind = when {
            manual -> ItemChangeKind.MANUALLY_MATCHED
            link.metadataId == null -> ItemChangeKind.MATCHED
            link.metadataId != targetId || mediaLinkDao.findAdditionalEpisodeIds(link.id) != additionalIds -> ItemChangeKind.MATCH_CHANGED
            else -> null
        }
        val update = MediaLinkMetadataUpdate(
            mediaLinkId = link.id,
            metadataId = targetId,
            rootMetadataId = rootId,
            additionalEpisodeIds = additionalIds,
            filePath = link.filePath.takeUnless { manual },
            isChosen = manual,
        )
        // It can have been an extra until now.
        val isUpdated = extrasLock.withLock { mediaLinkDao.updateMetadataIds(update) }
        // The title was found for another name.
        if (!isUpdated) return WorkerOutcome.Success(JobResult.None)
        // The file can be a better version of one that was deleted.
        scanner.movePositionsOfMissing(targetId)
        linkExtrasOf(link, rootId, rootJobId, scope, trigger)
        if (manual || !link.isRenamed) {
            mediaLinkDao.setLifecycleState(link.id, LifecycleState.MATCHED, link.filePath.takeUnless { manual })
            submit(Stage.ANALYZE, link, rootJobId, scope, trigger)
        } else if (kind != null && mediaLinkDao.getLifecycleState(link.id) == LifecycleState.READY) {
            // Its content is the same, only the files next to it need the new title. Otherwise that is still to come.
            submit(Stage.ENRICH, link, rootJobId, scope, trigger)
        }
        lifecycle.emit(LifecycleEvent.Identified(link.id, targetId))
        val title = matchTitle(targetIds, rootId)
        return WorkerOutcome.Success(
            JobResult(
                change = kind?.let { ItemChange(it, title) },
                problem = JobProblem(ProblemCode.UNCERTAIN_MATCH, title, target = UNCERTAIN_TARGET).takeIf { uncertain && !manual },
            ),
        )
    }

    /** Links the extras around [link], which has the title [titleId] now. */
    private suspend fun linkExtrasOf(
        link: MediaLink,
        titleId: MetadataId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ) = extrasLock.withLock {
        extraLocator.findExtrasToLink(link, titleId).forEach { (extra, extraTitleId) ->
            if (extra.rootMetadataId == null && extraTitleId != null) {
                linkExtra(extra, extraTitleId, rootJobId, scope, trigger)
            } else {
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(extra.id, rootMetadataId = extraTitleId))
                if (extraTitleId == null) mediaLinkDao.setLifecycleState(extra.id, LifecycleState.SCANNED)
                SupplementaryFileLinker.linkDirectory(libraryDao, mediaLinkDao, extra.directoryId)
            }
        }
    }

    private suspend fun submit(
        stage: Stage,
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ) {
        queue.submit(
            NewJobRow(
                stage = stage,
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

    private suspend fun matchTitle(
        targetIds: List<MetadataId>,
        rootId: MetadataId,
    ): String? {
        val targets = targetIds.mapNotNull { metadataDao.find(it)?.title }
        val root = if (rootId !in targetIds) metadataDao.find(rootId) else null
        return listOfNotNull(root?.title, targets.joinToString(" / ")).filter(String::isNotBlank).joinToString(" · ").ifBlank { null }
    }

    private suspend fun parseFailed(
        link: MediaLink,
        reason: String,
    ): WorkerOutcome.Failure = matchFailed(link, ProblemCode.NO_MATCH, reason)

    private suspend fun matchFailed(
        link: MediaLink,
        code: ProblemCode,
        reason: String,
    ): WorkerOutcome.Failure {
        markFailed(link)
        val failure = WorkerOutcome.Failure.Problem(code, reason)
        lifecycle.emit(LifecycleEvent.IdentifyFailed(link.id, failure))
        return failure
    }

    /** Renamed files keep their title and can still be played. */
    private suspend fun markFailed(link: MediaLink) {
        if (!link.isRenamed) mediaLinkDao.setLifecycleState(link.id, LifecycleState.FAILED, link.filePath)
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
            .filter { (it.metadataId == null && (it.extraType == null || it.rootMetadataId == null)) || it.renamedAt != null }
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
        file: EpisodeFile,
    ): String {
        val episode = when {
            file.airDate != null -> "Episode of ${file.airDate}"
            file.episodeNumber != null -> "S${file.seasonNumber}E${file.episodeNumber}"
            else -> "Episode ${file.absoluteNumber}"
        }
        return episode + missingEpisodeSuffix(showId)
    }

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
