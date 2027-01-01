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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.AcquisitionStates
import anystream.acquisition.SecretStore
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.toModel
import anystream.acquisition.importing.AcquisitionFiles
import anystream.acquisition.importing.DownloadContents
import anystream.acquisition.importing.Importer
import anystream.acquisition.importing.OtherUse
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseProtocol
import anystream.acquisition.release.ReleaseParser
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionEntry
import anystream.db.BlockedReleaseDao
import anystream.db.LibraryImportDao
import anystream.db.ReleaseBlocking
import anystream.db.WantedItemDao
import anystream.di.ServerScope
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRemoval
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.PresentFileVersion
import anystream.models.ProviderProblem
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.ClientStatus
import anystream.models.api.DownloadLibrary
import anystream.models.api.LoadingEpisodes
import anystream.models.api.PresentFileInfo
import anystream.models.api.TitleAcquisition
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration

/** How often a change is tried again when the state was changed meanwhile. */
private const val MAX_TRIES = 3

/** Those that are shown with a title, the most advanced one first. */
private val TITLE_STATES = listOf(
    AcquisitionState.IMPORTING,
    AcquisitionState.DOWNLOADING,
    AcquisitionState.CHECKING,
    AcquisitionState.SENDING,
    AcquisitionState.NEEDS_ATTENTION,
    AcquisitionState.FAILED,
)

/** Who wants something, and which titles and libraries they can use. */
class Requester(
    val userId: UserId?,
    val access: ContentAccess,
)

