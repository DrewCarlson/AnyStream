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

import anystream.acquisition.AcquisitionStates
import anystream.acquisition.SecretStore
import anystream.acquisition.decision.LibraryState
import anystream.acquisition.decision.SeedingGoal
import anystream.acquisition.decision.SeedingMinimum
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.decision.USENET_SPACE_FACTOR
import anystream.acquisition.decision.findSeedingGoal
import anystream.acquisition.decision.seedingTargetOf
import anystream.acquisition.download.AlreadyAddedException
import anystream.acquisition.download.ClientDownload
import anystream.acquisition.download.ClientDownloadFailure
import anystream.acquisition.download.ClientDownloadState
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadRequest
import anystream.acquisition.download.toModel
import anystream.acquisition.download.toReason
import anystream.acquisition.importing.DownloadContents
import anystream.acquisition.importing.DownloadedPath
import anystream.acquisition.importing.Importer
import anystream.acquisition.importing.OtherUse
import anystream.acquisition.importing.RemovalCheck
import anystream.acquisition.importing.fileName
import anystream.acquisition.importing.isPresent
import anystream.acquisition.release.ReleaseParser
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionProgress
import anystream.db.ReleaseBlocking
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ChosenBy
import anystream.models.DownloadClientRow
import anystream.models.DownloadProtocol
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val MAX_ACTIVE = 20
private const val MAX_SENDS = 3

/** That often, with longer pauses, the client can refuse what is needed before the data is loaded. */
private const val MAX_CHECKS = 5

/** What has to stay free, besides the download itself. */
private const val RESERVED_BYTES = 1_000_000_000L

/** A release without sources, or with missing parts, can be complete again later. */
private val BLOCKED_FOR_NOW = 30.days

/** qBittorrent can need that long to stop a torrent after its metadata has arrived. */
private val MIN_STOPPING_TIME = 5.minutes

/** Torrents that stop on their own don't all do it within this time. */
private val SAME_TIME = 5.minutes

/** After that, it isn't only the network anymore. */
private val LONGEST_OUTAGE = 24.hours

/** The client can't be used until it's back or its settings are corrected. Nothing is wrong with the download. */
private val CLIENT_PROBLEMS = setOf(
    DownloadClientProblem.UNREACHABLE,
    DownloadClientProblem.LOGIN_REFUSED,
    DownloadClientProblem.KEY_TOO_LIMITED,
    DownloadClientProblem.VERSION_TOO_OLD,
)

/** Trying again would give the same answer. */
private val SOURCE_PROBLEMS = setOf(DownloadClientProblem.INVALID_SOURCE, DownloadClientProblem.NOT_SUPPORTED)

/** The states in which a torrent should load something. */
private val LOADING_STATES = setOf(ClientDownloadState.DOWNLOADING, ClientDownloadState.STALLED)

/** The same for a job of Usenet once it's its turn, which its client tells separately. */
private val USENET_LOADING_STATES = setOf(ClientDownloadState.DOWNLOADING, ClientDownloadState.QUEUED, ClientDownloadState.CHECKING)

/** What Usenet needs after the download. Moving files and scripts of the user can take any time. */
private val PROCESSING_STATES = setOf(ClientDownloadState.VERIFYING, ClientDownloadState.EXTRACTING)
private val RUNNING_STATES = LOADING_STATES + setOf(ClientDownloadState.QUEUED, ClientDownloadState.CHECKING)

/** The states in which nothing goes on without a person. */
private val STOPPED_STATES = setOf(
    ClientDownloadState.PAUSED,
    ClientDownloadState.WAITING_FOR_START,
    ClientDownloadState.LOADING_METADATA,
    ClientDownloadState.FAILED,
    ClientDownloadState.FILES_MISSING,
    ClientDownloadState.UNKNOWN,
)

/** The client has stopped, and has to be told to try again. */
internal val CLIENT_FAILURES =
    setOf(AcquisitionReason.CLIENT_ERROR, AcquisitionReason.CLIENT_DISK_FULL, AcquisitionReason.CLIENT_NO_ACCESS)

/** What the client says that a download waits for. */
private val WAITING_IN_CLIENT = setOf(AcquisitionWaitingReason.CLIENT_PAUSED, AcquisitionWaitingReason.NOT_ENOUGH_SPACE)

/** The states of the server in which a download needs its client. */
internal val CLIENT_STATES = setOf(AcquisitionState.SENDING, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING)

/** A torrent in one of these loads nothing until somebody starts it. */
private val IDLE_STATES = setOf(ClientDownloadState.PAUSED, ClientDownloadState.WAITING_FOR_START)

/** Problems that a person can also solve in the client. */
private val SOLVED_IN_CLIENT = CLIENT_FAILURES + AcquisitionReason.REMOVED_IN_CLIENT

/**
 * Takes the next step of each download with what its client says. Every step can be repeated, since the server can stop at any
 * moment: what is wanted is always stored first.
 *
 * Only this removes something from a client. Borrowed downloads are never changed there, and those without a title only when
 * a person asks for it.
 */
