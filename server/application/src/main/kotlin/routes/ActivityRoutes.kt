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
package anystream.routes

import anystream.activity.ActivityCenter
import anystream.activity.ActivityFailures
import anystream.activity.ActivityHistory
import anystream.activity.BackgroundPause
import anystream.activity.isLibraryTask
import anystream.activity.visibleTo
import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.WorkerOutcome
import anystream.data.UserSession
import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.jobs.PreviewActivityTracker
import anystream.library.jobs.ItemChangeRow
import anystream.library.jobs.ItemDetailRow
import anystream.library.jobs.ItemProblemRow
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.JobRow
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.OperationDetailRow
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.StageProgress
import anystream.library.observability.ActivityQueries
import anystream.library.observability.FolderRow
import anystream.library.observability.LibraryFoldersRow
import anystream.library.observability.toView
import anystream.library.problems.EpisodeOptionQueries
import anystream.library.problems.ProblemFolder
import anystream.library.problems.ProblemGroupActions
import anystream.library.problems.ProblemGroupQueries
import anystream.metadata.core.api.ProviderQuery
import anystream.models.DirectoryId
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.ProblemCode
import anystream.models.RemoteId
import anystream.models.RemoteIdExtras
import anystream.models.UserId
import anystream.models.api.ActiveActivityView
import anystream.models.api.ActivityItemsResponse
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.ItemChangeView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemListView
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemMatchRequest
import anystream.models.api.ItemProblemView
import anystream.models.api.ItemSummaryView
import anystream.models.api.JobState
import anystream.models.api.JobView
import anystream.models.api.LibraryFoldersView
import anystream.models.api.OperationDetailView
import anystream.models.api.OperationKindView
import anystream.models.api.OperationListView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.OperationTasksPageView
import anystream.models.api.ProblemCountsView
import anystream.models.api.ProblemGroupBody
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemRetryBody
import anystream.models.api.StageProgressView
import anystream.models.api.TriggerView
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission
import anystream.library.jobs.JobState as DaoJobState

