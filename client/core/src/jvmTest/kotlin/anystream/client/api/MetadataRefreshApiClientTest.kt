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

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent

private const val ACCEPTED_JSON =
    """{"type":"anystream.commands.CommandAcceptance.Accepted","jobId":1}"""

class MetadataRefreshApiClientTest :
    FunSpec({
        test("refresh posts to /api/metadata/{id}/refresh with mediaType and depth body") {
            val (core, engine) = fakeCore { _ -> respondJson(ACCEPTED_JSON) }
            val client = MetadataRefreshApiClient(core)

            val acceptance = client.refresh(
                target = MetadataTarget.Movie(MetadataId("m-1")),
                depth = RefreshDepth.SELF_ONLY,
            )

            acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
            acceptance.jobId shouldBe JobId(1)
            val request = engine.requestHistory[0]
            request.method shouldBe HttpMethod.Post
            request.url.encodedPath shouldBe "/api/metadata/m-1/refresh"
            request.url.parameters["mediaType"] shouldBe "movie"
            val body = (request.body as TextContent).text
            body shouldBe """{"depth":"SELF_ONLY"}"""
        }

        test("refetchImages posts with mediaType for show targets") {
            val (core, engine) = fakeCore { _ -> respondJson(ACCEPTED_JSON) }
            val client = MetadataRefreshApiClient(core)

            client.refetchImages(MetadataTarget.Show(MetadataId("s-9")))

            val request = engine.requestHistory[0]
            request.method shouldBe HttpMethod.Post
            request.url.encodedPath shouldBe "/api/metadata/s-9/refetch-images"
            request.url.parameters["mediaType"] shouldBe "show"
        }
    })
