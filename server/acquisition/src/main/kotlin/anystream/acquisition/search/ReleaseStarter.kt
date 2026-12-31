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
package anystream.acquisition.search

import anystream.acquisition.AcquisitionException
import anystream.acquisition.FileChoiceException
import anystream.acquisition.SecretStore
import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.provider.ReleaseFile
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.AcquisitionTargets
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.RequestCheck
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.ReleaseSearchRow
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.UserId
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.PresentFileInfo
import anystream.models.api.ReleaseFileChoice
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.time.Instant

/** A release that should be downloaded for a title. */
class StartRequest(
    val release: SearchedRelease,
    /** Those that can take its place, the best one first. */
    val others: List<SearchedRelease>,
    val target: AcquisitionTarget,
    val chosenBy: ChosenBy,
    val start: AcquisitionStart,
    /** Null for the server. */
    val userId: UserId?,
    /** The suggestion or the waiting releases that it's from. */
    val storedSearchId: ReleaseSearchId?,
    val searchedAt: Instant,
    /** What the person can see who wants it. */
    val access: ContentAccess = ContentAccess.All,
    /** Null for what is set for the client. */
    val seeds: Boolean? = null,
    /** The order that a person has just chosen for its episodes. */
    val episodeOrder: String? = null,
    /** Whether a person wants it against the advice of the server. */
    val ignoresRefusals: Boolean = false,
    /** The files that a person has agreed to replace, as they were shown. Nothing else allows to replace those of others. */
    val agreedFiles: List<PresentFileInfo> = emptyList(),
    /** See [anystream.models.api.ReleaseFileOption], when a person has chosen one of several files. */
    val fileId: String? = null,
    /** Whether a person takes it although its name doesn't say everything that the policy asks for. */
    val isConfirmed: Boolean = false,
    /**
     * Asked for the last time what the release brings, right before its download is added. Nothing else
     * is decided about the title until then. Returns the requests that wait for it, and nothing is added without any.
     */
    val confirm: (suspend (broughtItems: Set<MetadataId>) -> Set<Int>)? = null,
)

sealed interface StartResult {
    class Started(
        val download: AcquisitionInfo,
    ) : StartResult {
        val id: AcquisitionId get() = download.id
    }

    class Refused(
        /** With what speaks against it by now. */
        val release: SearchedRelease,
    ) : StartResult

    /** No site gave it. */
    class NotLoaded(
        val problem: ProviderProblem,
    ) : StartResult

    /** A person has to choose one of its files. */
    class SeveralFiles(
        val choice: ReleaseFileChoice,
    ) : StartResult

    /** Nobody wants it anymore, see [StartRequest.confirm]. */
    data object NotWanted : StartResult

    /** The server isn't allowed to start it by itself. */
    class Obstacle(
        val obstacle: StartObstacle,
    ) : StartResult
}