/**
 * Endpoints under `/api/activity/`, for the activity of the server and the files that need attention.
 *
 * For everybody who manages the collection:
 * - `/now`                   what the server works on, with [Permission.ManageCollection] only for the libraries
 * - `/tasks/{id}/items`      its files or titles that are running, waiting or finished
 * - `/tasks/{id}/cancel`     cancels a task
 * - `/tasks/{id}/retry`      tries a waiting task right away
 * - `/folders`               library → folders tree with rollups + active op
 * - `/items`                 media-link triage queue with lifecycle state
 * - `/items/{id}`            one item with its open problems and last change
 * - `/items/{id}/matches`    titles that a file can be matched with
 * - `/items/{id}/episodes`   episodes that it can be matched with
 * - `/items/{id}/match`      chooses one of them
 * - `/problems`              files per open problem code
 * - `/problems/retry`        tries all files with a problem again
 * - `/problems/groups`       files with a problem by show or folder, and actions for all of them
 *
 * With [Permission.ConfigureSystem]:
 * - `/history`               finished work
 * - `/history/{id}/items`    the files or titles of it
 * - `/pause`                 pauses and resumes work that isn't urgent
 * - `/failures/{kind}`       files of which something couldn't be prepared
 * - `/failures/{kind}/retry` tries these files again
 * - `/active`                current runs, for apps that don't know `/now`
 * - `/operations`            the last run of each folder and kind
 * - `/operations/{id}`       one operation with its descendant tasks
 * - `/operations/{id}/tasks` paginated descendant tasks
 * - `/operations/{id}/cancel`cancel any in-flight operation
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ActivityRoutes(
    private val activityQueries: ActivityQueries,
    private val previewActivity: PreviewActivityTracker,
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: anystream.db.MediaLinkDao,
    private val coordinator: anystream.library.LibraryCoordinator,
    private val metadata: anystream.metadata.core.CoreMetadataService,
    private val userDao: anystream.db.UserDao,
    private val problemGroups: ProblemGroupQueries,
    private val episodeOptions: EpisodeOptionQueries,
    private val problemGroupActions: ProblemGroupActions,
    private val activityCenter: ActivityCenter,
    private val activityHistory: ActivityHistory,
    private val backgroundPause: BackgroundPause,
    private val failures: ActivityFailures,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/activity") {
            authenticate {
                withAnyPermission(Permission.ConfigureSystem, Permission.ManageCollection) {
                    get("/now") {
                        val permissions = call.principal<UserSession>()?.permissions.orEmpty()
                        call.respond(activityCenter.snapshot.value.visibleTo(permissions) ?: return@get call.respond(Forbidden))
                    }
                    route("/tasks/{taskId}") {
                        get("/items") {
                            val taskId = taskIdOrNull() ?: return@get
                            call.respond(ActivityItemsResponse(activityCenter.findItems(taskId) ?: return@get call.respond(NotFound)))
                        }
                        post("/cancel") { changeTask(activityCenter::cancel) }
                        post("/retry") { changeTask(activityCenter::retry) }
                    }
                    get("/folders") { listFolders() }
                    route("/items") {
                        get { listItems() }
                        get("/{mediaLinkId}") { itemDetail() }
                        post("/{mediaLinkId}/retry") {
                            val id = call.parameters["mediaLinkId"]?.let(::MediaLinkId) ?: return@post call.respond(UnprocessableEntity)
                            if (mediaLinkDao.findById(id) == null) return@post call.respond(NotFound)
                            call.respond(coordinator.identify(anystream.models.LibraryTarget.MediaLink(id), currentUserId()))
                        }
                        get("/{mediaLinkId}/matches") {
                            val id = call.parameters["mediaLinkId"]?.let(::MediaLinkId) ?: return@get call.respond(UnprocessableEntity)
                            val item = mediaLinkDao.findById(id) ?: return@get call.respond(NotFound)
                            searchMatches(item.mediaKind)
                        }
                        post("/{mediaLinkId}/match") {
                            val id = call.parameters["mediaLinkId"]?.let(::MediaLinkId) ?: return@post call.respond(UnprocessableEntity)
                            val item = mediaLinkDao.findById(id) ?: return@post call.respond(NotFound)
                            val request = call.receive<ItemMatchRequest>()
                            val remoteId = RemoteId.parse(request.remoteId)?.takeIf { it.kind == item.mediaKind }
                                ?: return@post call.respond(UnprocessableEntity)
                            val episodeIds = request.parseEpisodeIds(remoteId) ?: return@post call.respond(UnprocessableEntity)
                            call.respond(coordinator.rematch(id, remoteId, currentUserId(), episodeIds))
                        }
                        get("/{mediaLinkId}/episodes") { listEpisodeOptions() }
                    }
                    route("/problems") {
                        get {
                            val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
                            val directoryId = call.parameters["directoryId"]?.takeIf { it.isNotBlank() }?.let(::DirectoryId)
                            call.respond(ProblemCountsView(activityQueries.problemCounts(libraryId, directoryId)))
                        }
                        route("/groups") {
                            get { listProblemGroups() }
                            route("/{directoryId}") { problemGroup() }
                        }
                        post("/retry") {
                            val body = call.receive<ProblemRetryBody>()
                            call.respond(
                                problemGroupActions.retryAll(body.problem, body.libraryId, body.directoryId, currentUserId()),
                            )
                        }
                        post("/{problemId}/retry") { retryProblem() }
                        post("/{problemId}/dismiss") {
                            val id = call.parameters["problemId"]?.toLongOrNull() ?: return@post call.respond(UnprocessableEntity)
                            if (activityQueries.dismissProblem(id, currentUserId())) {
                                call.respond(NoContent)
                            } else {
                                call.respond(UnprocessableEntity)
                            }
                        }
                    }
                }
                withPermission(Permission.ConfigureSystem) {
                    get("/active") {
                        call.respond(ActiveActivityView(activityQueries.activeOperations().map { it.toView() }, previewActivity.snapshot()))
                    }
                    get("/history") {
                        val before = call.parameters["before"]?.let { it.toLongOrNull() ?: return@get call.respond(UnprocessableEntity) }
                        call.respond(activityHistory.find(before))
                    }
                    get("/history/{id}/items") {
                        val id = call.parameters["id"]?.toLongOrNull() ?: return@get call.respond(UnprocessableEntity)
                        call.respond(ActivityItemsResponse(activityHistory.findItems(id)))
                    }
                    put("/pause") {
                        val request = runCatching { call.receive<ActivityPauseRequest>() }.getOrNull()
                            ?: return@put call.respond(UnprocessableEntity)
                        backgroundPause.set(request)
                        call.respond(NoContent)
                    }
                    route("/failures/{kind}") {
                        get { withFailureKind { kind -> call.respond(failures.list(kind)) } }
                        post("/retry") {
                            withFailureKind { kind ->
                                failures.retry(kind)
                                call.respond(NoContent)
                            }
                        }
                    }
                    route("/operations") {
                        get { listOperations() }
                        get("/{rootJobId}") { operationDetail() }
                        get("/{rootJobId}/tasks") { operationTasks() }
                        post("/{rootJobId}/cancel") { cancelOperation() }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.changeTask(change: suspend (taskId: String) -> Boolean) {
        val taskId = taskIdOrNull() ?: return
        call.respond(if (change(taskId)) NoContent else NotFound)
    }

    /** Null when the user may not see the task, which was answered then. */
    private suspend fun RoutingContext.taskIdOrNull(): String? {
        val taskId = call.parameters["taskId"].orEmpty()
        val permissions = call.principal<UserSession>()?.permissions.orEmpty()
        if (isLibraryTask(taskId) || Permission.check(Permission.ConfigureSystem, permissions)) return taskId
        call.respond(Forbidden)
        return null
    }

    private suspend fun RoutingContext.withFailureKind(block: suspend (ActivityKind) -> Unit) {
        val kind = ActivityKind.entries.find { it.name == call.parameters["kind"] }
        if (kind == null) call.respond(NotFound) else block(kind)
    }

    private suspend fun RoutingContext.listFolders() {
        val rows = activityQueries.folderList()
        call.respond(FolderListView(libraries = rows.map(LibraryFoldersRow::toView)))
    }

    private suspend fun RoutingContext.listOperations() {
        val state = call.parameters["state"]
            ?.let { runCatching { ScanState.valueOf(it) }.getOrNull() }
        val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
        val directoryId = call.parameters["directoryId"]?.takeIf { it.isNotBlank() }?.let(::DirectoryId)
        val kind = call.parameters["kind"]?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { OperationKind.valueOf(raw) }.getOrNull()
        }
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 200) ?: 50
        val before = call.parameters["before"]?.toLongOrNull()?.let(::JobId)
        val rows = activityQueries.listOperations(libraryId, directoryId, kind, state, limit + 1, before)
        call.respond(
            OperationListView(
                operations = rows.take(limit).map(OperationSummaryRow::toView),
                nextBefore = rows
                    .takeIf {
                        it.size >
                            limit
                    }?.get(limit - 1)
                    ?.rootJobId
                    ?.value,
            ),
        )
    }

    private suspend fun RoutingContext.operationDetail() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val detail = activityQueries.operationDetail(rootJobId) ?: return call.respond(NotFound)
        call.respond(detail.toView())
    }

    private suspend fun RoutingContext.operationTasks() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 50
        val before = call.parameters["before"]?.toLongOrNull()?.let(::JobId)
        val rows = activityQueries.operationTasksPage(rootJobId, limit + 1, before)
        val next = rows
            .takeIf { it.size > limit }
            ?.get(limit - 1)
            ?.id
            ?.value
        val page = rows.take(limit)
        val labels = activityQueries.taskLabels(page)
        call.respond(OperationTasksPageView(tasks = page.map { it.toView(labels[it.id]) }, nextBefore = next))
    }

    private suspend fun RoutingContext.cancelOperation() {
        val rootJobId = parseJobIdParam("rootJobId") ?: return
        val cancelled = activityQueries.cancelOperation(rootJobId)
        call.respond(CancelOperationResponse(cancelledJobs = cancelled))
    }

    private suspend fun RoutingContext.listItems() {
        val libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId)
        val state = call.parameters["state"]
            ?.let { runCatching { LifecycleState.valueOf(it) }.getOrNull() }
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
        val before = call.parameters["before"]?.toLongOrNull()
        val beforeId = call.parameters["beforeId"]?.let(::MediaLinkId)
        val verbState = call.parameters["verbState"]?.let {
            runCatching {
                anystream.models.api.ItemVerbState
                    .valueOf(it)
            }.getOrNull()
        }
        val directoryId = call.parameters["directoryId"]?.let(::DirectoryId)
        val problem = call.parameters["problem"]?.let { runCatching { ProblemCode.valueOf(it) }.getOrNull() }
        val rows = activityQueries.listItems(libraryId, state, limit + 1, before, beforeId, verbState, directoryId, problem)
        val cursor = rows.takeIf { it.size > limit }?.get(limit - 1)
        val libraryNames = libraryDao.fetchLibraries().associate { it.id to it.name }
        call.respond(ItemListView(rows.take(limit).map { it.toView(libraryNames) }, cursor?.lifecycleUpdatedAt, cursor?.mediaLinkId))
    }

    private suspend fun RoutingContext.itemDetail() {
        val raw = call.parameters["mediaLinkId"]?.takeIf(String::isNotBlank)
            ?: return call.respond(UnprocessableEntity)
        val detail = activityQueries.itemDetail(MediaLinkId(raw)) ?: return call.respond(NotFound)
        val libraries = libraryDao.fetchLibraries().associateBy { it.id }
        val userName = detail.lastChange
            ?.userId
            ?.let { userDao.fetchUser(it) }
            ?.displayName
        val view = detail.toView(libraries.mapValues { it.value.name }, userName)
        call.respond(
            view.copy(
                match = episodeOptions.findMatched(MediaLinkId(raw)),
                mediaKind = libraries[detail.summary.libraryId]?.mediaKind,
            ),
        )
    }

    private suspend fun RoutingContext.listEpisodeOptions() {
        val id = call.parameters["mediaLinkId"]?.let(::MediaLinkId) ?: return call.respond(UnprocessableEntity)
        val item = mediaLinkDao.findById(id) ?: return call.respond(NotFound)
        val show = call.parameters["show"]?.takeIf(String::isNotBlank)
        val showId = show?.let(RemoteId::parse)?.takeIf { it.kind == MediaKind.TV && it.extras == null }
        if (item.mediaKind != MediaKind.TV || (show != null && showId == null)) return call.respond(UnprocessableEntity)
        when (val result = episodeOptions.find(item, showId)) {
            is WorkerOutcome.Success -> call.respond(result.value)
            is WorkerOutcome.Failure -> respondProviderFailure(result)
        }
    }

    private suspend fun RoutingContext.searchMatches(kind: MediaKind) {
        val query = call.parameters["query"]?.trim()?.takeIf { it.isNotEmpty() } ?: return call.respond(UnprocessableEntity)
        when (val result = metadata.search(ProviderQuery(kind, text = query))) {
            is WorkerOutcome.Success -> {
                call.respond(
                    result.value.take(20).map {
                        ItemMatchCandidate(
                            remoteId = it.remoteId.canonical,
                            title = it.title,
                            year = it.year,
                            overview = it.overview?.take(500),
                            posterUrl = it.images.firstOrNull { image -> image.imageType == ImageType.POSTER }?.remoteUrl,
                            mediaKind = it.mediaKind,
                        )
                    },
                )
            }

            is WorkerOutcome.Failure -> {
                respondProviderFailure(result)
            }
        }
    }

    private suspend fun RoutingContext.listProblemGroups() {
        call.respond(
            problemGroups.list(
                libraryId = call.parameters["libraryId"]?.takeIf { it.isNotBlank() }?.let(::LibraryId),
                rootId = call.parameters["directoryId"]?.takeIf { it.isNotBlank() }?.let(::DirectoryId),
                problem = call.parameters["problem"]?.let { runCatching { ProblemCode.valueOf(it) }.getOrNull() },
                limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 100) ?: 25,
                offset = call.parameters["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            ),
        )
    }

    private fun Route.problemGroup() {
        get { withProblemFolder { call.respond(problemGroups.detail(it)) } }
        get("/files") { withProblemFolder { call.respond(problemGroups.files(it, call.parameters["section"])) } }
        get("/matches") { withProblemFolder { searchMatches(it.library.mediaKind) } }
        post("/retry") {
            withProblemFolder { call.respond(problemGroupActions.retry(it, call.receive<ProblemGroupBody>().section, currentUserId())) }
        }
        post("/match") {
            withProblemFolder { folder ->
                val match = call.receive<ProblemGroupMatchBody>()
                // An episode would get all of the files.
                val remoteId = RemoteId
                    .parse(match.remoteId)
                    ?.takeIf { it.kind == folder.library.mediaKind }
                    ?.takeIf { (it.extras as? RemoteIdExtras.TvShowExtras)?.episodeNumber == null }
                    ?: return@withProblemFolder call.respond(UnprocessableEntity)
                val result = problemGroupActions.match(folder, match.section, remoteId, match.includesAllFiles, currentUserId())
                    ?: return@withProblemFolder call.respond(UnprocessableEntity)
                call.respond(result)
            }
        }
        post("/keep") {
            withProblemFolder { folder ->
                call.respond(problemGroupActions.keepMatches(folder, call.receive<ProblemGroupBody>().section, currentUserId()))
            }
        }
    }

    private suspend fun RoutingContext.withProblemFolder(block: suspend (ProblemFolder) -> Unit) {
        val folder = call.parameters["directoryId"]?.let { problemGroups.findFolder(DirectoryId(it)) } ?: return call.respond(NotFound)
        block(folder)
    }

    /** Re-runs the stage behind one problem; the file's other problems are left alone. */
    private suspend fun RoutingContext.retryProblem() {
        val id = call.parameters["problemId"]?.toLongOrNull() ?: return call.respond(UnprocessableEntity)
        val problem = activityQueries.findProblem(id) ?: return call.respond(NotFound)
        val link = mediaLinkDao.findById(problem.mediaLinkId) ?: return call.respond(NotFound)
        val user = currentUserId()
        val metadataTarget = link.rootMetadataId?.let { rootId ->
            if (link.mediaKind == anystream.models.MediaKind.TV) {
                anystream.models.MetadataTarget.Show(rootId)
            } else {
                anystream.models.MetadataTarget.Movie(rootId)
            }
        }
        val acceptance: CommandAcceptance = when (problem.stage) {
            anystream.models.Stage.REFRESH_METADATA -> {
                metadataTarget?.let { coordinator.refreshMetadata(it, anystream.models.RefreshDepth.SELF_ONLY, user) }
            }

            anystream.models.Stage.FETCH_IMAGE -> {
                metadataTarget?.let { coordinator.refetchImages(it, user) }
            }

            else -> {
                null
            }
        } ?: coordinator.identify(anystream.models.LibraryTarget.MediaLink(link.id), user)
        call.respond(acceptance)
    }

    private suspend fun RoutingContext.parseJobIdParam(name: String): JobId? {
        val raw = call.parameters[name]?.toLongOrNull()
        if (raw == null) {
            call.respond(UnprocessableEntity)
            return null
        }
        return JobId(raw)
    }
}

