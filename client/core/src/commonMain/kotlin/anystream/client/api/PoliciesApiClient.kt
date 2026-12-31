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

import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.WantedVersionId
import anystream.models.api.ChooseGroupBody
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyEffect
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.PolicySetup
import anystream.models.api.PolicySetupBody
import anystream.models.api.PolicySetupResult
import anystream.models.api.ReleasePolicy
import anystream.models.api.SaveAssignmentsBody
import anystream.models.api.SavePolicyBody
import anystream.models.api.SeasonGroupsResponse
import anystream.models.api.TitlePolicy
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess

private const val POLICIES = "/api/policies"
private const val WANTED = "/api/wanted"

/** Which releases the server chooses, and when it replaces them. Failures are the same as those of [AcquisitionsApiClient]. */
class PoliciesApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Null for a server that is too old to have some, see [AcquisitionsApiClient.getQualityProfiles] then. */
    suspend fun getAll(): PoliciesResponse? {
        val response = core.http.get(POLICIES)
        return if (response.isUnknown) null else response.checkAcquisition().body<PoliciesResponse>()
    }

    /** This and everything below, except for titles and seasons, is only for users who configure the server. */
    suspend fun create(body: SavePolicyBody) {
        core.http.post(POLICIES) { jsonBody(body) }.checkAcquisition()
    }

    /** Files that are there stay, see [replaceFiles]. */
    suspend fun update(
        id: QualityProfileId,
        body: SavePolicyBody,
    ) {
        core.http.put("$POLICIES/$id") { jsonBody(body) }.checkAcquisition()
    }

    /** Refused with [HttpStatusCode.Conflict] when something uses it. */
    suspend fun delete(id: QualityProfileId) {
        core.http.delete("$POLICIES/$id").checkAcquisition()
    }

    /** @param assignments those that change. */
    suspend fun updateAssignments(assignments: List<PolicyAssignment>) {
        core.http.put("$POLICIES/assignments") { jsonBody(SaveAssignmentsBody(assignments)) }.checkAcquisition()
    }

    suspend fun preview(body: PolicyPreviewBody): PolicyPreview =
        core.http
            .post("$POLICIES/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    /** Which files [replaceFiles] would replace with this [policy]. */
    suspend fun getEffect(
        id: QualityProfileId,
        policy: ReleasePolicy,
    ): PolicyEffect =
        core.http
            .post("$POLICIES/$id/effect") { jsonBody(policy) }
            .checkAcquisition()
            .body()

    /** Also compares files that were there before the policy was saved. The server starts the downloads one after the other. */
    suspend fun replaceFiles(id: QualityProfileId) {
        core.http.post("$POLICIES/$id/replace").checkAcquisition()
    }

    /** Null for a server that is too old for the questions. */
    suspend fun getSetup(): PolicySetup? {
        val response = core.http.get("$POLICIES/setup")
        return if (response.isUnknown) null else response.checkAcquisition().body<PolicySetup>()
    }

    suspend fun previewSetup(body: PolicySetupBody): PolicySetupResult =
        core.http
            .post("$POLICIES/setup/preview") { jsonBody(body) }
            .checkAcquisition()
            .body()

    suspend fun setUp(body: PolicySetupBody) {
        core.http.post("$POLICIES/setup") { jsonBody(body) }.checkAcquisition()
    }

    /** Null when the movie or show isn't wanted, and for older servers. */
    suspend fun getTitle(metadataId: MetadataId): TitlePolicy? {
        val response = core.http.get("$WANTED/$metadataId/policy")
        return if (response.isUnknown) null else response.checkAcquisition().body<TitlePolicy>()
    }

    suspend fun updateTitle(
        metadataId: MetadataId,
        policy: TitlePolicy,
    ) {
        core.http.put("$WANTED/$metadataId/policy") { jsonBody(policy) }.checkAcquisition()
    }

    /** Null when the show isn't wanted, and for older servers. Can also have other seasons than the [season]. */
    suspend fun getGroups(
        showId: MetadataId,
        season: Int,
    ): SeasonGroupsResponse? {
        val response = core.http.get("$WANTED/$showId/groups") { parameter("season", season) }
        return if (response.isUnknown) null else response.checkAcquisition().body<SeasonGroupsResponse>()
    }

    /** @param group null to learn it from the next download. */
    suspend fun chooseGroup(
        versionId: WantedVersionId,
        season: Int,
        group: String?,
    ) {
        core.http.put(seasonGroup(versionId, season)) { jsonBody(ChooseGroupBody(group)) }.checkAcquisition()
    }

    /** Looks for releases of the group for all episodes of the season that have another one. */
    suspend fun replaceOtherEpisodes(
        versionId: WantedVersionId,
        season: Int,
    ) {
        core.http.post("${seasonGroup(versionId, season)}/replace").checkAcquisition()
    }

    private fun seasonGroup(
        versionId: WantedVersionId,
        season: Int,
    ) = "$WANTED/versions/$versionId/seasons/$season/group"

    /** A server that doesn't know the address answers with the web client, if it has one. */
    private val HttpResponse.isUnknown: Boolean
        get() = status == HttpStatusCode.NotFound ||
            status == HttpStatusCode.MethodNotAllowed ||
            (status.isSuccess() && contentType()?.match(ContentType.Application.Json) != true)
}
