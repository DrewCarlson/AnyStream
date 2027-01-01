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
import anystream.db.MediaLinkLabels
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.db.isEpisodeChosen
import anystream.db.isFromFile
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
import anystream.library.jobs.JobState
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.NewJobRow
import anystream.library.jobs.TargetKind
import anystream.library.jobs.containing
import anystream.library.jobs.decodeJobPayload
import anystream.library.jobs.encode
import anystream.library.jobs.wasWaiting
import anystream.media.file.ExtraClassifier
import anystream.media.file.MovieFileNameParser
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.media.file.ReleaseName
import anystream.media.file.TvFileNameParser
import anystream.media.file.episodeTitle
import anystream.media.file.normalizedTitle
import anystream.media.file.titleFile
import anystream.media.processor.SupplementaryFileLinker
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.QueriedEpisode
import anystream.metadata.core.episodeTitleKey
import anystream.models.ContentAccess
import anystream.models.Directory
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
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration.Companion.hours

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
    private val showOrderDao: ShowOrderDao,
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
    private val tvParser = TvFileNameParser()
    private val extraLocator = ExtraLocator(libraryDao, mediaLinkDao, fs)

    /** The titles around an extra don't change while it is linked. */
    private val extrasLock = Mutex()
    private val showLocator = ShowLocator(libraryDao, mediaLinkDao, metadataDao, fs, tvParser)
    private val nfoMatcher = NfoMatcher(libraryDao, mediaLinkDao, metadataDao, core, fs, showLocator)
    private val showSearch = ShowSearch(core)
    private val episodeOrders = EpisodeOrders(libraryDao, metadataDao, mediaLinkDao, showLocator, showOrderDao, core, fs)

    /** Shows that were loaded again lately because an episode is missing. */
    private val reloads = HashMap<MetadataId, Reload.Running>()
    private val reloadLock = Mutex()

    /** The runs, shows and folders whose files with the wrong show get the right one. */
    private val replacedShows = ConcurrentHashMap.newKeySet<ReplacedShow>()

    /** The jobs for a new order of a show are only added once. */
    private val rematchLock = Mutex()

    /** Several files can be the same episode that only their names tell. */
    private val ownEpisodesLock = Mutex()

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
            val number = (chosen.episodeIds.firstOrNull() ?: remote).extras as? RemoteIdExtras.TvShowExtras
            val episode = when {
                link.mediaKind != MediaKind.TV || chosen.isExtra -> null
                chosen.episodeIds.isEmpty() -> chooseEpisode(link, number)
                else -> EpisodeFile(number?.seasonNumber, number?.episodeNumber)
            }
            val rootRemote = if (link.mediaKind == MediaKind.TV) RemoteId("${remote.provider}:tv:${remote.id}") else remote
            val isNumberFromName = link.mediaKind == MediaKind.TV && number?.seasonNumber == null
            val resume = JobPayload
                .Identify(rootRemote, episode, force = true, isNumberFromName = isNumberFromName)
                .copy(episodeIds = chosen.episodeIds)
            return resumeAfterRefresh(link, resume, null, rootJobId, scope, trigger)
        }

        if (link.mediaKind == MediaKind.MUSIC) return identifyTrack(link, rootJobId, scope, trigger)
        if (link.mediaKind == MediaKind.AUDIOBOOK) return identifyAudiobook(link, rootJobId, scope, trigger)
        if (link.mediaKind == MediaKind.BOOK) return identifyBook(link, rootJobId, scope, trigger)

        // Names and NFO files are only guesses compared with what was downloaded.
        val isImported = !link.isRenamed && mediaLinkDao.hasImportedTitle(link)

        if (jobRow.payload.decodeJobPayload<JobPayload.NfoMatch>() != null) {
            val isReplaceable = link.metadataId != null && link.extraType == null && !isImported
            if (!isReplaceable) return WorkerOutcome.Success(JobResult.None)
            return identifyByNfo(link, rootJobId, scope, trigger)
                ?: renumberByNfo(link, rootJobId, scope, trigger)
                ?: WorkerOutcome.Success(JobResult.None)
        }

        val titleId = link.metadataId
        if (jobRow.payload.decodeJobPayload<JobPayload.Recheck>() != null && titleId != null && !link.isRenamed) {
            if (link.extraType != null || isImported) return WorkerOutcome.Success(JobResult.None)
            return recheck(link, titleId, rootJobId, scope, trigger)
        }

        if (jobRow.payload.decodeJobPayload<JobPayload.Renumber>() != null && titleId != null && !link.isRenamed) {
            if (link.extraType != null || link.isEpisodeChosen) return WorkerOutcome.Success(JobResult.None)
            return renumber(link, rootJobId, scope, trigger)
        }

        val resume = jobRow.payload.decodeJobPayload<JobPayload.Identify>()
        if (isImported && resume?.replaces == true && !resume.force) {
            // Another order can still have another episode of the same show.
            val root = metadataDao.find(link.rootMetadataId ?: checkNotNull(link.metadataId))
            if (root?.remoteId != resume.rootRemoteId.canonical) return WorkerOutcome.Success(JobResult.None)
        }

        if (link.metadataId == null && resume?.force != true && updateExtraType(link)) return identifyExtra(link, rootJobId, scope, trigger)
        if (link.extraType != null && resume?.force != true) return identifyExtra(link, rootJobId, scope, trigger)

        // Only a manual match or a rename changes an existing link. When a later stage
        // failed, that stage is all that has to run again.
        if (resume?.force != true && resume?.replaces != true && link.metadataId != null && link.renamedAt == null) {
            if (link.lifecycleState in IDENTIFIED_LIFECYCLE_STATES) return WorkerOutcome.Success(JobResult.None)
            return keepTitle(link, rootJobId, scope, trigger)
        }

        if (link.isShowChosen && resume?.force != true) {
            val show = metadataDao.find(checkNotNull(link.rootMetadataId))
            if (show != null && resume?.rootRemoteId?.canonical != show.remoteId) {
                return identifyInChosenShow(link, show, rootJobId, scope, trigger)
            }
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
            resumeAfterRefresh(link, resume, jobRow.parentJobId, rootJobId, scope, trigger)
        } else {
            identifyByNfo(link, rootJobId, scope, trigger) ?: identifyByName(link, rootJobId, scope, trigger)
        }
        val isRenamedMeanwhile = resume?.force != true && mediaLinkDao.findById(link.id)?.filePath != link.filePath
        return if (isRenamedMeanwhile) WorkerOutcome.Success(JobResult.None) else outcome
    }

    /** Whether [link] is an extra by the current rules, which can have changed since it was found. */
    private suspend fun updateExtraType(link: MediaLink): Boolean {
        if (link.extraType != null) return false
        val file = fs.getPath(link.filePath ?: return false)
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return false
        val root = showLocator.rootOf(directory) ?: return false
        val labels = ExtraClassifier.classify(file, fs.getPath(root.filePath), link.mediaKind)
        if (labels.extraType == null) return false
        mediaLinkDao.updateLabels(listOf(MediaLinkLabels(link.id, labels.extraType, labels.edition, labels.versionLabel)))
        return true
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

    /** Whether the user chose a show that didn't have the episode, see [chooseShow]. */
    private val MediaLink.isShowChosen: Boolean
        get() = mediaKind == MediaKind.TV && chosenAt != null && rootMetadataId != null && metadataId == null && extraType == null

    /** Like the choice of the user that failed before. */
    private suspend fun identifyInChosenShow(
        link: MediaLink,
        show: Metadata,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val named = chooseEpisode(link, null)
        val problem = mediaLinkDao.findProblemMessage(link.id, ProblemCode.NEEDS_EPISODE)
        val chosen = problem?.let { findMissingEpisode(it, show, named) }
        val episode = chosen ?: named ?: return matchFailed(link, ProblemCode.NEEDS_EPISODE, CHOOSE_EPISODE)
        // Without the problem, for example when the provider couldn't be reached since, the user can have chosen another number.
        val isKnown = problem != null
        val resume = show.remoteId?.let { RemoteId.parse(it) }?.let {
            JobPayload
                .Identify(it, episode, force = isKnown, isNumberFromName = chosen == null, uncertain = !isKnown)
                .copy(isNumberChosen = link.isNumberFromName != true)
        }
        return linkEpisodesOrFail(
            link = link,
            show = show,
            file = episode,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            manual = isKnown,
            uncertain = !isKnown,
            resume = resume,
        )
    }

    /** The episode in the [message] of a problem, null when it is the one that the name of the file tells. */
    private fun findMissingEpisode(
        message: String,
        show: Metadata,
        named: EpisodeFile?,
    ): EpisodeFile? {
        val showId = show.remoteId ?: show.id.value
        if (named != null && message == formatEpisodeMissingError(showId, named)) return null
        val (season, episode) = EPISODE_NUMBER.matchEntire(message.removeSuffix(missingEpisodeSuffix(showId)))?.destructured ?: return null
        val number = episode.toInt()
        return EpisodeFile(season.toInt(), number, named?.lastEpisodeNumber?.takeIf { named.episodeNumber == number })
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
        resume: JobPayload.Identify? = null,
    ): WorkerOutcome<JobResult> {
        val name = episode?.let { findEpisodesByName(link, title, it, null, rootJobId, scope, trigger) }
        name?.waiting?.let { return it }
        val targets = if (name == null) listOf(title) else name.episodes?.episodes
        if (replaces) {
            val current = listOfNotNull(link.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(link.id)
            if (link.isRenamed && targets == null) return keepTitle(link, rootJobId, scope, trigger)
            if (targets == null && resume?.uncertain == true) return keepTitle(link, rootJobId, scope, trigger, TitleFit.UNCERTAIN)
            if (targets == null) return WorkerOutcome.Success(JobResult.None)
            // The names of imported files follow the order of the show, and not the one of their folder.
            if (name?.isOfFolder == true && !link.isRenamed && mediaLinkDao.hasImportedTitle(link)) {
                return WorkerOutcome.Success(JobResult.None)
            }
            if (!link.isRenamed && targets.map(Metadata::id) == current) {
                val isShowCertain = resume?.uncertain != true || name?.isShowConfirmed == true
                return WorkerOutcome.Success(resolve(link, isCertain = isShowCertain && name?.episodes?.isCertain != false))
            }
        }
        if (episode != null) {
            val payload = resume ?: title.remoteId?.let { RemoteId.parse(it) }?.let {
                JobPayload.Identify(it, episode, filePath = link.filePath, replaces = replaces)
            }
            return linkEpisodesOrFail(link, title, episode, rootJobId, scope, trigger, resume = payload)
        }
        return linkAndAnalyze(link, listOf(title.id), title.id, rootJobId, scope, trigger, uncertain = resume?.uncertain == true)
    }

    /** Removes the notice of a match that stays the same when it [isCertain] by now. */
    private suspend fun resolve(
        link: MediaLink,
        isCertain: Boolean = true,
    ): JobResult =
        if (isCertain && mediaLinkDao.hasProblem(link.id, ProblemCode.UNCERTAIN_MATCH)) {
            JobResult(change = ItemChange(ItemChangeKind.RESOLVED))
        } else {
            JobResult.None
        }

    /**
     * Looks at the title of [link] again, as other files, the provider or an update can tell more by now. It stays as it is
     * when nothing better is found.
     */
    private suspend fun recheck(
        link: MediaLink,
        titleId: MetadataId,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        identifyByNfo(link, rootJobId, scope, trigger)?.let { return it }
        renumberByNfo(link, rootJobId, scope, trigger)?.let { return it }
        val title = metadataDao.find(titleId)
        val isOpen = title?.isFromFile == true || mediaLinkDao.hasProblem(link.id, ProblemCode.UNCERTAIN_MATCH)
        if (title == null || !isOpen || link.isEpisodeChosen) return WorkerOutcome.Success(JobResult.None)
        if (link.chosenAt != null) return renumber(link, rootJobId, scope, trigger)
        return when (link.mediaKind) {
            MediaKind.MOVIE -> recheckMovie(link, title, rootJobId, scope, trigger)
            MediaKind.TV -> recheckEpisode(link, rootJobId, scope, trigger)
            else -> WorkerOutcome.Success(JobResult.None)
        }
    }

    private suspend fun recheckMovie(
        link: MediaLink,
        movie: Metadata,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val file = fs.getPath(link.filePath ?: return WorkerOutcome.Success(JobResult.None)).titleFile()
        val movieFile = movieParser.parseFileName(file) as? ParsedFileNameResult.MovieFile ?: return WorkerOutcome.Success(JobResult.None)
        val names = listOf(ReleaseName(movieFile.name, movieFile.year))
        val currentFit = names.fitOf(movie)
        if (currentFit == TitleFit.SAME) return WorkerOutcome.Success(resolve(link))
        val match = when (val search = searchMovie(movieFile)) {
            is WorkerOutcome.Failure -> return search
            is WorkerOutcome.Success -> search.value.firstOrNull() ?: return WorkerOutcome.Success(JobResult.None)
        }
        val fit = names.fitOf(match)
        if (match.remoteId.canonical == movie.remoteId) return WorkerOutcome.Success(resolve(link, isCertain = fit != TitleFit.UNCERTAIN))
        if (fit <= currentFit) return WorkerOutcome.Success(JobResult.None)
        return linkToMovie(link, match, uncertain = false, replaces = true, rootJobId, scope, trigger)
    }

    private suspend fun recheckEpisode(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val show = link.rootMetadataId?.let { metadataDao.find(it) } ?: return WorkerOutcome.Success(JobResult.None)
        val showId = show.remoteId?.let { RemoteId.parse(it) } ?: return WorkerOutcome.Success(JobResult.None)
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return WorkerOutcome.Success(JobResult.None)
        val file = fs.getPath(link.filePath ?: return WorkerOutcome.Success(JobResult.None)).titleFile()
        val episode = showLocator.parseEpisode(directory, file) ?: return WorkerOutcome.Success(JobResult.None)
        val location = showLocator.locate(directory, file, renamedAt = null)
        if (location is ShowLocation.Linked && location.show.id == show.id) {
            val other = findOtherShow(link, directory, file, location, rootJobId)
            if (other != null) {
                val replaced = findFilesToReplace(link, directory, file, location, rootJobId)
                return linkToMatch(link, other, episode, uncertain = true, replaced, rootJobId, scope, trigger, replaces = true)
            }
        }

        val name = findEpisodesByName(link, show, episode, refresh = null, rootJobId, scope, trigger)
        name.waiting?.let { return it }
        findInRelatedShow(link, show, episode, name, replaces = true, rootJobId, scope, trigger)?.let { return it }
        if (name.episodes?.isCertain != true) return WorkerOutcome.Success(JobResult.None)
        if (!name.isShowConfirmed) {
            val folder = when (location) {
                is ShowLocation.Linked -> location.folder
                is ShowLocation.Named -> location.folder
                null -> null
            } ?: return WorkerOutcome.Success(JobResult.None)
            val match = when (val search = searchShow(folder, directory, file, rootJobId)) {
                is WorkerOutcome.Failure -> return search
                is WorkerOutcome.Success -> search.value.firstOrNull()
            }
            val isSame = match?.remoteId == showId && listOf(ReleaseName(folder.name, folder.year)).fitOf(match) == TitleFit.SAME
            if (!isSame) return WorkerOutcome.Success(JobResult.None)
        }
        val payload = JobPayload.Identify(showId, episode, filePath = link.filePath, replaces = true)
        return linkByNfo(link, show, episode, replaces = true, rootJobId, scope, trigger, payload)
    }

    /** Gives [link] the episode that its name means in the order that was chosen for the files of its show. */
    private suspend fun renumber(
        link: MediaLink,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val show = link.rootMetadataId?.let { metadataDao.find(it) } ?: return WorkerOutcome.Success(JobResult.None)
        val showId = show.remoteId?.let { RemoteId.parse(it) } ?: return WorkerOutcome.Success(JobResult.None)
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return WorkerOutcome.Success(JobResult.None)
        val file = fs.getPath(link.filePath ?: return WorkerOutcome.Success(JobResult.None))
        // The number in its NFO file doesn't depend on the order.
        if (nfoMatcher.findEpisode(file) != null) return WorkerOutcome.Success(JobResult.None)
        val episode = showLocator.parseEpisode(directory, file.titleFile()) ?: return WorkerOutcome.Success(JobResult.None)
        val payload = JobPayload.Identify(showId, episode, filePath = link.filePath, replaces = true)
        return linkByNfo(link, show, episode, replaces = true, rootJobId, scope, trigger, payload)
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

        val match = when (val search = searchMovie(movieFile)) {
            is WorkerOutcome.Failure -> return search
            is WorkerOutcome.Success -> search.value.firstOrNull()
        }
        val fit = match?.let { names.fitOf(it) } ?: TitleFit.UNCERTAIN
        val uncertain = fit == TitleFit.UNCERTAIN
        if (kept != null) {
            if (kept.isSameAs(match)) return keepTitle(link, rootJobId, scope, trigger, maxOf(fit, kept.fit))
            if (fit <= kept.fit) return keepTitle(link, rootJobId, scope, trigger, kept.fit, foundOther = match != null)
        }
        // A movie of another time with only a similar name is worse than none.
        if (match == null || (uncertain && names.areUnrelated(match))) return unmatched(link)
        return linkToMovie(link, match, uncertain, replaces = false, rootJobId, scope, trigger)
    }

    private suspend fun searchMovie(file: ParsedFileNameResult.MovieFile): WorkerOutcome<List<ProviderMatch>> =
        core.search(ProviderQuery(mediaKind = MediaKind.MOVIE, text = file.name, year = file.year, firstResultOnly = true))

    /** @param replaces whether [link] has another movie until now. */
    private suspend fun linkToMovie(
        link: MediaLink,
        match: ProviderMatch,
        uncertain: Boolean,
        replaces: Boolean,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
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
            JobPayload.Identify(rootRemoteId = match.remoteId, uncertain = uncertain, filePath = link.filePath, replaces = replaces),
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
                val other = if (kept == null) findOtherShow(link, directory, file, location, rootJobId) else null
                if (other != null) {
                    val replaced = findFilesToReplace(link, directory, file, location, rootJobId)
                    return linkToMatch(link, other, episode, uncertain = false, replaced, rootJobId, scope, trigger)
                }
                return linkEpisodesOrFail(link, show, episode, rootJobId, scope, trigger, uncertain = !location.isCertain)
            }

            is ShowLocation.Named -> {
                location
            }
        }
        if (kept?.fit == TitleFit.SAME) return keepTitle(link, rootJobId, scope, trigger, kept.fit)
        val matches = listOfNotNull(folder, parent).mapNotNull { showFolder ->
            when (val search = searchShow(showFolder, directory, file, rootJobId)) {
                is WorkerOutcome.Failure -> return search
                is WorkerOutcome.Success -> search.value.firstOrNull()?.let { showFolder to it }
            }
        }
        val exact = matches.filter { (showFolder, found) ->
            listOf(ReleaseName(showFolder.name, showFolder.year)).fitOf(found) == TitleFit.SAME
        }
        val confirmed = matches.firstOrNull { (_, found) -> found.isConfirmed }
        val found = confirmed ?: exact.firstOrNull() ?: matches.firstOrNull()
        // A category and an unknown season can have the name of another show.
        val uncertain = confirmed == null && (!location.isCertain || exact.size != 1 || found?.first != folder)
        val match = found?.second
        // New files stay with the others of a renamed folder.
        val known = kept ?: location.renamedShow?.let { KeptTitle(it, names.fitOfKept(it)) }
        if (known != null) {
            val isSame = known.isSameAs(match)
            val fit = if (match == null || uncertain) TitleFit.UNCERTAIN else names.fitOf(match)
            if (isSame || fit <= known.fit) {
                val knownFit = if (isSame) maxOf(fit, known.fit) else known.fit
                val foundOther = match != null && !isSame
                if (kept != null) return keepTitle(link, rootJobId, scope, trigger, knownFit, foundOther)
                val isUncertain = isUncertain(knownFit, foundOther)
                return linkEpisodesOrFail(link, known.title, episode, rootJobId, scope, trigger, uncertain = isUncertain)
            }
        }
        if (match == null) return unmatched(link)
        return linkToMatch(link, match, episode, uncertain, replaced = emptyList(), rootJobId, scope, trigger)
    }

    private suspend fun searchShow(
        folder: ShowFolder,
        directory: Directory,
        file: Path,
        rootJobId: JobId,
    ): WorkerOutcome<List<ProviderMatch>> =
        showSearch.find(folder, rootJobId) {
            showLocator.findEpisodeNames(directory, file).map { (_, name) ->
                QueriedEpisode(name.episode.seasonNumber, name.episode.episodeNumber, name.title)
            }
        }

    /** Another show of this name that has the titles of the files, when the one they are linked to contradicts them. */
    private suspend fun findOtherShow(
        link: MediaLink,
        directory: Directory,
        file: Path,
        location: ShowLocation.Linked,
        rootJobId: JobId,
    ): ProviderMatch? {
        val folder = location.folder?.takeUnless { location.isChosen } ?: return null
        if (!episodeOrders.isShowContradicted(link, location.show.id)) return null
        val search = searchShow(folder, directory, file, rootJobId) as? WorkerOutcome.Success ?: return null
        return search.value.firstOrNull()?.takeIf { it.isConfirmed && it.remoteId.canonical != location.show.remoteId }
    }

    /** The other files that were linked to the wrong show, only for the first file of a run that notices it. */
    private suspend fun findFilesToReplace(
        link: MediaLink,
        directory: Directory,
        file: Path,
        location: ShowLocation.Linked,
        rootJobId: JobId,
    ): List<Pair<MediaLink, EpisodeFile>> {
        val showId = location.show.id
        val folder = location.folder?.path ?: return emptyList()
        if (replacedShows.size >= MAX_REPLACED_SHOWS) replacedShows.clear()
        if (!replacedShows.add(ReplacedShow(rootJobId, showId, folder))) return emptyList()
        return showLocator
            .findEpisodeNames(directory, file)
            .filter { (other, _) -> other.id != link.id && other.isReplaceable(showId) }
            .map { (other, name) -> other to (nfoMatcher.findEpisode(fs.getPath(name.path)) ?: name.episode) }
    }

    /** Whether it was linked to the show [showId], but not by the user. */
    private fun MediaLink.isReplaceable(showId: MetadataId): Boolean =
        metadataId != null && rootMetadataId == showId && chosenAt == null && renamedAt == null

    /**
     * Links [link] to a show of its own that some providers have for a later season or for other years of [show]. Null when there
     * is none, or when [show] has the episode.
     *
     * @param replaces whether [link] has another title until now.
     */
    private suspend fun findInRelatedShow(
        link: MediaLink,
        show: Metadata,
        episode: EpisodeFile,
        name: EpisodesByName,
        replaces: Boolean,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult>? {
        if (!name.isByOrder || (name.episodes != null && !name.isForeign)) return null
        val remoteId = show.remoteId?.let { RemoteId.parse(it) } ?: return null
        val title = metadataDao.findAsProvided(show).title ?: return null
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return null
        val file = fs.getPath(link.filePath ?: return null).titleFile()
        val files = showLocator.findEpisodeNames(directory, file)
        val named = files.firstOrNull { (other, _) -> other.id == link.id }?.second ?: return null
        val season = files.filter { (_, other) -> other.folder == named.folder && other.episode.seasonNumber == named.episode.seasonNumber }
        val episodes = season.map { (_, other) -> QueriedEpisode(other.episode.seasonNumber, other.episode.episodeNumber, other.title) }
        val folder = file.parent
        val match = when (val found = showSearch.findRelated(title, remoteId, folder, episode.seasonNumber, rootJobId, episodes)) {
            is WorkerOutcome.Failure -> return found
            is WorkerOutcome.Success -> found.value.firstOrNull()?.takeIf { it.isConfirmed && it.remoteId != remoteId } ?: return null
        }
        val isFirst = replacedShows.add(ReplacedShow(rootJobId, show.id, folder, episode.seasonNumber))
        val replaced = season
            .filter { (other, _) -> isFirst && other.id != link.id && other.isReplaceable(show.id) }
            .map { (other, otherName) -> other to otherName.episode }
        return linkToMatch(
            link = link,
            match = match,
            episode = episode,
            uncertain = replaces,
            replaced = replaced,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            replaces = replaces,
            isRelated = true,
        )
    }

    /**
     * Links [link] to the show that was found, which is loaded first when it is new.
     *
     * @param uncertain see [JobPayload.Identify.uncertain].
     * @param replaced files that get this show too. Those without an episode in it keep their title with a notice.
     * @param replaces whether [link] has another title until now, which it keeps when the show doesn't have the episode.
     * @param isRelated see [JobPayload.Identify.isRelated].
     */
    private suspend fun linkToMatch(
        link: MediaLink,
        match: ProviderMatch,
        episode: EpisodeFile,
        uncertain: Boolean,
        replaced: List<Pair<MediaLink, EpisodeFile>>,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
        replaces: Boolean = false,
        isRelated: Boolean = false,
    ): WorkerOutcome<JobResult> {
        suspend fun replaceOthers(refreshJob: JobId?) =
            replaced.forEach { (other, otherEpisode) ->
                val payload = JobPayload.Identify(
                    rootRemoteId = match.remoteId,
                    episode = otherEpisode,
                    uncertain = true,
                    filePath = other.filePath,
                    replaces = true,
                    isRelated = isRelated,
                )
                reEnqueueWithParent(other, refreshJob, payload, rootJobId, scope, trigger)
            }

        val payload = JobPayload.Identify(
            rootRemoteId = match.remoteId,
            episode = episode,
            uncertain = uncertain,
            filePath = link.filePath,
            replaces = replaces,
            isRelated = isRelated,
        )
        val existingShow = metadataDao.findByRemoteId(match.remoteId.canonical)
        if (existingShow != null) {
            replaceOthers(refreshJob = null)
            if (replaces) return linkByNfo(link, existingShow, episode, replaces = true, rootJobId, scope, trigger, payload)
            return linkEpisodesOrFail(link, existingShow, episode, rootJobId, scope, trigger, uncertain = uncertain, resume = payload)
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
            payload = payload,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
        )
        replaceOthers(refreshJob)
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
        resume: JobPayload.Identify? = null,
        refresh: JobId? = null,
    ): WorkerOutcome<JobResult> {
        val isByName = !manual || resume?.isNumberFromName == true
        val remoteId = show.remoteId?.let { RemoteId.parse(it) }

        val chosenIds = resume?.episodeIds.orEmpty()
        val isNumberFromName = isByName && chosenIds.isEmpty() && resume?.isNumberChosen != true

        suspend fun findName(loadedBy: JobId?): EpisodesByName =
            when {
                chosenIds.isNotEmpty() -> EpisodesByName(findEpisodesById(show, chosenIds))
                isByName -> findEpisodesByName(link, show, file, loadedBy, rootJobId, scope, trigger)
                else -> EpisodesByName(findEpisodes(show, file))
            }

        var name = findName(refresh)
        name.waiting?.let { return it }
        if (name.episodes?.canBeOutdated != false && resume?.isReloaded != true && remoteId != null) {
            when (val state = reload(show, rootJobId, scope, trigger)) {
                is Reload.Running -> {
                    val payload = resume ?: JobPayload.Identify(remoteId, file, uncertain = uncertain, filePath = link.filePath)
                    // Loading it can fail, after which only the file knows the choice.
                    if (manual && isByName) markFailed(chooseShow(link, show, isNumberFromName, rootJobId, scope, trigger))
                    reEnqueueWithParent(link, state.jobId, payload.copy(isReloaded = true), rootJobId, scope, trigger)
                    return WorkerOutcome.Success(JobResult.None)
                }

                is Reload.Finished -> {
                    name = findName(state.jobId)
                    name.waiting?.let { return it }
                }

                is Reload.Failed -> {
                    if (name.episodes == null && !manual) return WorkerOutcome.Failure.ProviderFailure(show.providerId.orEmpty())
                }

                null -> {}
            }
        }
        // The provider removed them since they were chosen. Their number would mean another episode by now.
        if (name.episodes == null && chosenIds.isNotEmpty()) return matchFailed(link, ProblemCode.NEEDS_EPISODE, CHOOSE_EPISODE)
        val isShowChosen = link.chosenAt != null && link.isNumberFromName == true && link.rootMetadataId == show.id
        if (!manual && !isShowChosen && resume?.isRelated != true) {
            val replaces = resume?.replaces == true
            findInRelatedShow(link, show, file, name, replaces, rootJobId, scope, trigger)?.let { return it }
        }
        val canAdd = isByName && (!uncertain || name.isShowConfirmed)
        // The user would believe that it is the right one.
        val found = name.episodes?.takeIf { !manual || !it.isByTitle || it.isCertain || it.hasSameTitle }
            ?: (if (canAdd) findOwnEpisodes(link, show, file, name) else null)
            ?: return missingEpisode(
                link = link,
                show = show,
                reason = formatEpisodeMissingError(show.remoteId ?: show.id.value, file),
                manual = manual,
                isNumberFromName = isNumberFromName,
                rootJobId = rootJobId,
                scope = scope,
                trigger = trigger,
            )
        return linkAndAnalyze(
            link,
            targetIds = found.episodes.map(Metadata::id),
            rootId = show.id,
            rootJobId = rootJobId,
            scope = scope,
            trigger = trigger,
            manual = manual,
            uncertain = (uncertain && !name.isShowConfirmed) || !found.isCertain,
            isNumberFromName = isNumberFromName,
        )
    }

    /**
     * Episodes that [show] doesn't have get the title in the name of the file, so that they can be watched like the others.
     * They are replaced when the provider knows them.
     */
    private suspend fun findOwnEpisodes(
        link: MediaLink,
        show: Metadata,
        file: EpisodeFile,
        name: EpisodesByName,
    ): FoundEpisodes? {
        val season = file.seasonNumber ?: return null
        val first = file.episodeNumber ?: return null
        // Its number would mean another episode where the show is arranged differently.
        if (show.remoteId == null || name.isShowContradicted || !name.isShown) return null
        // The show has other episodes in the season behind the last one of its order.
        val places = showOrderDao.findFilePlaces(show.id)
        if (places != null) {
            val episodes = metadataDao.findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
            if (episodes.findSeasonOfOthers(places) == season) return null
        }
        val path = fs.getPath(link.filePath ?: return null).titleFile()
        val title = tvParser.episodeTitle(path.nameWithoutExtension)
        // Only a number says too little, unless the other files show that it is this show.
        if (episodeTitleKey(title) == null && !name.isShowConfirmed) return null
        val episodes = ownEpisodesLock.withLock {
            (first..(file.lastEpisodeNumber ?: first)).map { metadataDao.findOrAddEpisodeOfFile(show, season, it, title ?: "Episode $it") }
        }
        return FoundEpisodes(episodes, isCertain = true)
    }

    /** Replaces the old title of [link] with a show that the user chose, so that the next attempt looks for the episode in it too. */
    private suspend fun chooseShow(
        link: MediaLink,
        show: Metadata,
        isNumberFromName: Boolean,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): MediaLink {
        val update = MediaLinkMetadataUpdate(link.id, rootMetadataId = show.id, isChosen = true, isNumberFromName = isNumberFromName)
        mediaLinkDao.updateMetadataIds(update)
        // It can be the last file around them that belonged to another show.
        linkExtrasOf(link, show.id, rootJobId, scope, trigger)
        return mediaLinkDao.findById(link.id) ?: link
    }

    private suspend fun missingEpisode(
        link: MediaLink,
        show: Metadata,
        reason: String,
        manual: Boolean,
        isNumberFromName: Boolean,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome.Failure {
        val current = if (manual) chooseShow(link, show, isNumberFromName, rootJobId, scope, trigger) else link
        return matchFailed(current, ProblemCode.NEEDS_EPISODE, reason)
    }

    private class EpisodesByName(
        val episodes: FoundEpisodes?,
        val isShowConfirmed: Boolean = false,
        val isForeign: Boolean = false,
        val isShowContradicted: Boolean = false,
        /** Whether the names of the files around were used too. */
        val isByOrder: Boolean = false,
        /** See [OrderedEpisodes.isShown]. */
        val isShown: Boolean = true,
        /** See [OrderedEpisodes.isOfFolder]. */
        val isOfFolder: Boolean = false,
        val waiting: WorkerOutcome.Failure? = null,
    )

    /** @param refresh the job that loaded [show] for this file. */
    private suspend fun findEpisodesByName(
        link: MediaLink,
        show: Metadata,
        file: EpisodeFile,
        refresh: JobId?,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): EpisodesByName {
        // The numbers of an NFO file are always those of the default order.
        val isFromNfo = link.filePath?.let { nfoMatcher.findEpisode(fs.getPath(it)) } != null
        if (isFromNfo) return EpisodesByName(findEpisodesInDefaultOrder(show, file))
        val ordered = episodeOrders.find(link, show.id, file, refresh)
        if (ordered == null) return EpisodesByName(findEpisodesByNumber(show, file))
        correctEpisodes(ordered.toCorrect, show, rootJobId, scope, trigger)
        followNewOrder(link, show, rootJobId, scope, trigger)
        return EpisodesByName(
            // It can have been added since the others were read. In another order, the number means another episode.
            episodes = ordered.episodes
                ?: findEpisodesByNumber(show, file).takeIf { ordered.waiting == null && !ordered.isOfFolder },
            isShowConfirmed = ordered.isShowConfirmed,
            isForeign = ordered.isForeign,
            isShowContradicted = ordered.isShowContradicted,
            isByOrder = true,
            isShown = ordered.isShown,
            isOfFolder = ordered.isOfFolder,
            waiting = ordered.waiting,
        )
    }

    /** Moves the episodes of [show] and matches all of its files again when they turned out to be in another order. */
    private suspend fun followNewOrder(
        link: MediaLink,
        show: Metadata,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ) {
        if (!showOrderDao.isRematchDue(show.id)) return
        rematchLock.withLock {
            if (!showOrderDao.isRematchDue(show.id)) return
            val order = showOrderDao.find(show.id)
            if (order.display != order.applied) {
                val command = LibraryCommand.RefreshMetadata(MetadataTarget.Show(show.id), RefreshDepth.SELF_AND_DESCENDANTS)
                enqueueRefresh(command, rootJobId, scope, trigger)
            }
            // They can be in several libraries.
            val roots = libraryDao.fetchLibraryRootDirectories()
            val files = mediaLinkDao.findFilesToRenumber(show.id).associateWith { JobPayload.Renumber } +
                mediaLinkDao.findFilesMissingEpisode(show.id).associateWith { null }
            for ((file, payload) in files) {
                // Its episode is being looked up already.
                if (file.id == link.id && payload == null) continue
                val fileScope = roots.containing(file.filePath)?.run { JobScope(libraryId, id) } ?: scope
                submit(Stage.IDENTIFY, file, rootJobId, fileScope, trigger, payload)
            }
            showOrderDao.finishRematch(show.id)
        }
    }

    /** Files that got an episode by their numbers or none, before the others showed that they have a different order. */
    private suspend fun correctEpisodes(
        files: List<Pair<MediaLink, EpisodeFile>>,
        show: Metadata,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ) {
        val remoteId = show.remoteId?.let { RemoteId.parse(it) } ?: return
        for ((link, episode) in files) {
            // Its NFO file has the right number.
            if (nfoMatcher.findEpisode(fs.getPath(link.filePath ?: continue)) != null) continue
            val payload = JobPayload
                .Identify(remoteId, episode, filePath = link.filePath, replaces = true)
                .takeIf { link.metadataId != null }
            submit(Stage.IDENTIFY, link, rootJobId, scope, trigger, payload)
        }
    }

    private sealed interface Reload {
        val jobId: JobId

        /** @property revision of the show before. */
        data class Running(
            override val jobId: JobId,
            val startedAt: Long,
            val revision: Int?,
        ) : Reload

        data class Finished(
            override val jobId: JobId,
        ) : Reload

        data class Failed(
            override val jobId: JobId,
        ) : Reload
    }

    /**
     * Loads [show] again in case the provider has newer episodes, but only once an hour however many files need it.
     * Null when it can't be loaded.
     */
    private suspend fun reload(
        show: Metadata,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): Reload? =
        reloadLock.withLock {
            val now = System.currentTimeMillis()
            reloads.values.removeIf { now - it.startedAt >= RELOAD_INTERVAL }
            val revision = metadataDao.find(show.id)?.metadataRevision
            val last = reloads[show.id]
            if (last != null) {
                val job = queue.get(last.jobId)
                when (job?.state) {
                    JobState.PENDING, JobState.RUNNING -> return@withLock last

                    // The provider wasn't ready then, but can be now.
                    JobState.FAILED -> if (!job.wasWaiting) return@withLock Reload.Failed(last.jobId)

                    JobState.DONE -> return@withLock Reload.Finished(last.jobId)

                    JobState.CANCELLED -> Unit

                    // Its run is over, which can also have been cancelled.
                    null -> if (revision != last.revision) return@withLock Reload.Finished(last.jobId)
                }
            }
            val command = LibraryCommand.RefreshMetadata(MetadataTarget.Show(show.id), RefreshDepth.SELF_AND_DESCENDANTS)
            enqueueRefresh(command, rootJobId, scope, trigger, isCurrent = true)
                ?.let { Reload.Running(it, now, revision) }
                ?.also { reloads[show.id] = it }
        }

    /** By the number that is shown, which is also what users choose. */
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
        return episodes.filterNot { it.isFromFile }.findEpisodes(file)
    }

    /** Null when [show] doesn't have all of them. */
    private suspend fun findEpisodesById(
        show: Metadata,
        ids: List<RemoteId>,
    ): FoundEpisodes? {
        val wanted = ids.map { it.canonical }.toSet()
        val episodes = metadataDao
            .findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
            .filter { it.remoteId in wanted }
            .sortedWith(compareBy(Metadata::parentIndex, Metadata::index))
        return FoundEpisodes(episodes, isCertain = true).takeIf { episodes.size == wanted.size }
    }

    /** In the order of the files, however the show is arranged here. */
    private suspend fun findEpisodesByNumber(
        show: Metadata,
        file: EpisodeFile,
    ): FoundEpisodes? {
        val places = showOrderDao.findFilePlaces(show.id) ?: return findEpisodesInDefaultOrder(show, file)
        return metadataDao
            .findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
            .filterNot { it.isFromFile }
            .inOrder(places)
            .findEpisodes(file)
    }

    private suspend fun findEpisodesInDefaultOrder(
        show: Metadata,
        file: EpisodeFile,
    ): FoundEpisodes? =
        metadataDao
            .findAllByRootIdAndType(show.id, MediaType.TV_EPISODE)
            .filterNot { it.isFromFile }
            .inDefaultOrder()
            .findEpisodes(file)

    private suspend fun resumeAfterRefresh(
        link: MediaLink,
        resume: JobPayload.Identify,
        refresh: JobId?,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val rootRecord = metadataDao.findByRemoteId(resume.rootRemoteId.canonical)
        // The user can have chosen a title while the one of the NFO file was loaded.
        val isChosen = link.isEpisodeChosen || (link.chosenAt != null && link.rootMetadataId != rootRecord?.id)
        if (resume.replaces && isChosen) return WorkerOutcome.Success(JobResult.None)
        // It was just chosen, or the attempt before ended while it was loaded.
        if (rootRecord == null && refresh == null) return loadFirst(link, resume, rootJobId, scope, trigger)
        if (rootRecord == null && resume.replaces) return WorkerOutcome.Success(JobResult.None)
        if (rootRecord == null) {
            return matchFailed(link, ProblemCode.INTERNAL, "metadata ${resume.rootRemoteId} still missing after refresh")
        }
        val episode = resume.episode
        if (resume.replaces) return linkByNfo(link, rootRecord, episode, replaces = true, rootJobId, scope, trigger, resume)
        if (episode != null) {
            return linkEpisodesOrFail(
                link = link,
                show = rootRecord,
                file = episode,
                rootJobId = rootJobId,
                scope = scope,
                trigger = trigger,
                manual = resume.force,
                uncertain = resume.uncertain,
                resume = resume,
                refresh = refresh,
            )
        }
        if (link.mediaKind == MediaKind.TV && link.extraType == null) {
            // An extra that was matched with an episode before.
            if (resume.force && resume.isNumberFromName && updateExtraType(link)) {
                val extra = mediaLinkDao.findById(link.id) ?: return WorkerOutcome.Failure.NoLibraryForTarget
                return extrasLock.withLock { linkExtra(extra, rootRecord.id, rootJobId, scope, trigger, manual = true) }
            }
            return missingEpisode(
                link,
                rootRecord,
                CHOOSE_EPISODE,
                manual = resume.force,
                resume.isNumberFromName,
                rootJobId,
                scope,
                trigger,
            )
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

    /** Goes on with [resume] when its title is loaded. */
    private suspend fun loadFirst(
        link: MediaLink,
        resume: JobPayload.Identify,
        rootJobId: JobId,
        scope: JobScope,
        trigger: JobTrigger,
    ): WorkerOutcome<JobResult> {
        val id = MetadataId(resume.rootRemoteId.canonical)
        val target = if (link.mediaKind == MediaKind.TV) MetadataTarget.Show(id) else MetadataTarget.Movie(id)
        val refreshJob = enqueueRefresh(LibraryCommand.RefreshMetadata(target, RefreshDepth.SELF_ONLY), rootJobId, scope, trigger)
        if (refreshJob == null) {
            // It keeps the title that it has.
            if (resume.replaces) return WorkerOutcome.Success(JobResult.None)
            return matchFailed(link, ProblemCode.INTERNAL, "Couldn't refresh the metadata")
        }
        reEnqueueWithParent(link, refreshJob, resume, rootJobId, scope, trigger)
        return WorkerOutcome.Success(JobResult.None)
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
        isCurrent: Boolean = false,
    ): JobId? {
        val acceptance = coordinator.submit(
            command = command,
            rootJobId = rootJobId,
            scopeOverride = scope,
            trigger = trigger,
            isCurrent = isCurrent,
        )
        return when (acceptance) {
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
    }

    private suspend fun reEnqueueWithParent(
        link: MediaLink,
        parentJobId: JobId?,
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
        isNumberFromName: Boolean = false,
    ): WorkerOutcome<JobResult> {
        val targetId = targetIds.first()
        val additionalIds = targetIds.drop(1)
        if (!manual && isImportedSince(link)) return WorkerOutcome.Success(JobResult.None)
        val oldIds = listOfNotNull(link.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(link.id)
        val kind = when {
            manual -> ItemChangeKind.MANUALLY_MATCHED
            link.metadataId == null -> ItemChangeKind.MATCHED
            oldIds != targetIds -> ItemChangeKind.MATCH_CHANGED
            else -> null
        }
        val update = MediaLinkMetadataUpdate(
            mediaLinkId = link.id,
            metadataId = targetId,
            rootMetadataId = rootId,
            additionalEpisodeIds = additionalIds,
            filePath = link.filePath.takeUnless { manual },
            isChosen = manual,
            isNumberFromName = isNumberFromName,
        )
        // It can have been an extra until now.
        val isUpdated = extrasLock.withLock { mediaLinkDao.updateMetadataIds(update) }
        // The title was found for another name.
        if (!isUpdated) return WorkerOutcome.Success(JobResult.None)
        // The file can be a better version of one that was deleted.
        scanner.movePositionsOfMissing(targetId)
        // It was the wrong show, but everybody has watched these files.
        if (manual ||
            link.metadataId == null
        ) {
            mediaLinkDao.restoreWatched(link.id, targetIds)
        } else {
            mediaLinkDao.forgetWatched(link.id)
        }
        removeOwnEpisodes(oldIds, targetIds)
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

    /** Whether an import has told the title of [link] while its name was looked up. It's analyzed by the import. */
    private suspend fun isImportedSince(link: MediaLink): Boolean {
        val current = mediaLinkDao.findById(link.id) ?: return false
        val isSameFile = current.sizeBytes == link.sizeBytes && current.modifiedAt == link.modifiedAt
        val isChanged = !isSameFile || current.metadataId != link.metadataId
        return isChanged && current.filePath == link.filePath && current.renamedAt == null && mediaLinkDao.hasImportedTitle(current)
    }

    /** After the provider got the episodes that only the name of a file told before, see [findOwnEpisodes]. */
    private suspend fun removeOwnEpisodes(
        oldIds: List<MetadataId>,
        targetIds: List<MetadataId>,
    ) {
        val own = (oldIds - targetIds.toSet()).mapNotNull { metadataDao.find(it) }.filter { it.isFromFile }
        if (own.isEmpty()) return
        val targets = targetIds.mapNotNull { metadataDao.find(it) }
        for (old in own) {
            // The provider can number them differently, but their order stays the same.
            val target = targets.firstOrNull { it.index == old.index } ?: targets.getOrNull(oldIds.indexOf(old.id)) ?: targets.last()
            metadataDao.moveWatchedState(old.id, target.id)
        }
        own.mapNotNull { it.rootId }.distinct().forEach { metadataDao.deleteUnusedEpisodesOfFiles(it) }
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
        payload: JobPayload? = null,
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
                payload = payload?.encode(),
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

    private data class ReplacedShow(
        val rootJobId: JobId,
        val showId: MetadataId,
        val folder: Path,
        val season: Int? = null,
    )

    private companion object {
        const val UNCERTAIN_TARGET = "match"
        const val CHOOSE_EPISODE = "Choose a season and episode for this file"
        const val MAX_REPLACED_SHOWS = 1000
        val EPISODE_NUMBER = Regex("""S(\d+)E(\d+)""")
        val RELOAD_INTERVAL = 1.hours.inWholeMilliseconds

        /** Lifecycle states that mean a successful match is already persisted. */
        val IDENTIFIED_LIFECYCLE_STATES: Set<String> = setOf(
            LifecycleState.MATCHED.name,
            LifecycleState.ANALYZED.name,
            LifecycleState.ENRICHED.name,
            LifecycleState.READY.name,
        )
    }
}