/** Loads a release from its site and adds its download, after everything was checked again. */
@SingleIn(ServerScope::class)
@Inject
class ReleaseStarter(
    private val providers: ReleaseProviders,
    private val judges: ReleaseJudges,
    private val targets: AcquisitionTargets,
    private val queue: AcquisitionQueue,
    private val searchDao: ReleaseSearchDao,
    private val storedDao: StoredReleaseDao,
    private val itemDao: WantedItemDao,
    private val gate: AutomationGate,
    private val requestCheck: RequestCheck,
    private val secrets: SecretStore,
) {
    /**
     * Must not be called inside of [ReleaseJudges.decide].
     *
     * Throws an [AcquisitionException] when the title or its library is gone, and an
     * [anystream.acquisition.download.DownloadClientException] when the client can't be used. What was stored for the title is still
     * there then.
     */
    suspend fun start(request: StartRequest): StartResult {
        // Before anything is loaded, which can count for a limit of the site.
        val checked = when (val check = check(request)) {
            is Check.Ended -> return check.result
            is Check.Passed -> check
        }
        val release = checked.release
        return try {
            providers.load(
                release = release,
                purpose = findPurpose(request.chosenBy, request.start),
                isPicked = request.isPicked,
                fileId = request.fileId,
                chooseFile = { location, files -> if (request.isPicked) null else checked.judge.chooseFile(release, location, files) },
            ) { location, opened ->
                judges.decide(checked.subject.found.title.id) { decide(request, location, opened) }
            }
        } catch (e: FileChoiceException) {
            StartResult.SeveralFiles(e.choice)
        } catch (e: AcquisitionException) {
            when (e.problem) {
                AcquisitionProblem.RELEASE_NOT_LOADED -> StartResult.NotLoaded(e.providerProblem ?: ProviderProblem.NOT_FOUND)
                AcquisitionProblem.ALREADY_DOWNLOADING -> StartResult.Refused(release.refusedFor(RefusalReason.ALREADY_DOWNLOADING))
                AcquisitionProblem.RELEASE_REFUSED -> StartResult.Refused(release.refusedFor(RefusalReason.BLOCKED))
                else -> throw e
            }
        }
    }

    /** Whether a person wants exactly this release and waits for the answer. */
    private val StartRequest.isPicked: Boolean get() = chosenBy == ChosenBy.PERSON || isConfirmed

    private sealed interface Check {
        class Passed(
            val judge: ReleaseJudge,
            val subject: SearchedTitle,
            val release: SearchedRelease,
        ) : Check

        class Ended(
            val result: StartResult,
        ) : Check
    }

    /**
     * Whether the release may still be downloaded by the rules and by the gate, which is asked for everything that it brings. When
     * only some episodes of a pack aren't allowed, it's judged again without them.
     */
    private suspend fun check(request: StartRequest): Check {
        val (judge, release) = judge(request)
        if (!request.allows(release)) return Check.Ended(StartResult.Refused(release))
        val subject = checkNotNull(judge.subject)
        val obstacles = findObstacles(request, subject, release)
        if (obstacles.isEmpty()) return Check.Passed(judge, subject, release)
        if (subject.found.items.none { it in release.broughtItems && it !in obstacles }) {
            return Check.Ended(StartResult.Obstacle(obstacles.values.first()))
        }

        val (otherJudge, other) = judge(request, excludedItems = obstacles.keys)
        if (!request.allows(other)) return Check.Ended(StartResult.Refused(other))
        val otherSubject = checkNotNull(otherJudge.subject)
        val left = findObstacles(request, otherSubject, other)
        return if (left.isEmpty()) {
            Check.Passed(otherJudge, otherSubject, other)
        } else {
            Check.Ended(StartResult.Obstacle(left.values.first()))
        }
    }

    private suspend fun judge(
        request: StartRequest,
        excludedItems: Set<MetadataId> = emptySet(),
    ): Pair<ReleaseJudge, SearchedRelease> {
        val judge = judges.load(
            target = request.target,
            access = request.access,
            chosenBy = request.chosenBy,
            chosenOrder = request.episodeOrder,
            excludedItems = excludedItems,
            agreedFiles = request.agreedFiles,
        )
        judge.compare((request.others + request.release).flatMap { it.locations })
        return judge to judge.judge(request.release.locations)
    }

    private fun StartRequest.allows(release: SearchedRelease): Boolean {
        // Nobody has agreed to lose a file that has come or was exchanged since.
        if (release.replacedByChoice.any { !it.isAgreed }) return false
        if (release.isAccepted || (isConfirmed && release.isOnlyUpToPerson)) return true
        if (chosenBy != ChosenBy.PERSON || release.finalRefusals.isNotEmpty()) return false
        return ignoresRefusals || release.refusals.all { it.isNotice }
    }

    /** For the movie or each episode that the [release] brings, without those that nothing stops. */
    private suspend fun findObstacles(
        request: StartRequest,
        subject: SearchedTitle,
        release: SearchedRelease,
    ): Map<MetadataId, StartObstacle> {
        if (request.chosenBy != ChosenBy.SERVER) return emptyMap()
        val version = subject.found.version ?: return release.broughtItems.associateWith { StartObstacle.NOT_MONITORED }
        return buildMap {
            for (id in release.broughtItems) gate.findObstacle(version, itemDao.find(version.id, id))?.let { put(id, it) }
        }
    }

    /** Loading takes a while, in which the same can have been chosen again, or everything was turned off. */
    private suspend fun decide(
        request: StartRequest,
        location: LocatedRelease,
        opened: OpenedRelease.Loaded,
    ): StartResult {
        if (request.chosenBy == ChosenBy.SERVER) request.target.versionId?.let { requestCheck.check(it) }
        val passed = when (val check = check(request)) {
            is Check.Ended -> return check.result
            is Check.Passed -> check
        }
        val requestIds = request.confirm?.invoke(passed.release.broughtItems)
        if (requestIds?.isEmpty() == true) return StartResult.NotWanted
        return StartResult.Started(add(request, passed.judge, passed.subject, passed.release, location, opened, requestIds))
    }

    private suspend fun add(
        request: StartRequest,
        judge: ReleaseJudge,
        subject: SearchedTitle,
        release: SearchedRelease,
        location: LocatedRelease,
        opened: OpenedRelease.Loaded,
        requestIds: Set<Int>?,
    ): AcquisitionInfo {
        val needed = subject.found.items.filter { it in release.broughtItems }
        // The same results that a person sees below it. By the time that one of them is needed, the server can have waited enough.
        val others = judge
            .sort(request.others.filter { it.key != release.key }.map { judge.judge(it.locations) })
            .filter { if (request.chosenBy == ChosenBy.PERSON) it.isAccepted else it.isGood }
            .filter { it.broughtItems.containsAll(needed) }
            // The person has only agreed to lose the file for this release.
            .filter { it.replacedByChoice.isEmpty() }
        val requester = Requester(request.userId, request.access)
        val version = targets.addVersion(subject.found, requester)
        val stored = request.storedSearchId?.let { searchDao.find(it) }
        val storedResults = stored?.let { searchDao.findResults(it.id) }.orEmpty()
        val search = ReleaseSearchRow(
            id = ReleaseSearchId(ObjectId.next()),
            metadataId = version.metadataId,
            libraryId = version.libraryId,
            versionId = version.id,
            itemIds = needed,
            keepsOthers = request.target.keepsOthers,
            seeds = request.seeds,
            userId = request.userId,
            searchedAt = request.searchedAt,
            purpose = StoredSearchPurpose.USED,
            chosenBy = request.chosenBy,
            foundAt = stored?.foundAt ?: request.searchedAt,
            requestIds = requestIds?.toList(),
        )
        val chosen = release.choose(
            location = location,
            site = opened.site,
            // Only a person can have one that something speaks against, or that replaces such a file.
            start = if (release.isAccepted && release.replacedByChoice.isEmpty()) request.start else AcquisitionStart.USER,
            chosenBy = request.chosenBy,
            seeds = request.seeds,
            searchId = search.id,
            presentFiles = subject.findPresent(release, isChosen = request.chosenBy == ChosenBy.PERSON),
            episodeOrder = request.episodeOrder,
            ignoresBlocking = request.ignoresRefusals && !release.isAccepted,
        )
        // From here on it isn't started again from what was stored, also when the server stops before the download is added.
        searchDao.save(search, others.toRows(search.id, secrets), replaced = stored?.id)
        return try {
            queue.addRelease(opened.source, chosen, subject.createTarget(release.broughtItems, search), requester)
        } catch (e: Throwable) {
            withContext(NonCancellable) { undo(search, stored, storedResults) }
            throw e
        }
    }

    /** Unless the download was added after all. */
    private suspend fun undo(
        search: ReleaseSearchRow,
        stored: ReleaseSearchRow?,
        storedResults: List<ReleaseSearchResultRow>,
    ) {
        if (searchDao.countDownloads(search.id) > 0) return
        searchDao.delete(search.id)
        val versionId = stored?.versionId ?: return
        // Something newer can have been stored since.
        val items = stored.itemIds.mapNotNull { itemDao.find(versionId, it) }.filter { it.storedSearchId == null }
        if (items.isNotEmpty()) storedDao.save(items.map { it.key }, stored, storedResults)
    }
}

/** The only one that the server would download by its name, for all that the [release] is wanted for. Null when a person has to decide. */
internal fun ReleaseJudge.chooseFile(
    release: SearchedRelease,
    location: LocatedRelease,
    files: List<ReleaseFile>,
): ReleaseFile? =
    files.singleOrNull { file ->
        val judged = judge(listOf(location.withFile(file)))
        judged.isAccepted && judged.broughtItems.containsAll(release.broughtItems)
    }

private fun SearchedRelease.refusedFor(reason: RefusalReason): SearchedRelease =
    if (refusals.any { it.reason == reason }) this else withRefusals(refusals + Refusal(reason))

/** @param items what the release brings. */
private fun SearchedTitle.createTarget(
    items: Set<MetadataId>,
    search: ReleaseSearchRow,
): AcquisitionTarget =
    AcquisitionTarget(
        metadataId = search.metadataId,
        episodeIds = items,
        libraryId = search.libraryId,
        versionId = search.versionId,
        keepsOthers = keepsOthers,
    )
