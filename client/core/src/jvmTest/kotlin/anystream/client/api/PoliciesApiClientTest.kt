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

import anystream.client.AnyStreamClientException
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.WantedVersionId
import anystream.models.api.ChooseGroupBody
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.PolicySetupBody
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import anystream.models.api.SaveAssignmentsBody
import anystream.models.api.SavePolicyBody
import anystream.models.api.TitlePolicy
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf

class PoliciesApiClientTest :
    FunSpec({
        val id = QualityProfileId("p")
        val show = MetadataId("s")
        val version = WantedVersionId("v")
        val policy = ReleasePolicy(listOf(PolicyItem("codec", 3, emptyList(), PolicyMissing.WAIT)), waitMinutes = 20)

        test("each change has a request of its own") {
            val requests = mutableListOf<Pair<String, String>>()
            val (core, engine) = fakeCore { request ->
                requests += "${request.method.value} ${request.url.encodedPathAndQuery}" to request.body.toByteArray().decodeToString()
                respondJson("""{"fileCount":2,"sizeBytes":5,"questions":[]}""")
            }
            val client = PoliciesApiClient(core)
            client.getAll()?.isSetUp shouldBe false
            client.create(SavePolicyBody("New", policy))
            client.update(id, SavePolicyBody("Other", policy))
            client.delete(id)
            client.updateAssignments(listOf(PolicyAssignment(PolicyUse.SECOND_SHOWS, null)))
            client.preview(PolicyPreviewBody(policy, isForShows = false))
            client.getEffect(id, policy).fileCount shouldBe 2
            client.replaceFiles(id)
            client.getSetup().shouldNotBeNull()
            client.previewSetup(PolicySetupBody(mapOf("picture" to "1080p")))
            client.setUp(PolicySetupBody(mapOf("picture" to "both")))
            client.getTitle(show) shouldBe TitlePolicy()
            client.updateTitle(show, TitlePolicy(isAnime = true))
            client.getGroups(show, season = 2).shouldNotBeNull()
            client.chooseGroup(version, 2, "FOX")
            client.replaceOtherEpisodes(version, 2)
            requests.map { it.first } shouldBe listOf(
                "GET /api/policies",
                "POST /api/policies",
                "PUT /api/policies/p",
                "DELETE /api/policies/p",
                "PUT /api/policies/assignments",
                "POST /api/policies/preview",
                "POST /api/policies/p/effect",
                "POST /api/policies/p/replace",
                "GET /api/policies/setup",
                "POST /api/policies/setup/preview",
                "POST /api/policies/setup",
                "GET /api/wanted/s/policy",
                "PUT /api/wanted/s/policy",
                "GET /api/wanted/s/groups?season=2",
                "PUT /api/wanted/versions/v/seasons/2/group",
                "POST /api/wanted/versions/v/seasons/2/group/replace",
            )

            fun body(index: Int) = requests[index].second
            json.decodeFromString<SavePolicyBody>(body(2)) shouldBe SavePolicyBody("Other", policy)
            json.decodeFromString<SaveAssignmentsBody>(body(4)).assignments.single() shouldBe
                PolicyAssignment(PolicyUse.SECOND_SHOWS, null)
            json.decodeFromString<ReleasePolicy>(body(6)) shouldBe policy
            json.decodeFromString<PolicySetupBody>(body(10)).answers shouldBe mapOf("picture" to "both")
            json.decodeFromString<TitlePolicy>(body(12)).isAnime shouldBe true
            json.decodeFromString<ChooseGroupBody>(body(14)).group shouldBe "FOX"
            engine.close()
        }

        test("older servers don't know the addresses, or answer with the web client") {
            var status = HttpStatusCode.NotFound
            val (core, engine) = fakeCore { respond("<html></html>", status, headersOf(HttpHeaders.ContentType, "text/html")) }
            val client = PoliciesApiClient(core)
            listOf(HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed, HttpStatusCode.OK).forEach {
                status = it
                client.getAll().shouldBeNull()
                client.getSetup().shouldBeNull()
                client.getTitle(show).shouldBeNull()
                client.getGroups(show, 1).shouldBeNull()
            }
            status = HttpStatusCode.InternalServerError
            shouldThrow<AnyStreamClientException> { client.getAll() }
            engine.close()
        }

        test("a policy that is used isn't deleted") {
            val (core, engine) = fakeCore { respond("", HttpStatusCode.Conflict) }
            val error = shouldThrow<AnyStreamClientException> { PoliciesApiClient(core).delete(id) }
            error.response?.status shouldBe HttpStatusCode.Conflict
            engine.close()
        }

        test("a policy of a newer server is read as far as it is known") {
            val (core, engine) = fakeCore {
                respondJson(
                    """{"policies":[{"id":"p","name":"A","uses":["MOVIES","CONCERTS"],
                    "policy":{"items":[{"type":"hologram","points":3,"choices":[{"value":"blue"}],"missing":"DREAM"}]}}]}""",
                )
            }
            val found = PoliciesApiClient(core)
                .getAll()
                .shouldNotBeNull()
                .policies
                .single()
            found.uses shouldBe listOf(PolicyUse.MOVIES, null)
            found.policy.items
                .single()
                .missing
                .shouldBeNull()
            engine.close()
        }
    })