internal fun JobRow.toView(targetLabel: String? = null): JobView =
    JobView(
        id = id.value,
        stage = stage,
        targetKind = targetKind.name,
        targetId = targetId,
        targetPath = targetPath,
        targetLabel = targetLabel,
        state = state.toView(),
        attemptCount = attemptCount,
        maxAttempts = maxAttempts,
        lastError = lastError,
        createdAt = createdAt,
        updatedAt = updatedAt,
        completedAt = completedAt,
        rootJobId = rootJobId?.value,
    )

internal fun DaoJobState.toView(): JobState =
    when (this) {
        DaoJobState.PENDING -> JobState.PENDING
        DaoJobState.RUNNING -> JobState.RUNNING
        DaoJobState.FAILED -> JobState.FAILED
        DaoJobState.DONE -> JobState.DONE
        DaoJobState.CANCELLED -> JobState.CANCELLED
    }

internal fun OperationDetailRow.toView(): OperationDetailView =
    OperationDetailView(
        summary = summary.toView(),
    )

internal fun FolderRow.toView(): FolderView =
    FolderView(
        directoryId = directoryId,
        libraryId = libraryId,
        path = path,
        itemsCount = rollup?.itemsCount ?: 0,
        unmatchedCount = rollup?.unmatchedCount ?: 0,
        brokenCount = rollup?.brokenCount ?: 0,
        lastScanCompletedAt = rollup?.lastScanCompletedAt,
        activeOperation = activeOperation?.toView(),
        readyCount = rollup?.readyCount ?: 0,
        latestScan = rollup?.latestScan?.toView(),
        operationErrors = rollup?.operationErrors.orEmpty().map { it.toView() },
        problemCounts = rollup?.problemCounts.orEmpty(),
        skippedTypes = skippedTypes,
    )