/**
 * The downloads of the server, for people who manage them. Everything that they can't see is treated as if it didn't exist.
 *
 * Throws an [anystream.acquisition.AcquisitionException] or a [anystream.acquisition.download.DownloadClientException] when
 * something isn't possible.
 */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionQueue(
    private val dao: AcquisitionDao,
    private val importDao: LibraryImportDao,
    private val states: AcquisitionStates,
    private val clients: DownloadClients,
    private val downloads: TrackedDownloads,
    private val targets: AcquisitionTargets,
    private val infos: AcquisitionInfos,
    private val tracker: AcquisitionTracker,
    private val importer: Importer,
    private val contents: DownloadContents,
    private val secrets: SecretStore,
    private val blockedDao: BlockedReleaseDao,
    private val itemDao: WantedItemDao,
    private val clock: Clock,
) {
    private val parser = ReleaseParser(clock)

    /** With the present speed and progress of the clients. @param states null for all that aren't finished or that somebody should know of. */
    suspend fun findAll(
        access: ContentAccess,
        states: Set<AcquisitionState>? = null,
    ): AcquisitionsResponse {
        val answers = downloads.findRecent()
        val entries = if (states == null) dao.findRelevant(access) else dao.findEntries(access, states)
        val ids = entries.map { it.acquisition.id }.toSet()
        val statuses = answers.map { answer ->
            val settings = answer.connection.settings
            val visible = answer.downloads.filterKeys { it in ids }.values
            ClientStatus(
                id = settings.id,
                name = settings.name,
                type = settings.type,
                protocol = settings.protocol,
                isWorking = answer.problem == null,
                problem = answer.problem?.toModel(),
                bytesPerSecond = visible.sumOf { it.bytesPerSecond },
                uploadBytesPerSecond = visible.sumOf { it.uploadBytesPerSecond },
            )
        }
        return AcquisitionsResponse(infos.create(entries), statuses)
    }

    suspend fun find(
        id: AcquisitionId,
        access: ContentAccess,
    ): AcquisitionInfo? = dao.findEntry(id, access)?.let { infos.create(listOf(it)).single() }

    /**
     * What is downloaded for movies, shows and episodes, without those that have nothing. Shows get the one that is the most
     * advanced of their episodes.
     */
    suspend fun findForTitles(
        ids: Collection<MetadataId>,
        access: ContentAccess,
        canManage: Boolean,
    ): Map<MetadataId, TitleAcquisition> {
        if (ids.isEmpty()) return emptyMap()
        val wanted = ids.toSet()
        // What is in the library already isn't of interest anymore, or never comes.
        val shown = dao.findRelevantByTitles(ids, access).filter { it.acquisition.state in TITLE_STATES }
        val otherReleases = infos.findOtherReleases(shown.map { it.acquisition })
        val replaced = dao.findWithNext(shown.filter { it.acquisition.isSuperseded }.map { it.acquisition.id })
        val entries = shown
            .filter { it.acquisition.state != AcquisitionState.FAILED || it.acquisition.id in otherReleases }
            .filter { it.acquisition.id !in replaced }
            .sortedWith(
                compareBy(
                    { it.acquisition.isOnlyKept },
                    { TITLE_STATES.indexOf(it.acquisition.state) },
                    { it.acquisition.leftBytes ?: Long.MAX_VALUE },
                ),
            )
        val found = HashMap<MetadataId, TitleAcquisition>()
        val episodes = infos.findOpenEpisodes(entries.filter { it.acquisition.metadataId in wanted })
        for ((acquisition, items) in entries) {
            val open = items.filter { it.state == AcquisitionItemState.WANTED }.map { it.metadataId }
            val titles = (listOfNotNull(acquisition.metadataId) + open).filter { it in wanted && it !in found }
            if (titles.isNotEmpty()) {
                val described = acquisition.describeForTitle(canManage, otherReleases[acquisition.id])
                titles.forEach { found[it] = if (it == acquisition.metadataId) described.with(episodes[acquisition.id]) else described }
            }
        }
        return found
    }

    private fun TitleAcquisition.with(episodes: List<LoadingEpisodes>?) =
        TitleAcquisition(
            state = state,
            progress = progress,
            secondsLeft = secondsLeft,
            acquisitionId = acquisitionId,
            isComplete = isComplete,
            reason = reason,
            otherRelease = otherRelease,
            isSuperseded = isSuperseded,
            episodes = episodes.orEmpty(),
        )

    private fun AcquisitionRow.describeForTitle(
        canManage: Boolean,
        otherRelease: OtherReleaseState?,
    ): TitleAcquisition {
        val download = downloads.findLast(this)?.takeIf { it.sizeBytes > 0 }
        val size = download?.sizeBytes ?: sizeBytes ?: 0L
        val left = download?.leftBytes ?: leftBytes
        return TitleAcquisition(
            state = state,
            progress = left?.takeIf { size > 0 }?.let { ((size - it).toFloat() / size).coerceIn(0f, 1f) },
            secondsLeft = download?.secondsLeft,
            acquisitionId = id.takeIf { canManage },
            isComplete = completedAt != null,
            reason = reason.takeIf { canManage },
            otherRelease = otherRelease,
            isSuperseded = isOnlyKept,
        )
    }

    /** The libraries for movies and shows that the user can choose. */
    suspend fun findLibraries(access: ContentAccess): List<DownloadLibrary> {
        val setUp = importDao.findAll().map { it.libraryId }.toSet()
        return targets.findLibraries(access).map { DownloadLibrary(it.id, it.name, it.mediaKind, isSetUp = it.id in setUp) }
    }

    /** What a person has to be shown before [add] or [assign] replaces it. */
    suspend fun findPresentFiles(
        target: AcquisitionTarget,
        releaseTitle: String?,
        access: ContentAccess,
    ): List<PresentFileInfo> = targets.findPresentFiles(target, releaseTitle?.let(::cleanReleaseTitle)?.let(parser::parse), access)

    /**
     * Stores the download and returns, it's sent in the background. The title gets a wanted version that isn't monitored when
     * it has none in the library.
     *
     * @param name of the release, null to use the one of the source.
     * @param password for unpacking, null when it's part of the name or there is none.
     * @param target null for a download without a title, which is never imported or removed.
     * @param seeds whether a torrent is seeded, null for what is set for the client.
     * @param replacedFiles those of [findPresentFiles] that the person has agreed to replace. All others stay.
     */
    suspend fun add(
        source: DownloadSource,
        name: String?,
        target: AcquisitionTarget?,
        requester: Requester,
        password: String? = null,
        seeds: Boolean? = null,
        replacedFiles: List<PresentFileInfo> = emptyList(),
    ): AcquisitionInfo {
        val found = target?.let { targets.find(it, requester.access) }
        val protocol = source.protocol.toModel()
        val connection = clients.findEnabled(protocol) ?: throw noClient()
        val hashes = findNewHashes(source)

        val names = listOfNotNull(name, source.findName())
        val titles = names.mapNotNull(::cleanReleaseTitle)
        // Files are often only named after a number, while the torrent itself has the real name.
        val title = titles.firstOrNull { it.describesRelease() } ?: titles.firstOrNull() ?: UNNAMED_RELEASE
        val acquisition = createRow(
            protocol = protocol,
            clientId = connection.settings.id,
            title = title,
            start = if (found == null) AcquisitionStart.UNLINKED else AcquisitionStart.USER,
            requester = requester,
        ).copy(
            infoHash = hashes.firstOrNull(),
            seeds = seeds.takeIf { protocol == DownloadProtocol.TORRENT },
            presentFiles = if (found == null) null else targets.findPresent(found, target, replacedFiles),
        )
        val usedPassword = password?.trim()?.ifEmpty { null } ?: names.firstNotNullOfOrNull(::findPassword)
        val stored = secrets.encryptSource(source, usedPassword.takeIf { protocol == DownloadProtocol.USENET })
        val blocked = blockedDao.findBlocking(found?.title?.id, protocol, acquisition.infoHash, title, clock.now())
        // A person can still have it, but should know.
        return store(acquisition, found, target, requester, stored, blocked?.reason)
    }

    /**
     * The same as [add] for a result of a search, which has a name and a provider already.
     *
     * Throws [AcquisitionProblem.RELEASE_REFUSED] when it's blocked, and [AcquisitionProblem.RELEASE_NOT_LOADED] when the
     * [source] is another torrent than the one that was chosen.
     */
    suspend fun addRelease(
        source: DownloadSource,
        release: ChosenRelease,
        target: AcquisitionTarget?,
        requester: Requester,
    ): AcquisitionInfo {
        val found = target?.let { targets.find(it, requester.access) }
        val protocol = source.protocol.toModel()
        val connection = clients.findEnabled(protocol) ?: throw noClient()
        val hashes = findNewHashes(source)
        val isOther = release.infoHash != null && hashes.isNotEmpty() && hashes.none { it.equals(release.infoHash, ignoreCase = true) }
        if (isOther) throw AcquisitionException(AcquisitionProblem.RELEASE_NOT_LOADED, ProviderProblem.UNEXPECTED_ANSWER)

        val title = cleanReleaseTitle(release.title) ?: UNNAMED_RELEASE
        val blocked = blockedDao.findBlocking(found?.title?.id, protocol, hashes.firstOrNull(), title, clock.now())
        val isRefused = blocked != null && (!release.ignoresBlocking || blocked.reason == AcquisitionReason.DANGEROUS_FILE)
        if (isRefused) throw AcquisitionException(AcquisitionProblem.RELEASE_REFUSED)

        val isTorrent = protocol == DownloadProtocol.TORRENT
        val acquisition = createRow(
            protocol = protocol,
            clientId = connection.settings.id,
            title = title,
            start = if (found == null) AcquisitionStart.UNLINKED else release.start,
            requester = requester,
        ).copy(
            chosenBy = release.chosenBy,
            infoHash = hashes.firstOrNull(),
            seeds = release.seeds.takeIf { isTorrent },
            searchId = release.searchId.takeIf { found != null },
            previousId = release.previousId,
            presentFiles = release.presentFiles,
            episodeOrder = release.episodeOrder,
            providerId = release.providerId,
            providerName = release.providerName,
            releaseKey = release.key,
            detailsUrl = release.detailsUrl,
            publishedAt = release.publishedAt,
            sizeBytes = release.sizeBytes,
            tier = release.tier,
            points = release.points,
            ratioGoal = release.seedingTarget?.ratio,
            seedMinutesGoal = release.seedingTarget?.time?.inWholeMinutesOrMax(),
            needsBothGoals = release.seedingTarget?.needsBoth == true,
            minimumRatio = release.seedingMinimum.ratio,
            minimumSeedMinutes = release.seedingMinimum.time?.inWholeMinutesOrMax(),
        )
        val password = if (isTorrent) null else listOfNotNull(release.title, source.findName()).firstNotNullOfOrNull(::findPassword)
        return store(acquisition, found, target, requester, secrets.encryptSource(source, password), blocked?.reason)
    }

    /** Fails when it isn't a torrent, or is being downloaded already. A torrent can have one hash for each version of the protocol. */
    private suspend fun findNewHashes(source: DownloadSource): Set<String> {
        val hashes = source.findHashes()
        if (source.protocol == ReleaseProtocol.TORRENT && hashes.isEmpty()) {
            throw DownloadClientException(DownloadClientProblem.INVALID_SOURCE, "It's neither a magnet link nor a torrent file")
        }
        val isKnown = hashes.any { dao.findByInfoHash(it)?.state?.isFinal == false }
        if (isKnown) throw AcquisitionException(AcquisitionProblem.ALREADY_DOWNLOADING)
        return hashes
    }

    private fun Duration.inWholeMinutesOrMax(): Int = inWholeMinutes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** Whether the name has more than a title. */
    private fun String.describesRelease(): Boolean {
        val release = parser.parse(this) ?: return false
        return release.year != null || release.episodes != null || release.quality.resolution != null || release.quality.source != null
    }

    private fun createRow(
        protocol: DownloadProtocol,
        clientId: DownloadClientId,
        title: String,
        start: AcquisitionStart,
        requester: Requester,
    ): AcquisitionRow =
        AcquisitionRow(
            id = AcquisitionId(ObjectId.next()),
            clientId = clientId,
            protocol = protocol,
            isBorrowed = false,
            state = AcquisitionState.SENDING,
            isSuperseded = false,
            sendCount = 0,
            startedBy = start,
            userId = requester.userId,
            keepsOthers = false,
            releaseTitle = title,
            release = if (title == UNNAMED_RELEASE) null else parser.readName(title),
            idleSeconds = 0,
            needsBothGoals = false,
            isStopped = false,
            createdAt = clock.now(),
            chosenBy = ChosenBy.PERSON,
        )

    private suspend fun store(
        acquisition: AcquisitionRow,
        found: FoundTarget?,
        target: AcquisitionTarget?,
        requester: Requester,
        source: String? = null,
        blockedReason: AcquisitionReason? = null,
    ): AcquisitionInfo {
        val row = if (found == null || target == null) acquisition else acquisition.withTarget(found, target, requester)
        val items = if (found == null || target == null) emptyList() else targets.findItems(found, target, row.readRelease())
        if (!states.add(row, items, source)) throw AcquisitionException(AcquisitionProblem.ALREADY_DOWNLOADING)
        tracker.wake()
        return describe(row, blockedReason)
    }

    private suspend fun AcquisitionRow.withTarget(
        found: FoundTarget,
        target: AcquisitionTarget,
        requester: Requester,
    ): AcquisitionRow {
        val version = targets.addVersion(found, requester)
        return copy(
            metadataId = found.title.id,
            title = found.title.title,
            libraryId = version.libraryId,
            versionId = version.id,
            keepsOthers = target.keepsOthers,
            episodeOrder = episodeOrder ?: targets.findConfirmedOrder(found),
        )
    }

    private suspend fun describe(
        acquisition: AcquisitionRow,
        blockedReason: AcquisitionReason? = null,
    ): AcquisitionInfo = infos.create(listOf(AcquisitionEntry(acquisition, dao.findItems(acquisition.id))), blockedReason).single()

    /**
     * Takes over a download that is in a client already. One that the server added without a title keeps its record. Others
     * are borrowed: their files are imported, but they are never changed or removed there.
     *
     * @param clientKey the id in the client.
     * @param replacedFiles see [add].
     */
    suspend fun assign(
        clientId: DownloadClientId,
        clientKey: String,
        target: AcquisitionTarget,
        requester: Requester,
        replacedFiles: List<PresentFileInfo> = emptyList(),
    ): AcquisitionInfo {
        val found = targets.find(target, requester.access)
        val files = targets.findPresent(found, target, replacedFiles)
        val connection = clients.find(clientId)?.takeIf { it.settings.isEnabled } ?: throw noClient()
        val download = connection.ask { find(ids = setOf(clientKey)) }.find { it.id == clientKey }
            ?: throw DownloadClientException(DownloadClientProblem.NOT_FOUND, "The client doesn't have this download")
        val present = dao.findByClient(clientId)[clientKey]
        if (present != null && !present.state.isFinal && present.metadataId != null) {
            throw AcquisitionException(AcquisitionProblem.ALREADY_DOWNLOADING)
        }
        // It would be removed from the client together with the new files.
        if (present?.clientRemoval != null) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        // A person can have removed it and added it again, which only the tag tells. One of Usenet has a new id then.
        val isOwn = present != null && !present.isBorrowed && present.metadataId == null &&
            (present.protocol == DownloadProtocol.USENET || tagOf(present.id) in download.tags)
        if (present != null && (isOwn || !present.state.isFinal)) return link(present, found, target, requester, files)

        val acquisition = createRow(
            protocol = connection.settings.protocol,
            clientId = clientId,
            title = cleanReleaseTitle(download.name) ?: UNNAMED_RELEASE,
            start = AcquisitionStart.ASSIGNED,
            requester = requester,
        ).copy(
            clientKey = download.id,
            infoHash = download.infoHashes.firstOrNull(),
            isBorrowed = true,
            isPrivate = download.isPrivate,
            state = AcquisitionState.CHECKING,
            clientState = download.state.toModel(),
            sizeBytes = download.sizeBytes.takeIf { it > 0 },
            leftBytes = download.leftBytes.takeIf { download.sizeBytes > 0 },
            folder = download.folder,
            presentFiles = files,
        )
        return store(acquisition, found, target, requester)
    }

    /** Gives a title to a download that had none, also when its data was complete before. */
    private suspend fun link(
        present: AcquisitionRow,
        found: FoundTarget,
        target: AcquisitionTarget,
        requester: Requester,
        presentFiles: List<PresentFileVersion>,
    ): AcquisitionInfo {
        val linked = present.withTarget(found, target, requester)
        val next = if (present.state == AcquisitionState.SENDING) AcquisitionState.SENDING else AcquisitionState.CHECKING
        val moved = states.move(
            id = present.id,
            from = present.state,
            to = next,
            event = AcquisitionEventKind.STARTED,
            userId = requester.userId,
            items = targets.findItems(found, target, present.readRelease()),
        ) {
            it.copy(
                metadataId = linked.metadataId,
                title = linked.title,
                libraryId = linked.libraryId,
                versionId = linked.versionId,
                keepsOthers = linked.keepsOthers,
                episodeOrder = linked.episodeOrder,
                startedBy = AcquisitionStart.ASSIGNED,
                chosenBy = ChosenBy.PERSON,
                userId = requester.userId,
                completedAt = null,
                presentFiles = presentFiles,
            )
        } ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        tracker.wake()
        return describe(moved)
    }

    suspend fun pause(
        id: AcquisitionId,
        access: ContentAccess,
    ) = change(id, access) { key -> pause(key) }

    suspend fun resume(
        id: AcquisitionId,
        access: ContentAccess,
    ) = change(id, access) { key -> resume(key) }

    private suspend fun change(
        id: AcquisitionId,
        access: ContentAccess,
        request: suspend DownloadClient.(key: String) -> Unit,
    ) {
        val acquisition = findRow(id, access)
        val clientState = downloads.findLast(acquisition)?.state?.toModel() ?: acquisition.clientState
        val key = acquisition.clientKey
        if (key == null || !acquisition.canPause(clientState)) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        findConnection(acquisition).ask { request(key) }
        tracker.wake()
    }

    /** Does the last step of a download that needs attention again. Files in the way stay, see [AcquisitionFiles.replace]. */
    suspend fun retry(
        id: AcquisitionId,
        requester: Requester,
    ) {
        val acquisition = findRow(id, requester.access)
        if (acquisition.state != AcquisitionState.NEEDS_ATTENTION) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val key = acquisition.clientKey
        val next = when {
            acquisition.completedAt != null -> AcquisitionState.IMPORTING
            key == null -> AcquisitionState.SENDING
            else -> AcquisitionState.CHECKING
        }
        // A complete torrent can have lost its files, like when the client was stopped while it moved them.
        val hasStopped = when (next) {
            AcquisitionState.CHECKING -> {
                acquisition.reason in CLIENT_FAILURES
            }

            AcquisitionState.IMPORTING -> {
                acquisition.protocol == DownloadProtocol.TORRENT &&
                    acquisition.reason == AcquisitionReason.CLIENT_ERROR
            }

            else -> {
                false
            }
        }
        val isStarted = hasStopped && key != null && !acquisition.isBorrowed
        if (isStarted) findConnection(acquisition).ask { retry(key) }
        states.move(id, AcquisitionState.NEEDS_ATTENTION, next, userId = requester.userId) {
            // One that isn't seeded is stopped again.
            it.copy(sendCount = if (next == AcquisitionState.SENDING) 0 else it.sendCount, isStopped = it.isStopped && !isStarted)
        } ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        if (acquisition.reason == AcquisitionReason.FILE_DELETED) allowDeleted(acquisition)
        if (next == AcquisitionState.IMPORTING) {
            importer.request(id)
        } else {
            tracker.wake()
        }
    }

    /** The person wants the movie or all of the episodes although files of them were deleted. */
    private suspend fun allowDeleted(acquisition: AcquisitionRow) {
        val versionId = acquisition.versionId ?: return
        // The import can have noticed it before the library.
        val deleted = dao.findFiles(acquisition.id).filter { it.problem == AcquisitionReason.FILE_DELETED }.flatMap { it.metadataIds }
        dao.findItems(acquisition.id).forEach { item ->
            itemDao.update(versionId, item.metadataId) {
                val isAllowed = it.fileState == WantedFileState.GONE || it.metadataId in deleted
                if (isAllowed) it.copy(fileState = WantedFileState.NONE) else it
            }
        }
    }

    /**
     * Cancels the download, or removes a finished one from its client. Files in the library always stay.
     *
     * @param withFiles whether the client deletes its files.
     * @param isBlocked whether the release isn't downloaded for this title again.
     */
    suspend fun remove(
        id: AcquisitionId,
        withFiles: Boolean,
        isBlocked: Boolean,
        requester: Requester,
    ) {
        if (withFiles) {
            when (findRow(id, requester.access).findOtherUse()) {
                OtherUse.NONE -> Unit
                OtherUse.POSSIBLE -> throw AcquisitionException(AcquisitionProblem.FILES_MAYBE_SHARED)
                OtherUse.CERTAIN -> throw AcquisitionException(AcquisitionProblem.FILES_SHARED)
            }
        }
        repeat(MAX_TRIES) {
            var acquisition = findRow(id, requester.access)
            // An import that needs a person can have a file in between as well.
            if (acquisition.state == AcquisitionState.IMPORTING || acquisition.state == AcquisitionState.NEEDS_ATTENTION) {
                importer.cancel(id)
                // The last file can have been completed meanwhile.
                acquisition = findRow(id, requester.access)
            }
            if (removeNow(acquisition, withFiles, isBlocked, requester)) {
                tracker.wake()
                return
            }
        }
        throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
    }

    /** Without an answer the files are only deleted once that is known, see [DownloadSteps]. */
    private suspend fun AcquisitionRow.findOtherUse(): OtherUse {
        if (isBorrowed || protocol != DownloadProtocol.TORRENT) return OtherUse.NONE
        return try {
            contents.findOtherUse(clientId ?: return OtherUse.NONE, clientKey ?: return OtherUse.NONE)
        } catch (_: DownloadClientException) {
            OtherUse.NONE
        }
    }

    /** @return false when its state was changed meanwhile. */
    private suspend fun removeNow(
        acquisition: AcquisitionRow,
        withFiles: Boolean,
        isBlocked: Boolean,
        requester: Requester,
    ): Boolean {
        val next = when {
            acquisition.state.isFinal -> acquisition.state

            // Its files are in the library, so nothing was cancelled.
            acquisition.state == AcquisitionState.SEEDING && acquisition.importedAt != null -> AcquisitionState.FINISHED

            else -> AcquisitionState.CANCELLED
        }
        val isEnded = acquisition.state.isFinal
        // Stored before, so that nothing takes its place when the server stops in between.
        if (next == AcquisitionState.CANCELLED && !isEnded) suggestOnly(acquisition)
        return states.move(
            id = acquisition.id,
            from = acquisition.state,
            to = next,
            reason = acquisition.reason?.takeIf { isEnded } ?: AcquisitionReason.BY_USER,
            reasonDetail = acquisition.reasonDetail.takeIf { isEnded },
            removal = if (withFiles) AcquisitionRemoval.WITH_FILES else AcquisitionRemoval.KEEP_FILES,
            event = AcquisitionEventKind.REMOVED,
            blocking = if (isBlocked) ReleaseBlocking(expiresAt = null) else null,
            userId = requester.userId,
        ) { it.copy(keptReason = null, gaveUpAt = null) } != null
    }

    /** Whoever cancels a download doesn't want the server to start the next one, unless something else is still loading. */
    private suspend fun suggestOnly(acquisition: AcquisitionRow) {
        val versionId = acquisition.versionId ?: return
        val items = dao.findItems(acquisition.id)
        val loading = dao
            .findOpenByTitles(items.map { it.metadataId })
            .filter { (other) ->
                other.id != acquisition.id && other.versionId == versionId && other.importedAt == null &&
                    !other.isSuperseded
            }.flatMap { it.items }
            .map { it.metadataId }
            .toSet()
        // Episodes that turned out not to be in the download weren't cancelled.
        items.filter { it.metadataId !in loading && it.state != AcquisitionItemState.NOT_INCLUDED }.forEach { item ->
            itemDao.update(versionId, item.metadataId) { it.copy(suggestsBecause = SuggestReason.CANCELLED) }
        }
    }

    private suspend fun findRow(
        id: AcquisitionId,
        access: ContentAccess,
    ): AcquisitionRow = dao.findEntry(id, access)?.acquisition ?: throw AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)

    private suspend fun findConnection(acquisition: AcquisitionRow): ConnectedDownloadClient =
        acquisition.clientId?.let { clients.find(it) } ?: throw noClient()
}

internal fun noClient() = DownloadClientException(DownloadClientProblem.NOT_CONFIGURED, "The server has no client for this download")