@SingleIn(ServerScope::class)
@Inject
class DownloadSteps(
    private val dao: AcquisitionDao,
    private val states: AcquisitionStates,
    private val importer: Importer,
    private val content: ContentCheck,
    private val secrets: SecretStore,
    private val removals: RemovalCheck,
    private val contents: DownloadContents,
    private val space: SpaceCheck,
    private val wantedDao: WantedTitleDao,
    private val clock: Clock,
) {
    private class Round(
        val connection: ConnectedDownloadClient,
        val acquisitions: List<AcquisitionRow>,
        val downloads: Map<AcquisitionId, ClientDownload>,
    ) {
        val settings: DownloadClientRow get() = connection.settings
        val progress = mutableListOf<AcquisitionProgress>()

        /** Whether the network seems to be away, which no torrent is to blame for. */
        var isOffline = false

        /** The job of Usenet that should be loading, but isn't. */
        var stuckId: String? = null

        /** What downloads that were started in this round still need. */
        var startedBytes = 0L
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val parser = ReleaseParser(clock)
    private val memory = TrackerMemory(clock)
    private val hasStarted = AtomicBoolean()

    /** Whether something was started since the last time that this was asked, so that its client has news in a moment. */
    internal fun takeStarted(): Boolean = hasStarted.getAndSet(false)

    internal fun keepOnly(ids: Set<AcquisitionId>) = memory.keepOnly(ids)

    /** @param acquisitions all that are in this client, or have to be sent to it. */
    internal suspend fun follow(
        answer: ClientAnswer,
        acquisitions: List<AcquisitionRow>,
    ) {
        if (answer.problem != null) return acquisitions.forEach { waitForClient(it) }
        val round = Round(answer.connection, acquisitions, answer.downloads)
        val (removed, open) = acquisitions.partition { it.state.isFinal }
        val stillThere = removed.filterNot { acquisition -> round.attempt(acquisition) { remove(acquisition) } == true }

        round.isOffline = round.hasStoppedAtOnce(open)
        round.stuckId = round.findStuckJob(open)
        val (unsent, sent) = open.partition { it.state == AcquisitionState.SENDING }
        for (acquisition in sent) {
            val download = round.downloads[acquisition.id]
            when {
                download == null -> round.attempt(acquisition) { followAbsent(acquisition) }
                acquisition.state == AcquisitionState.CHECKING -> round.followChecked(acquisition, download)
                else -> round.attempt(acquisition) { followPresent(acquisition, download) }
            }
        }
        dao.saveProgress(round.progress)

        // Else the client would say that it has the torrent already, and lose it afterwards.
        val removedHashes = stillThere.mapNotNull { it.infoHash }.toSet()
        round.sendAll(unsent.filter { it.infoHash !in removedHashes })
    }

    /** Whether nothing has loaded for a while and the last ones have stopped together. A single one can just have lost its sources. */
    private fun Round.hasStoppedAtOnce(acquisitions: List<AcquisitionRow>): Boolean {
        val running = acquisitions
            .filter { it.protocol == DownloadProtocol.TORRENT && it.state == AcquisitionState.DOWNLOADING }
            .mapNotNull { row -> downloads[row.id]?.takeIf { it.state in LOADING_STATES && !it.isQueued }?.let { row to it } }
        val isLoading = running.any { (row, download) ->
            download.loadedBytes > row.loadedBytes || (download.state == ClientDownloadState.DOWNLOADING && download.bytesPerSecond > 0)
        }
        if (isLoading) return false
        val stops = running.mapNotNull { (row) -> row.progressAt }.sortedDescending()
        val last = stops.firstOrNull() ?: return false
        // Slow torrents get something now and then. A short limit can't wait that long.
        val quietTime = minOf(SAME_TIME, settings.stalledLimitMinutes.minutes / 2)
        val quietSince = clock.now() - last
        return stops.count { last - it <= SAME_TIME } > 1 && quietSince >= quietTime && quietSince < LONGEST_OUTAGE + quietTime
    }

    private suspend fun Round.findStuckJob(acquisitions: List<AcquisitionRow>): String? {
        val idle = acquisitions
            .filter { it.protocol == DownloadProtocol.USENET && it.state == AcquisitionState.DOWNLOADING }
            .mapNotNull { row -> downloads[row.id]?.takeIf { it.isIdleSince(row) } }
        if (idle.isEmpty()) return null
        return try {
            connection.ask { listOfNotNull(findCurrent(idle.map { it.id }.toSet())) }.firstOrNull()
        } catch (_: DownloadClientException) {
            // Nobody knows why nothing is loaded then.
            null
        }
    }

    private fun ClientDownload.isIdleSince(acquisition: AcquisitionRow): Boolean =
        state in USENET_LOADING_STATES && waitsFor == null && loadedBytes == acquisition.loadedBytes

    /** The settings of the client were deleted, or there is none for new downloads. */
    internal suspend fun followWithoutClient(acquisition: AcquisitionRow) {
        when {
            acquisition.state.isFinal -> states.endRemoval(acquisition)
            acquisition.state == AcquisitionState.SENDING -> waitForClient(acquisition)
            else -> finishAbsent(acquisition, AcquisitionReason.CLIENT_DELETED)
        }
    }

    private suspend fun Round.followChecked(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ) {
        if (!memory.canTry(acquisition.id)) return
        val result = attempt(acquisition, onRefusal = { countRefusedCheck(acquisition) }) { followPresent(acquisition, download) }
        if (result != null) memory.forgetAttempts(acquisition.id)
    }

    private suspend fun countRefusedCheck(acquisition: AcquisitionRow) {
        if (memory.countAttempt(acquisition.id) < MAX_CHECKS) return
        memory.forgetAttempts(acquisition.id)
        stopForPerson(acquisition, AcquisitionReason.CLIENT_ERROR)
    }

    /**
     * @param onRefusal when the client answers, but doesn't do it.
     * @return null when it couldn't be done. It's tried again in the next round.
     */
    private suspend fun <T : Any> Round.attempt(
        acquisition: AcquisitionRow,
        onRefusal: suspend () -> Unit = {},
        step: suspend Round.() -> T,
    ): T? {
        try {
            return step()
        } catch (e: DownloadClientException) {
            if (e.problem in CLIENT_PROBLEMS) {
                waitForClient(acquisition)
            } else {
                logger.info("{} refused a step of the download {}: {}", settings.name, acquisition.id, e.problem)
                onRefusal()
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Messages can have names and links.
            logger.warn("The download {} can't be followed: {}", acquisition.id, e::class.simpleName)
        }
        return null
    }

    private suspend fun waitForClient(acquisition: AcquisitionRow) {
        memory.countNothing(acquisition.id)
        if (acquisition.state in CLIENT_STATES) states.setWaiting(acquisition, AcquisitionWaitingReason.CLIENT_UNREACHABLE)
    }

    // Sending

    private suspend fun Round.sendAll(waiting: List<AcquisitionRow>) {
        var active = acquisitions.count { it.isActive }
        // What a person asked for first, then the best and newest.
        val order = compareBy<AcquisitionRow> { it.chosenBy == ChosenBy.SERVER }
            .thenBy { it.tier ?: Int.MAX_VALUE }
            .thenByDescending { it.publishedAt ?: it.createdAt }
        for (acquisition in waiting.sortedWith(order)) {
            // One that was sent before can be there already.
            val hasToWait = acquisition.metadataId != null && acquisition.sendCount == 0 && active >= MAX_ACTIVE
            if (hasToWait) {
                states.setWaiting(acquisition, AcquisitionWaitingReason.TOO_MANY_DOWNLOADS)
            } else if (memory.canTry(acquisition.id)) {
                attempt(acquisition) { send(acquisition) }
                if (acquisition.metadataId != null) active++
            }
        }
    }

    private suspend fun Round.send(acquisition: AcquisitionRow) {
        val present = downloads[acquisition.id]
        if (present != null) return confirm(acquisition, present.id)
        // Stored before, so that a crash in between isn't taken for a new download.
        val counted = dao.update(acquisition.id, setOf(AcquisitionState.SENDING)) {
            it.copy(sendCount = it.sendCount + 1, clientId = settings.id)
        } ?: return
        val stored = dao.findSource(counted.id)?.let(secrets::decryptSource)
        val storedPassword = stored?.password
        val source = stored?.toSource()
        if (source == null) {
            fail(counted, AcquisitionReason.CLIENT_ERROR, download = null)
            return
        }
        val hasTitle = counted.metadataId != null
        val request = DownloadRequest(source, tagOf(counted.id), counted.releaseTitle).apply {
            waitsForStart = hasTitle && connection.abilities.canWaitForStart
            isManaged = hasTitle
            password = storedPassword
        }
        try {
            confirm(counted, connection.ask { add(request) })
        } catch (e: AlreadyAddedException) {
            borrow(counted, e.id)
        } catch (e: DownloadClientException) {
            when {
                e.problem in CLIENT_PROBLEMS -> {
                    // Not an attempt, but it can have arrived.
                    dao.update(counted.id, setOf(AcquisitionState.SENDING)) { it.copy(sendCount = acquisition.sendCount.coerceAtLeast(1)) }
                    throw e
                }

                e.problem in SOURCE_PROBLEMS || counted.sendCount >= MAX_SENDS -> {
                    memory.forgetAttempts(counted.id)
                    stopForPerson(counted, AcquisitionReason.CLIENT_REFUSED)
                }

                else -> {
                    memory.countAttempt(counted.id)
                    throw e
                }
            }
        }
    }

    private suspend fun Round.confirm(
        acquisition: AcquisitionRow,
        key: String,
    ) {
        memory.forgetAttempts(acquisition.id)
        states.move(acquisition.id, AcquisitionState.SENDING, AcquisitionState.CHECKING) {
            it.copy(clientId = settings.id, clientKey = key)
        }
    }

    /** Somebody else added it before, so it's only read from now on. */
    private suspend fun Round.borrow(
        acquisition: AcquisitionRow,
        key: String,
    ) {
        states.move(acquisition.id, AcquisitionState.SENDING, AcquisitionState.CHECKING) {
            it.copy(clientId = settings.id, clientKey = key, isBorrowed = true)
        }
    }

    // Following

    private suspend fun Round.followPresent(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ) {
        if (acquisition.state == AcquisitionState.IMPORTING) {
            stopSeeding(acquisition, download)
            return
        }
        val progress = readProgress(acquisition, download)
        val present = saveDetails(acquisition, download)
        if (present.waitingReason == AcquisitionWaitingReason.CLIENT_UNREACHABLE) states.setWaiting(present, null)
        val hasMoved = when (present.state) {
            AcquisitionState.CHECKING -> check(present, download, progress)

            AcquisitionState.DOWNLOADING -> load(present, download, progress).also { hasEnded ->
                if (!hasEnded) showWaiting(present, download)
            }

            AcquisitionState.SEEDING -> seed(stopSeeding(present, download), download)

            AcquisitionState.NEEDS_ATTENTION -> continueAfterProblem(stopSeeding(present, download), download)

            else -> false
        }
        // It would overwrite what the new state starts with.
        if (!hasMoved && progress.differsFrom(present)) this.progress += progress
    }

    private suspend fun showWaiting(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ) {
        val reason = download.waitsFor?.toReason()
        if (reason != null || acquisition.waitingReason in WAITING_IN_CLIENT) states.setWaiting(acquisition, reason)
    }

    private fun Round.readProgress(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): AcquisitionProgress {
        val elapsed = memory.countPresent(acquisition.id)
        val hasMore = download.loadedBytes > acquisition.loadedBytes
        val isUsenet = acquisition.protocol == DownloadProtocol.USENET
        val hasNews = isUsenet && hasNewsOfJob(acquisition, download)
        val isLoading = if (isUsenet) isStuck(download) else download.state in LOADING_STATES + ClientDownloadState.LOADING_METADATA
        // What comes now is something else to wait for.
        val hasNewMetadata = acquisition.clientState == ClientDownloadState.LOADING_METADATA.toModel() &&
            download.state != ClientDownloadState.LOADING_METADATA
        val isChecked = acquisition.state == AcquisitionState.CHECKING
        val limit = if (isChecked) settings.metadataLimitMinutes.minutes else settings.findIdleLimit(acquisition.progressAt, download)
        // Like when the computer was asleep. Nobody knows what happened meanwhile, so that alone is no reason to give up.
        val hasMissedAll = elapsed >= limit && !acquisition.isSuperseded
        val hasSize = download.sizeBytes > 0
        return AcquisitionProgress(
            id = acquisition.id,
            clientState = download.state.toModel(),
            sizeBytes = if (hasSize) download.sizeBytes else acquisition.sizeBytes,
            leftBytes = if (hasSize) download.leftBytes else acquisition.leftBytes,
            progressAt = if (hasMore) clock.now() else acquisition.progressAt,
            idleSeconds = when {
                hasMore || hasNewMetadata || hasNews -> 0
                !isLoading || download.isQueued -> acquisition.idleSeconds
                hasMissedAll -> 0
                isOffline -> acquisition.idleSeconds
                else -> acquisition.idleSeconds + elapsed.inWholeSeconds
            },
        )
    }

    /** Whether a job of Usenet goes on. Its size changes when more is needed to repair it, and what is loaded when it's checked. */
    private fun hasNewsOfJob(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): Boolean {
        val isProcessed = download.state in PROCESSING_STATES
        val hasNewActivity = isProcessed && memory.hasNewActivity(acquisition.id, "${download.state} ${download.message}")
        val wasProcessed = PROCESSING_STATES.any { it.toModel() == acquisition.clientState }
        return hasNewActivity || isProcessed != wasProcessed || download.loadedBytes != acquisition.loadedBytes
    }

    /** Whether nothing but the job itself is known to keep it from going on. */
    private fun Round.isStuck(download: ClientDownload): Boolean =
        when (download.state) {
            ClientDownloadState.LOADING_METADATA -> download.waitsFor == null
            in USENET_LOADING_STATES -> download.id == stuckId
            else -> download.state in PROCESSING_STATES && !download.isQueued
        }

    /** What changes in a client: the hash and name of a magnet link, the folder, and whether it's private. */
    private suspend fun saveDetails(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): AcquisitionRow {
        val hasName = acquisition.releaseTitle == UNNAMED_RELEASE &&
            download.state != ClientDownloadState.LOADING_METADATA &&
            download.name.isNotBlank()

        fun AcquisitionRow.withDetails(): AcquisitionRow {
            val row = copy(
                clientKey = download.id,
                infoHash = infoHash.takeIf { it in download.infoHashes } ?: download.infoHashes.firstOrNull() ?: infoHash,
                isPrivate = download.isPrivate ?: isPrivate,
                folder = download.folder ?: folder,
            )
            if (!hasName) return row
            val name = cleanReleaseTitle(download.name) ?: return row
            return row.copy(releaseTitle = name, release = parser.readName(name))
        }
        if (acquisition.withDetails() == acquisition) return acquisition
        return dao.update(acquisition.id) { it.withDetails() } ?: acquisition
    }

    /** @return whether the state was changed, by this or by somebody else meanwhile. */
    private suspend fun Round.check(
        acquisition: AcquisitionRow,
        download: ClientDownload,
        progress: AcquisitionProgress,
    ): Boolean {
        // Nobody knows what it should have.
        if (acquisition.metadataId == null) return startLoading(acquisition, progress)
        when (download.state) {
            ClientDownloadState.FAILED, ClientDownloadState.FILES_MISSING -> return stop(acquisition, download)
            ClientDownloadState.LOADING_METADATA -> return waitForFiles(acquisition, download, progress)
            else -> Unit
        }
        val files = connection.ask { findFiles(download.id) }
        if (files.isEmpty() && connection.abilities.listsFinalFiles) return waitForFiles(acquisition, download, progress)
        val result = if (files.isEmpty()) ContentResult(problem = null) else content.check(acquisition, files)
        result.problem?.let { return refuse(acquisition, download, it) }
        if (result.missingItems.isNotEmpty()) dao.setItemState(acquisition.id, result.missingItems, AcquisitionItemState.NOT_INCLUDED)
        if (acquisition.isBorrowed) return startLoading(acquisition, progress)

        // qBittorrent stops a moment after the metadata has arrived, and would do so after the start as well.
        val isStopping = acquisition.protocol == DownloadProtocol.TORRENT &&
            download.state in RUNNING_STATES &&
            download.loadedBytes == 0L &&
            progress.idleSeconds.seconds < maxOf(settings.metadataLimitMinutes.minutes, MIN_STOPPING_TIME)
        if (isStopping) return false

        val skipped = if (connection.abilities.canSkipFiles) result.skippedFiles else emptySet()
        val needed = (download.leftBytes - files.filter { it.index in skipped }.sumOf { it.leftBytes }).coerceAtLeast(0)
        val lacks = findMissingSpace(acquisition, needed)
        if (lacks != null) {
            states.setWaiting(acquisition, lacks)
            return false
        }
        val isStopped = download.state == ClientDownloadState.WAITING_FOR_START || download.state == ClientDownloadState.PAUSED ||
            // A torrent whose files are there already, which should be shared.
            (download.state == ClientDownloadState.FINISHED && connection.abilities.seeds)
        if (connection.abilities.seeds && acquisition.hadFiles == null) {
            hadFiles(download, files)?.let { hadFiles -> dao.update(acquisition.id) { it.copy(hadFiles = hadFiles) } }
        }
        if (isStopped || skipped.isNotEmpty()) {
            connection.ask { start(download.id, skipped) }
            hasStarted.set(true)
        }
        startedBytes += needed
        return startLoading(acquisition, progress)
    }

    /** Whether there is something where the client is going to write to. Null when the server doesn't see one of the folders. */
    private suspend fun Round.hadFiles(
        download: ClientDownload,
        files: List<ClientFile>,
    ): Boolean? {
        if (download.loadedBytes > 0) return true
        val folders = listOfNotNull(download.folder, download.finalFolder)
        val hasFile = folders.any { folder ->
            // The client creates empty files by itself.
            files.filter { it.sizeBytes > 0 }.any { file ->
                listOf(file.path, file.path + UNFINISHED_ENDING).any { connection.paths.toServer(folder, it)?.isPresent() == true }
            }
        }
        val isSure = folders.isNotEmpty() && folders.all { connection.paths.toServer(it)?.isPresent() == true }
        return if (hasFile) true else false.takeIf { isSure }
    }

    private suspend fun Round.waitForFiles(
        acquisition: AcquisitionRow,
        download: ClientDownload,
        progress: AcquisitionProgress,
    ): Boolean {
        if (acquisition.isBorrowed || progress.idleSeconds.seconds < settings.metadataLimitMinutes.minutes) return false
        return fail(acquisition, AcquisitionReason.NO_METADATA, download)
    }

    /** What has to change before the data can be loaded. Nobody waits for one of the server, so it leaves room for all others. */
    private suspend fun Round.findMissingSpace(
        acquisition: AcquisitionRow,
        bytes: Long,
    ): AcquisitionWaitingReason? {
        val isShort = AcquisitionWaitingReason.NOT_ENOUGH_SPACE
        if (!hasSpaceFor(bytes)) return isShort
        if (acquisition.chosenBy != ChosenBy.SERVER) return null
        val libraryId = acquisition.libraryId ?: return null
        val snapshot = space.openSnapshot(before = acquisition)
        val version = acquisition.versionId?.let { wantedDao.findVersion(it) }
        val library = space.findOfLibrary(libraryId, version, snapshot)
        if (library.state == LibraryState.DISCONNECTED) return AcquisitionWaitingReason.LIBRARY_DISCONNECTED
        val disk = library.space ?: return isShort
        if (disk.freeBytes - disk.reservedBytes - snapshot.keptBytes < maxOf(bytes, acquisition.sizeBytes ?: 0)) return isShort

        val free = connection.ask { listOfNotNull(findFreeBytes()) }.firstOrNull() ?: return isShort
        val factor = if (acquisition.protocol == DownloadProtocol.USENET) USENET_SPACE_FACTOR else 1
        return isShort.takeIf { free - space.countComingBytes(snapshot) - snapshot.keptBytes < bytes * factor }
    }

    private suspend fun Round.hasSpaceFor(bytes: Long): Boolean {
        if (bytes == 0L) return true
        val free = connection.ask { listOfNotNull(findFreeBytes()) }.firstOrNull() ?: return true
        val loading = acquisitions.filter { it.state == AcquisitionState.DOWNLOADING }.sumOf { it.leftBytes ?: 0L } + startedBytes
        // Archives need their size again to be unpacked.
        val factor = if (connection.abilities.listsFinalFiles) 1 else 2
        return free >= (bytes + loading) * factor + RESERVED_BYTES
    }

    private suspend fun startLoading(
        acquisition: AcquisitionRow,
        progress: AcquisitionProgress,
    ): Boolean {
        states.move(acquisition.id, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING) { it.with(progress) }
        return true
    }

    private suspend fun Round.load(
        acquisition: AcquisitionRow,
        download: ClientDownload,
        progress: AcquisitionProgress,
    ): Boolean {
        val isStopped = download.state == ClientDownloadState.FAILED || download.state == ClientDownloadState.FILES_MISSING
        return when {
            download.state.isComplete && download.leftBytes == 0L -> {
                complete(acquisition, download, progress)
            }

            isStopped -> {
                stop(acquisition, download)
            }

            acquisition.metadataId == null || acquisition.isBorrowed -> {
                false
            }

            // It has waited long enough, but not for itself at the moment.
            acquisition.protocol == DownloadProtocol.USENET && !isStuck(download) -> {
                false
            }

            else -> {
                checkIdleTime(acquisition, download, progress)
            }
        }
    }

    private suspend fun Round.checkIdleTime(
        acquisition: AcquisitionRow,
        download: ClientDownload,
        progress: AcquisitionProgress,
    ): Boolean {
        val hasSources = progress.idleSeconds.seconds < settings.findIdleLimit(progress.progressAt, download)
        if (hasSources) {
            // Loading again after all.
            if (progress.idleSeconds == 0L) states.setSuperseded(acquisition, false)
            return false
        }
        if (!isKeptForSite(acquisition, download)) return fail(acquisition, AcquisitionReason.STALLED, download)
        states.setSuperseded(acquisition, true)
        return false
    }

    /** Private trackers count it against their users when a torrent is removed after it has loaded something. */
    private fun isKeptForSite(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): Boolean =
        acquisition.protocol == DownloadProtocol.TORRENT &&
            acquisition.isForPrivateTracker(download.isPrivate) &&
            download.loadedBytes > 0

    private suspend fun Round.complete(
        acquisition: AcquisitionRow,
        download: ClientDownload,
        progress: AcquisitionProgress,
    ): Boolean {
        val isTorrent = connection.abilities.seeds
        val hasTitle = acquisition.metadataId != null
        if (hasTitle && !connection.abilities.listsFinalFiles) {
            val folder = download.folder?.takeIf { download.isFolderExclusive }?.let(connection.paths::toServer)
            folder?.let { content.checkFinished(acquisition, it) }?.let { return refuse(acquisition, download, it) }
        }
        val next = when {
            hasTitle -> AcquisitionState.IMPORTING
            isTorrent -> AcquisitionState.SEEDING
            else -> AcquisitionState.FINISHED
        }
        // Another release has taken its place, so whoever chose this one, it may not replace a better file anymore.
        val isLate = hasTitle && dao.hasNext(acquisition.id)
        val now = clock.now()
        val completed = states.move(acquisition.id, AcquisitionState.DOWNLOADING, next) {
            it.with(progress).copy(
                completedAt = now,
                isSuperseded = false,
                startedBy = if (isLate) AcquisitionStart.NEXT_RELEASE else it.startedBy,
            )
        }
        if (completed != null && hasTitle) {
            try {
                stopSeeding(completed, download)
            } finally {
                importer.request(acquisition.id)
            }
        }
        return true
    }

    /**
     * Stops a complete torrent that isn't seeded, or starts it again when that was changed. Only once each, so that a person
     * can do something else in the client.
     */
    private suspend fun Round.stopSeeding(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): AcquisitionRow {
        if (acquisition.protocol != DownloadProtocol.TORRENT || acquisition.completedAt == null || !download.state.isComplete) {
            return acquisition
        }
        // One without the tag belongs to a person by now.
        if (acquisition.isBorrowed || tagOf(acquisition.id) !in download.tags) return acquisition
        val isStopped = !acquisition.isSeeded(settings, download.isPrivate)
        if (isStopped == acquisition.isStopped || !memory.canTry(acquisition.id)) return acquisition
        try {
            connection.ask { if (isStopped) pause(download.id) else resume(download.id) }
        } catch (e: DownloadClientException) {
            if (e.problem in CLIENT_PROBLEMS) throw e
            // The import works with a torrent that runs as well.
            memory.countAttempt(acquisition.id)
            logger.info("{} didn't stop or start the download {}: {}", settings.name, acquisition.id, e.problem)
            return acquisition
        }
        memory.forgetAttempts(acquisition.id)
        return dao.update(acquisition.id) { it.copy(isStopped = isStopped, keptReason = null) } ?: acquisition
    }

    private suspend fun Round.seed(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): Boolean {
        if (acquisition.isBorrowed) return finishSeeding(acquisition, removal = null)
        if (acquisition.metadataId == null || acquisition.importedAt == null || !download.state.isComplete) return false
        if (!acquisition.isSeeded(settings, download.isPrivate)) {
            return settings.removesFinished && acquisition.isStopped && removeImported(acquisition)
        }
        val goal = acquisition.findGoal(settings, download.isPrivate) ?: return false
        if (!goal.isReached(download.ratio, download.seededSeconds?.seconds)) return false
        return removeImported(acquisition)
    }

    /** Only when the library has everything. */
    private suspend fun Round.removeImported(acquisition: AcquisitionRow): Boolean =
        when (val result = removals.check(acquisition)) {
            RemovalCheck.Result.Removable -> {
                finishSeeding(acquisition, AcquisitionRemoval.WITH_FILES)
            }

            RemovalCheck.Result.Unknown -> {
                false
            }

            is RemovalCheck.Result.Kept -> {
                if (acquisition.keptReason != result.reason) {
                    logger.info("The download {} stays in {}: {}", acquisition.id, settings.name, result.reason)
                    dao.update(acquisition.id, setOf(AcquisitionState.SEEDING)) { it.copy(keptReason = result.reason) }
                }
                false
            }
        }

    private suspend fun finishSeeding(
        acquisition: AcquisitionRow,
        removal: AcquisitionRemoval?,
    ): Boolean {
        states.move(acquisition.id, AcquisitionState.SEEDING, AcquisitionState.FINISHED, removal = removal) { it.copy(keptReason = null) }
        return true
    }

    /** A person solved it in the client, like by making space. */
    private suspend fun continueAfterProblem(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): Boolean {
        if (download.state in STOPPED_STATES || acquisition.completedAt != null || acquisition.reason !in SOLVED_IN_CLIENT) return false
        states.move(acquisition.id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.CHECKING)
        return true
    }

    // Ending

    /** The client can't go on. */
    private suspend fun Round.stop(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): Boolean {
        val failure = download.failure ?: ClientDownloadFailure.OTHER
        // Somebody stopped it there.
        val reason = failure.toReason() ?: AcquisitionReason.REMOVED_IN_CLIENT
        if (!reason.isFaultOfRelease || acquisition.metadataId == null) return stopForPerson(acquisition, reason)
        return fail(acquisition, reason, download)
    }

    private suspend fun Round.refuse(
        acquisition: AcquisitionRow,
        download: ClientDownload,
        problem: ContentProblem,
    ): Boolean {
        // Only the person who chose the title can tell what the files are.
        val isAsked = problem.reason == AcquisitionReason.WRONG_CONTENT && acquisition.isChosenForTitle
        if (isAsked) return stopForPerson(acquisition, problem.reason, problem.detail)
        return fail(acquisition, problem.reason, download, problem.detail)
    }

    private suspend fun stopForPerson(
        acquisition: AcquisitionRow,
        reason: AcquisitionReason,
        detail: String? = null,
    ): Boolean {
        states.move(acquisition.id, acquisition.state, AcquisitionState.NEEDS_ATTENTION, reason, detail)
        return true
    }

    private suspend fun Round.fail(
        acquisition: AcquisitionRow,
        reason: AcquisitionReason,
        download: ClientDownload?,
        detail: String? = null,
    ): Boolean {
        // Without a download, nothing can stay.
        val keptReason = download?.takeIf { reason.isFaultOfRelease }?.let { acquisition.findReasonToKeep(settings, reason, it) }
        // Nobody follows it afterwards, so this comes first.
        val isStopped = keptReason != null && stopLoading(acquisition, download)
        val failed = states.move(
            id = acquisition.id,
            from = acquisition.state,
            to = AcquisitionState.FAILED,
            reason = reason,
            reasonDetail = detail,
            removal = AcquisitionRemoval.WITH_REFUSED_FILES.takeIf { keptReason == null && reason.isFaultOfRelease },
            event = AcquisitionEventKind.FAILED,
            blocking = findBlocking(reason),
        ) { if (keptReason != null) it.keptAs(download, isStopped).copy(keptReason = keptReason) else it.copy(keptReason = null) }
        if (failed != null) logger.info("The download {} failed: {}", acquisition.id, reason)
        return true
    }

    /**
     * Stops a torrent that can't be used, but has to stay. One that is complete goes on seeding, and what a person downloaded
     * without a title is still theirs.
     *
     * @return whether it loads nothing anymore.
     */
    private suspend fun Round.stopLoading(
        acquisition: AcquisitionRow,
        download: ClientDownload,
    ): Boolean {
        val isOurs = !acquisition.isBorrowed && acquisition.startedBy != AcquisitionStart.ASSIGNED && download.isStillOf(acquisition)
        val isComplete = download.state.isComplete || (download.sizeBytes > 0 && download.leftBytes == 0L)
        if (!connection.abilities.seeds || !isOurs || isComplete) return false
        if (download.state in IDLE_STATES) return true
        return try {
            connection.ask { pause(download.id) }
            true
        } catch (e: DownloadClientException) {
            if (e.problem in CLIENT_PROBLEMS) throw e
            logger.warn("{} didn't stop the refused download {}: {}", settings.name, acquisition.id, e.problem)
            false
        }
    }

    private fun findBlocking(reason: AcquisitionReason): ReleaseBlocking? =
        when (reason) {
            AcquisitionReason.DANGEROUS_FILE -> ReleaseBlocking(expiresAt = null, isForAllTitles = true)

            AcquisitionReason.NO_METADATA,
            AcquisitionReason.STALLED,
            AcquisitionReason.INCOMPLETE,
            -> ReleaseBlocking(expiresAt = clock.now() + BLOCKED_FOR_NOW)

            else -> if (reason.isFaultOfRelease) ReleaseBlocking(expiresAt = null) else null
        }

    private suspend fun followAbsent(acquisition: AcquisitionRow) {
        if (acquisition.state == AcquisitionState.IMPORTING || acquisition.state == AcquisitionState.NEEDS_ATTENTION) return
        if (acquisition.waitingReason == AcquisitionWaitingReason.CLIENT_UNREACHABLE) states.setWaiting(acquisition, null)
        if (memory.countAbsent(acquisition.id)) finishAbsent(acquisition)
    }

    /** It's gone from the client, or the client from the settings. */
    private suspend fun finishAbsent(
        acquisition: AcquisitionRow,
        reason: AcquisitionReason = AcquisitionReason.REMOVED_IN_CLIENT,
    ) {
        when (acquisition.state) {
            AcquisitionState.SEEDING -> {
                finishSeeding(acquisition, removal = null)
            }

            AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING -> {
                if (acquisition.metadataId != null) {
                    stopForPerson(acquisition, reason)
                } else {
                    states.move(
                        id = acquisition.id,
                        from = acquisition.state,
                        to = AcquisitionState.CANCELLED,
                        reason = reason,
                        event = AcquisitionEventKind.REMOVED,
                    )
                }
            }

            else -> {}
        }
    }

    /** @return whether nothing is left to remove. */
    private suspend fun Round.remove(acquisition: AcquisitionRow): Boolean {
        val download = downloads[acquisition.id]
        if (download == null) {
            val wasNeverSent = acquisition.clientKey == null && acquisition.sendCount == 0
            if (!wasNeverSent && !memory.countAbsent(acquisition.id)) return false
            if (acquisition.canHaveForgottenFiles) {
                if (!memory.canTry(acquisition.id)) return false
                if (acquisition.isRemovedAfterImport) checkRemoval(acquisition)?.let { return it }
                if (isStillNeeded(acquisition, download = null, withFiles = true)) return true
                if (hasChangedRemoval(acquisition)) return false
                memory.countAttempt(acquisition.id)
                connection.deleteForgottenFiles(tagOf(acquisition.id))
            }
            states.endRemoval(acquisition)
            return true
        }
        memory.countPresent(acquisition.id)
        val isUnfinished = acquisition.isRemovedUnfinished
        if (isUnfinished && download.state.isComplete) {
            keep(acquisition, download, AcquisitionKeptReason.FINISHED_AFTER_ALL)
            return true
        }
        val isTakenOver = acquisition.protocol == DownloadProtocol.TORRENT && !download.isStillOf(acquisition)
        if (!acquisition.isBorrowed && !isTakenOver) {
            if (!memory.canTry(acquisition.id)) return false
            // What is there before the server has started a torrent isn't from it.
            val isUnstarted = acquisition.clientRemoval == AcquisitionRemoval.WITH_REFUSED_FILES &&
                connection.abilities.seeds && acquisition.hadFiles == null
            var withFiles = acquisition.clientRemoval != AcquisitionRemoval.KEEP_FILES && !isUnstarted
            if (withFiles && acquisition.isRemovedAfterImport) {
                // The files can have been moved in the client since.
                checkRemoval(acquisition.copy(folder = download.folder ?: acquisition.folder))?.let { return it }
            }
            if (isStillNeeded(acquisition, download, withFiles)) return true
            if (withFiles && connection.abilities.seeds && contents.findOtherUse(settings.id, download.id) != OtherUse.NONE) {
                logger.info("The files of the download {} stay, as another torrent uses them or could", acquisition.id)
                withFiles = false
            }
            if (hasChangedRemoval(acquisition)) return false
            memory.countAttempt(acquisition.id)
            connection.remove(download.id, withFiles, isUnfinished)
            if (connection.ask { find(ids = setOf(download.id)) }.any { it.id == download.id }) return false
        }
        states.endRemoval(acquisition)
        return true
    }

    /** All the questions before a removal take time, in which a person can have decided to keep the files. */
    private suspend fun hasChangedRemoval(acquisition: AcquisitionRow): Boolean =
        dao.find(acquisition.id)?.clientRemoval != acquisition.clientRemoval

    /**
     * Hours can have passed since the last look at the library.
     *
     * @return null when the files can be deleted, otherwise whether nothing is left to remove.
     */
    private suspend fun Round.checkRemoval(acquisition: AcquisitionRow): Boolean? =
        when (val result = removals.check(acquisition)) {
            RemovalCheck.Result.Removable -> {
                null
            }

            RemovalCheck.Result.Unknown -> {
                false
            }

            is RemovalCheck.Result.Kept -> {
                keep(acquisition, download = null, result.reason)
                true
            }
        }

    /** Whether a download that failed has to stay after all. Settings, the library and what the client says can have changed since. */
    private suspend fun Round.isStillNeeded(
        acquisition: AcquisitionRow,
        download: ClientDownload?,
        withFiles: Boolean,
    ): Boolean {
        if (acquisition.clientRemoval != AcquisitionRemoval.WITH_REFUSED_FILES) return false
        val reason = acquisition.reason?.let { acquisition.findReasonToKeep(settings, it, download) }
            ?: (if (withFiles) removals.findReasonToKeep(acquisition, findPaths(acquisition, download)) else null)
            ?: return false
        keep(acquisition, download, reason)
        return true
    }

    private suspend fun Round.findPaths(
        acquisition: AcquisitionRow,
        download: ClientDownload?,
    ): List<DownloadedPath> {
        val folder = download?.folder ?: acquisition.folder
        if (!connection.abilities.seeds) return listOfNotNull(folder?.let { DownloadedPath(it.fileName, connection.paths.toServer(it)) })
        if (download == null) return emptyList()
        // Also those that weren't wanted, as they can have been there before.
        return connection.ask { findFiles(download.id) }.map { file ->
            DownloadedPath(file.path.fileName, folder?.let { connection.paths.toServer(it, file.path) }, file.sizeBytes)
        }
    }

    private suspend fun Round.keep(
        acquisition: AcquisitionRow,
        download: ClientDownload?,
        reason: AcquisitionKeptReason,
    ) {
        if (download != null) {
            val isStopped = acquisition.isStopped || stopLoading(acquisition, download)
            dao.update(acquisition.id) { it.keptAs(download, isStopped) }
        }
        logger.warn("The download {} stays in {} after all: {}", acquisition.id, settings.name, reason)
        states.endRemoval(acquisition, reason)
    }
}

/** How long nothing may happen. A job of Usenet that has its turn starts at once, so only its processing has another limit. */
private fun DownloadClientRow.findIdleLimit(
    progressAt: Instant?,
    download: ClientDownload,
): Duration {
    val isOther = if (protocol == DownloadProtocol.USENET) download.state in PROCESSING_STATES else progressAt == null
    return if (isOther) startLimitMinutes.minutes else stalledLimitMinutes.minutes
}

/** Not when a person has added the same torrent again, or has given the tag to another one. */
private fun ClientDownload.isStillOf(acquisition: AcquisitionRow): Boolean = tagOf(acquisition.id) in tags && canBe(acquisition)

private val ClientDownload.loadedBytes: Long get() = (sizeBytes - leftBytes).coerceAtLeast(0)

private val AcquisitionRow.loadedBytes: Long
    get() {
        val size = sizeBytes ?: return 0
        return (size - (leftBytes ?: size)).coerceAtLeast(0)
    }

/** With the size that it has, as nobody asks for it afterwards. */
private fun AcquisitionRow.keptAs(
    download: ClientDownload,
    isStopped: Boolean,
): AcquisitionRow {
    val hasSize = download.sizeBytes > 0
    return copy(
        isStopped = isStopped,
        sizeBytes = if (hasSize) download.sizeBytes else sizeBytes,
        leftBytes = if (hasSize) download.leftBytes else leftBytes,
    )
}

/** Counts for the limit of downloads at once. */
private val AcquisitionRow.isActive: Boolean
    get() = metadataId != null &&
        !isBorrowed &&
        !isSuperseded &&
        (state == AcquisitionState.CHECKING || state == AcquisitionState.DOWNLOADING)

/** Those without a title have nothing that their files could be compared with. */
private val AcquisitionRow.isChosenForTitle: Boolean
    get() = startedBy == AcquisitionStart.USER || startedBy == AcquisitionStart.ASSIGNED

/** Clients of Usenet don't delete finished files themselves, and can forget where they are. */
private val AcquisitionRow.canHaveForgottenFiles: Boolean
    get() = protocol == DownloadProtocol.USENET &&
        clientRemoval != null &&
        clientRemoval != AcquisitionRemoval.KEEP_FILES &&
        !isRemovedUnfinished &&
        !isBorrowed &&
        clientKey != null

/** A job of Usenet that was given up without an error, which can finish until it's removed. Nobody has refused its files then. */
private val AcquisitionRow.isRemovedUnfinished: Boolean
    get() = protocol == DownloadProtocol.USENET &&
        clientRemoval == AcquisitionRemoval.WITH_REFUSED_FILES &&
        reason in SOURCE_REASONS

/** By the server after the import, and not by a person. */
private val AcquisitionRow.isRemovedAfterImport: Boolean
    get() = state == AcquisitionState.FINISHED && reason != AcquisitionReason.BY_USER

private fun AcquisitionProgress.differsFrom(acquisition: AcquisitionRow): Boolean =
    acquisition.with(this) != acquisition || idleSeconds != acquisition.idleSeconds

private fun AcquisitionRow.with(progress: AcquisitionProgress): AcquisitionRow =
    copy(
        clientState = progress.clientState,
        sizeBytes = progress.sizeBytes,
        leftBytes = progress.leftBytes,
        progressAt = progress.progressAt,
    )

/**
 * Whether the torrent is shared after the download. Those of private trackers are, unless the client is set to the opposite
 * for them too, as it could cost the user their account there.
 *
 * @param isPrivate null when the client doesn't say it, which counts as private.
 */
internal fun AcquisitionRow.isSeeded(
    settings: DownloadClientRow,
    isPrivate: Boolean?,
): Boolean = !isUnwantedToSeed(settings) || (settings.seedsPrivate && isForPrivateTracker(isPrivate))

/** Nobody wants to seed it, whether or not that is possible. */
internal fun AcquisitionRow.isUnwantedToSeed(settings: DownloadClientRow): Boolean =
    !isBorrowed && metadataId != null && protocol == DownloadProtocol.TORRENT && !(seeds ?: settings.seeds)

private fun AcquisitionRow.isForPrivateTracker(isPrivate: Boolean?): Boolean =
    (isPrivate ?: this.isPrivate) != false || minimumRatio != null || minimumSeedMinutes != null

/** What qBittorrent can add to the names of files that aren't complete. */
internal const val UNFINISHED_ENDING = ".!qB"

/** Nothing in such a download was refused, it just doesn't go on. */
private val SOURCE_REASONS = setOf(AcquisitionReason.NO_METADATA, AcquisitionReason.STALLED)

private fun AcquisitionRow.findReasonToKeep(
    settings: DownloadClientRow,
    reason: AcquisitionReason,
    download: ClientDownload?,
): AcquisitionKeptReason? =
    findReasonToKeep(settings, reason, download?.isPrivate, hasLoaded = download != null && download.loadedBytes > 0)

/**
 * Why a download that failed stays in its client. Null when it can be removed with its files, if the library doesn't use them.
 *
 * @param isPrivate null when the client doesn't say it, which counts as private.
 */
internal fun AcquisitionRow.findReasonToKeep(
    settings: DownloadClientRow,
    reason: AcquisitionReason,
    isPrivate: Boolean?,
    hasLoaded: Boolean,
): AcquisitionKeptReason? {
    val isRefused = isUnwantedToSeed(settings) && reason !in SOURCE_REASONS
    return when {
        startedBy == AcquisitionStart.ASSIGNED && !isBorrowed -> AcquisitionKeptReason.ADDED_BY_PERSON

        protocol != DownloadProtocol.TORRENT -> null

        // Its site can count it against the user.
        isForPrivateTracker(isPrivate) && (hasLoaded || isRefused) -> AcquisitionKeptReason.PRIVATE_TRACKER

        isRefused && !settings.removesFinished -> AcquisitionKeptReason.REMOVAL_TURNED_OFF

        // Before the server has started it, nothing of it should be there.
        !isBorrowed && (hadFiles ?: hasLoaded) -> AcquisitionKeptReason.FILES_WERE_THERE

        else -> null
    }
}

/** How long it's seeded. Null when it stays until somebody removes it. */
internal fun AcquisitionRow.findGoal(
    settings: DownloadClientRow,
    isPrivate: Boolean?,
): SeedingGoal? {
    if (isBorrowed || metadataId == null || protocol != DownloadProtocol.TORRENT || !settings.removesFinished) return null
    return findSeedingGoal(
        // For whole seasons it has the one for them already.
        provider = seedingTargetOf(ratioGoal, seedMinutesGoal, needsBothGoals),
        providerForPacks = null,
        client = seedingTargetOf(settings.ratioGoal, settings.seedMinutesGoal),
        minimum = SeedingMinimum(minimumRatio, minimumSeedMinutes?.minutes),
        isPack = false,
        isPrivate = isPrivate ?: this.isPrivate,
    )
}
