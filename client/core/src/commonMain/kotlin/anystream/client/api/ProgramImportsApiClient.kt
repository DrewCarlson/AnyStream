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

import anystream.models.ImportSourceId
import anystream.models.api.ConnectProgramBody
import anystream.models.api.HandOverBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramPreviewPage
import anystream.models.api.ProgramProblem
import anystream.models.api.ProgramProblemsResponse
import anystream.models.api.ProgramSourcesResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent

private const val IMPORTS = "/api/admin/program-imports"

/** Takes over movies, shows and sites from Radarr, Sonarr and Prowlarr, only for administrators. The reason of a failure is its message. */
class ProgramImportsApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getSources(): ProgramSourcesResponse = core.http.get(IMPORTS).bodyOrThrow()

    suspend fun connect(body: ConnectProgramBody): ProgramConnectionInfo =
        core.http.post("$IMPORTS/connect") { jsonBody(body) }.bodyOrThrow()

    /** The server forgets the key. */
    suspend fun disconnect(connectionId: String) = core.http.delete("$IMPORTS/connections/$connectionId").orThrow()

    /**
     * Returns at once, the result comes with [getPreview].
     *
     * @return false when something else is running.
     */
    suspend fun startPreview(body: PreviewProgramBody): Boolean = core.http.post("$IMPORTS/preview") { jsonBody(body) }.hasStarted()

    /** Null when there is none. */
    suspend fun getPreview(): ProgramPreview? {
        val response = core.http.get("$IMPORTS/preview")
        return if (response.status == NoContent) null else response.bodyOrThrow()
    }

    /** @param cursor from the page before. */
    suspend fun getPreviewTitles(
        group: ProgramPreviewGroup? = null,
        query: String? = null,
        cursor: String? = null,
    ): ProgramPreviewPage =
        core.http
            .get("$IMPORTS/preview/titles") {
                parameter("group", group?.name)
                parameter("query", query)
                parameter("cursor", cursor)
            }.bodyOrThrow()

    /** @return false when it isn't the present preview anymore, or something else is running. */
    suspend fun startImport(body: ImportProgramBody): Boolean = core.http.post("$IMPORTS/preview/import") { jsonBody(body) }.hasStarted()

    /** Of the preview or the import. What was stored stays. */
    suspend fun cancel() = core.http.delete("$IMPORTS/run").orThrow()

    suspend fun getProblems(id: ImportSourceId): List<ProgramProblem> =
        core.http
            .get("$IMPORTS/$id/problems")
            .bodyOrThrow<ProgramProblemsResponse>()
            .problems

    suspend fun getHandover(id: ImportSourceId): ProgramHandoverInfo = core.http.get("$IMPORTS/$id/handover").bodyOrThrow()

    /** From then on, the server takes care of the movies. */
    suspend fun handOver(
        id: ImportSourceId,
        body: HandOverBody,
    ) = core.http.post("$IMPORTS/$id/handover") { jsonBody(body) }.orThrow()

    /** The program takes care of its movies again. */
    suspend fun handBack(id: ImportSourceId) = core.http.delete("$IMPORTS/$id/handover").orThrow()

    /** Only possible when it doesn't take care of movies anymore. */
    suspend fun forget(id: ImportSourceId) = core.http.delete("$IMPORTS/$id").orThrow()

    private suspend fun HttpResponse.hasStarted(): Boolean {
        if (status == Conflict) return false
        orThrow()
        return true
    }
}
