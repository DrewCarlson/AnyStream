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
package anystream.client.api

import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivityItem
import anystream.models.api.ActivityItemsResponse
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivitySnapshot
import anystream.models.api.EpisodeOptions
import anystream.models.api.FolderListView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemListView
import anystream.models.api.ItemMatchCandidate
import anystream.models.api.ItemMatchRequest
import anystream.models.api.OperationDetailView
import anystream.models.api.OperationListView
import anystream.models.api.OperationTasksPageView
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupBody
import anystream.models.api.ProblemGroupDetailView
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemGroupResult
import anystream.models.api.ProblemRetryBody
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart

class ActivityApiClient(
    private val core: AnyStreamApiCore,
) {
    /** What the server works on, [ActivityStatus] has the current state of it. */
    suspend fun now(): ActivitySnapshot = core.http.get("/api/activity/now").bodyOrThrow()

    /** Finished work, the newest first. */
    suspend fun history(before: Long? = null): ActivityHistoryPage =
        core.http.get("/api/activity/history") { if (before != null) parameter("before", before) }.bodyOrThrow()

    /** The files or titles of a task, with the last finished ones. */
    suspend fun taskItems(id: String): List<ActivityItem> =
        core.http
            .get("/api/activity/tasks/${id.encodeURLPathPart()}/items")
            .bodyOrThrow<ActivityItemsResponse>()
            .items

    /** The files or titles of finished work. */
    suspend fun historyItems(id: Long): List<ActivityItem> =
        core.http
            .get("/api/activity/history/$id/items")
            .bodyOrThrow<ActivityItemsResponse>()
            .items

    suspend fun cancelTask(id: String) = core.http.post("/api/activity/tasks/${id.encodeURLPathPart()}/cancel").orThrow()

    /** Tries a waiting task right away. */
    suspend fun retryTask(id: String) = core.http.post("/api/activity/tasks/${id.encodeURLPathPart()}/retry").orThrow()

    /** Pauses work that isn't urgent, scans continue. */
    suspend fun setPause(pause: ActivityPauseRequest) =
        core.http
            .put("/api/activity/pause") {
                contentType(ContentType.Application.Json)
                setBody(pause)
            }.orThrow()

    /** Files of which something couldn't be prepared. */
    suspend fun failures(kind: ActivityKind): List<ActivityFailure> = core.http.get("/api/activity/failures/${kind.name}").bodyOrThrow()

    suspend fun retryFailures(kind: ActivityKind) = core.http.post("/api/activity/failures/${kind.name}/retry").orThrow()

    suspend fun retryItem(id: MediaLinkId): anystream.commands.CommandAcceptance =
        core.http.post("/api/activity/items/${id.value}/retry").bodyOrThrow()

    suspend fun matches(
        id: MediaLinkId,
        query: String,
    ): List<ItemMatchCandidate> = core.http.get("/api/activity/items/${id.value}/matches") { parameter("query", query) }.bodyOrThrow()

    suspend fun matchItem(
        id: MediaLinkId,
        remoteId: String,
        episodeIds: List<String> = emptyList(),
    ): anystream.commands.CommandAcceptance =
        core.http
            .post("/api/activity/items/${id.value}/match") {
                contentType(ContentType.Application.Json)
                setBody(ItemMatchRequest(remoteId, episodeIds))
            }.bodyOrThrow()

    /** The episodes that a file can be, of its own show or [showId]. */
    suspend fun episodeOptions(
        id: MediaLinkId,
        showId: String? = null,
    ): EpisodeOptions =
        core.http.get("/api/activity/items/${id.value}/episodes") { if (showId != null) parameter("show", showId) }.bodyOrThrow()

    /** Library → folders tree with rollups + active operations. */
    suspend fun listFolders(): FolderListView = core.http.get("/api/activity/folders").bodyOrThrow()

    /**
     * Items tab list. Pages by timestamp and ID descending. Pass both
     * [beforeUpdatedAt] and [beforeMediaLinkId] from the previous response.
     */
    suspend fun listItems(
        libraryId: LibraryId? = null,
        state: LifecycleState? = null,
        limit: Int? = null,
        beforeUpdatedAt: Long? = null,
        beforeMediaLinkId: MediaLinkId? = null,
        verbState: anystream.models.api.ItemVerbState? = null,
        directoryId: DirectoryId? = null,
        problem: ProblemCode? = null,
    ): ItemListView =
        core.http
            .get("/api/activity/items") {
                if (libraryId != null) parameter("libraryId", libraryId.value)
                if (state != null) parameter("state", state.name)
                if (limit != null) parameter("limit", limit)
                if (beforeUpdatedAt != null) parameter("before", beforeUpdatedAt)
                if (beforeMediaLinkId != null) parameter("beforeId", beforeMediaLinkId.value)
                if (verbState != null) parameter("verbState", verbState.name)
                if (directoryId != null) parameter("directoryId", directoryId.value)
                if (problem != null) parameter("problem", problem.name)
            }.bodyOrThrow()

    suspend fun problemCounts(
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
    ): anystream.models.api.ProblemCountsView =
        core.http
            .get("/api/activity/problems") {
                if (libraryId != null) parameter("libraryId", libraryId.value)
                if (directoryId != null) parameter("directoryId", directoryId.value)
            }.bodyOrThrow()

    suspend fun retryProblem(id: Long): anystream.commands.CommandAcceptance =
        core.http.post("/api/activity/problems/$id/retry").bodyOrThrow()

    suspend fun dismissProblem(id: Long) {
        core.http.post("/api/activity/problems/$id/dismiss").orThrow()
    }

    /** Tries all files with this [problem] again. */
    suspend fun retryProblems(
        problem: ProblemCode,
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
    ): ProblemGroupResult =
        core.http
            .post("/api/activity/problems/retry") {
                contentType(ContentType.Application.Json)
                setBody(ProblemRetryBody(problem, libraryId, directoryId))
            }.bodyOrThrow()

    /** Files with a problem by folder, those with the most files first. */
    suspend fun problemGroups(
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
        problem: ProblemCode? = null,
        limit: Int? = null,
        offset: Int? = null,
    ): ProblemGroupListView =
        core.http
            .get("/api/activity/problems/groups") {
                if (libraryId != null) parameter("libraryId", libraryId.value)
                if (directoryId != null) parameter("directoryId", directoryId.value)
                if (problem != null) parameter("problem", problem.name)
                if (limit != null) parameter("limit", limit)
                if (offset != null) parameter("offset", offset)
            }.bodyOrThrow()

    suspend fun problemGroup(id: DirectoryId): ProblemGroupDetailView = core.http.get(problemGroupPath(id)).bodyOrThrow()

    suspend fun problemGroupFiles(
        id: DirectoryId,
        section: String? = null,
    ): List<ProblemFileView> =
        core.http.get("${problemGroupPath(id)}/files") { if (section != null) parameter("section", section) }.bodyOrThrow()

    suspend fun problemGroupMatches(
        id: DirectoryId,
        query: String,
    ): List<ItemMatchCandidate> = core.http.get("${problemGroupPath(id)}/matches") { parameter("query", query) }.bodyOrThrow()

    suspend fun retryProblemGroup(
        id: DirectoryId,
        section: String? = null,
    ): ProblemGroupResult =
        core.http
            .post("${problemGroupPath(id)}/retry") {
                contentType(ContentType.Application.Json)
                setBody(ProblemGroupBody(section))
            }.bodyOrThrow()

    suspend fun matchProblemGroup(
        id: DirectoryId,
        match: ProblemGroupMatchBody,
    ): ProblemGroupResult =
        core.http
            .post("${problemGroupPath(id)}/match") {
                contentType(ContentType.Application.Json)
                setBody(match)
            }.bodyOrThrow()

    /** Keeps all uncertain matches. */
    suspend fun keepProblemGroupMatches(
        id: DirectoryId,
        section: String? = null,
    ): ProblemGroupResult =
        core.http
            .post("${problemGroupPath(id)}/keep") {
                contentType(ContentType.Application.Json)
                setBody(ProblemGroupBody(section))
            }.bodyOrThrow()

    private fun problemGroupPath(id: DirectoryId) = "/api/activity/problems/groups/${id.value}"

    suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailView =
        core.http.get("/api/activity/items/${mediaLinkId.value}").bodyOrThrow()

    /** Unified history audit. */
    suspend fun listOperations(
        state: String? = null,
        libraryId: LibraryId? = null,
        directoryId: DirectoryId? = null,
        kind: String? = null,
        limit: Int? = null,
        before: Long? = null,
    ): OperationListView =
        core.http
            .get("/api/activity/operations") {
                if (state != null) parameter("state", state)
                if (libraryId != null) parameter("libraryId", libraryId.value)
                if (directoryId != null) parameter("directoryId", directoryId.value)
                if (kind != null) parameter("kind", kind)
                if (limit != null) parameter("limit", limit)
                if (before != null) parameter("before", before)
            }.bodyOrThrow()

    suspend fun operationDetail(rootJobId: Long): OperationDetailView = core.http.get("/api/activity/operations/$rootJobId").bodyOrThrow()

    /** Cancel any in-flight operation by root job id. */
    suspend fun cancelOperation(rootJobId: Long) {
        core.http.post("/api/activity/operations/$rootJobId/cancel").orThrow()
    }

    /** Page descendant tasks for any operation. */
    suspend fun operationTasks(
        rootJobId: Long,
        limit: Int? = null,
        before: Long? = null,
    ): OperationTasksPageView =
        core.http
            .get("/api/activity/operations/$rootJobId/tasks") {
                if (limit != null) parameter("limit", limit)
                if (before != null) parameter("before", before)
            }.bodyOrThrow()
}
