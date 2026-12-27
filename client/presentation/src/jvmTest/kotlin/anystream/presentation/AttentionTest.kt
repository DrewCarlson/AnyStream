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
package anystream.presentation

import anystream.client.AnyStreamClient
import anystream.client.Attention
import anystream.client.attention
import anystream.models.Permission
import anystream.models.api.ActivitySnapshot
import anystream.presentation.server.sendActivity
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private const val REPORTS = "/api/problems/count"

class AttentionTest :
    FunSpec({
        suspend fun AnyStreamClient.awaitAttention(isReady: (Attention) -> Boolean): Attention =
            withTimeout(10.seconds) { attention.first(isReady) }

        test("only those who manage the libraries get what waits for them") {
            val server = FakeServer()
            server.bodies[REPORTS] = { """{"open":2}""" }
            val client = server.client()
            server.sendActivity(client, ActivitySnapshot(1, attentionCount = 3))
            client.attention.first() shouldBe Attention(files = null, reports = null)
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            client.attention.first() shouldBe Attention(files = null, reports = null)
            server.requests.filter { it.url.encodedPath == REPORTS }.shouldBeEmpty()

            server.session.writePermissions(setOf(Permission.ManageCollection))
            client.awaitAttention { it.reports != null } shouldBe Attention(files = 3, reports = 2)
            Attention(files = 3, reports = 2).count shouldBe 5
        }

        test("one that isn't known leaves the other") {
            val server = FakeServer()
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ManageCollection))
            // Neither the activity nor the reports.
            client.awaitAttention { true } shouldBe Attention(files = null, reports = null)

            server.sendActivity(client, ActivitySnapshot(1, attentionCount = 3))
            client.awaitAttention { it.files != null } shouldBe Attention(files = 3, reports = null)
            Attention(files = 3, reports = null).count shouldBe 3
        }

        test("the reports are known without the activity, which older servers don't send") {
            val server = FakeServer()
            server.bodies[REPORTS] = { """{"open":2}""" }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ManageCollection))
            client.awaitAttention { it.reports != null } shouldBe Attention(files = null, reports = 2)
        }

        test("a server that refuses the reports has none") {
            val server = FakeServer()
            server.bodies[REPORTS] = { """{"open":2}""" }
            server.statuses[REPORTS] = HttpStatusCode.Forbidden
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ManageCollection))
            server.sendActivity(client, ActivitySnapshot(1, attentionCount = 1))
            client.awaitAttention { it.files != null } shouldBe Attention(files = 1, reports = null)
        }
    })