internal fun LibraryFoldersRow.toView(): LibraryFoldersView =
    LibraryFoldersView(
        libraryId = library.id,
        libraryName = library.name,
        mediaKind = library.mediaKind,
        folders = folders.map(FolderRow::toView),
    )

internal fun ItemChangeRow.toView(userName: String?): ItemChangeView =
    ItemChangeView(
        kind = kind,
        at = at,
        cause = cause,
        userId = userId,
        userName = userName,
        runId = runId?.value,
        title = title,
    )

internal fun ItemDetailRow.toView(
    libraryNames: Map<LibraryId, String>,
    userName: String?,
): ItemDetailView =
    ItemDetailView(
        summary = summary.toView(libraryNames),
        lastChange = lastChange?.toView(userName),
    )

/** Null when they aren't episodes of the show [showId]. */
private fun ItemMatchRequest.parseEpisodeIds(showId: RemoteId): List<RemoteId>? {
    val ids = episodeIds.distinct().map { RemoteId.parse(it) ?: return null }
    val areOfShow = ids.all { id ->
        id.kind == MediaKind.TV && id.provider == showId.provider && id.id == showId.id &&
            (id.extras as? RemoteIdExtras.TvShowExtras)?.episodeNumber != null
    }
    return ids.takeIf { ids.isEmpty() || (areOfShow && showId.extras == null && ids.size <= MAX_EPISODES_OF_FILE) }
}

private const val MAX_EPISODES_OF_FILE = 100

internal fun RoutingContext.currentUserId(): UserId? = call.principal<UserSession>()?.userId

@Serializable
internal data class CancelOperationResponse(
    val cancelledJobs: Int,
)
