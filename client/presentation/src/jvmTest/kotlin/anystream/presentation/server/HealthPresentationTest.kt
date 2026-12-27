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
package anystream.presentation.server

import anystream.client.json
import anystream.models.Permission
import anystream.models.api.CpuStats
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.MemoryStats
import anystream.models.api.NetworkLinkType
import anystream.models.api.NetworkStats
import anystream.models.api.ServerStats
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val HEALTH = "/api/admin/health"
private const val STATS = "/api/admin/stats"
private const val GB = 1024L * 1024 * 1024

class HealthPresentationTest :
    FunSpec({
        val works = HealthCheck("FFmpeg", HealthStatus.OK, "Version 7.1")
        val warning = HealthCheck("Backups", HealthStatus.WARNING, "Backups are off.")
        val failed = HealthCheck("Library folders", HealthStatus.ERROR, "Can't read /movies.")

        fun stats(uptime: Duration = 6.days) =
            ServerStats(
                cpu = CpuStats("Ryzen 5", physicalCores = 6, logicalCores = 12, utilizationPercent = 11.6),
                memory = MemoryStats(totalBytes = 16 * GB, usedBytes = 31 * GB / 10, processBytes = GB),
                network = NetworkStats(
                    interfaceName = "eth0",
                    bytesPerSecondReceived = 100_000,
                    bytesPerSecondSent = 3_000_000,
                    linkSpeedBps = 1_000_000_000,
                    linkType = NetworkLinkType.ETHERNET,
                ),
                processUptime = uptime,
            )

        test("the checks are summed up") {
            listOf(works).summary shouldBe "Everything works"
            listOf(works, warning, warning).summary shouldBe "2 warnings"
            listOf(works, warning, failed).summary shouldBe "1 check failed, 1 warning"
            // It says what to do.
            val restart = HealthCheck(HealthCheck.RESTART, HealthStatus.WARNING, "1 changed setting needs a restart of the server")
            listOf(works, restart).summary shouldBe restart.message
            listOf(warning, restart).summary shouldBe "2 warnings"
            // One of a newer server.
            listOf(HealthCheck("New", null, "Something")).summary shouldBe "1 warning"
        }

        test("the numbers are in units that people know") {
            stats().toRows("https://media.example.org/") shouldBe listOf(
                SystemRow("media.example.org", "Running for 6 days"),
                SystemRow("CPU", "12%", "Ryzen 5 · 6 cores"),
                SystemRow("Memory", "3.1 of 16 GB", "1 GB used by AnyStream"),
                SystemRow("Network", "24 Mbps sent", "0.8 Mbps received · Ethernet, 1 Gbps"),
            )
            listOf(10.seconds, 5.minutes, 1.hours, 47.hours).map { stats(it).toRows(null).first() } shouldBe
                listOf("Just started", "Running for 5 minutes", "Running for 1 hour", "Running for 1 day").map { SystemRow("Server", it) }
        }

        test("the server is checked again, and what is wrong is first") {
            val server = FakeServer()
            server.bodies[HEALTH] = { json.encodeToString(listOf(works, warning, failed)) }
            server.bodies[STATS] = { json.encodeToString(stats()) }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.HEALTH)
            present({ presenter.model(props) }) { models ->
                val first = models.awaitModel<HealthModel> { it.checks != null && !it.isChecking && it.system != null }
                first.checks shouldBe listOf(failed, warning, works)
                first.problems shouldBe listOf(failed, warning)
                first.checkedAt.shouldNotBeNull()
                first.webAddress shouldBe "https://test.local/settings/overview/health"
                first.system.shouldNotBeNull().size shouldBe 4

                server.bodies[HEALTH] = { json.encodeToString(listOf(works)) }
                first.onCheckAgain()
                models.awaitModel<HealthModel> { it.summary == "Everything works" }.problems shouldBe emptyList()
            }
        }

        test("the checks and the numbers fail on their own") {
            val server = FakeServer()
            server.bodies[HEALTH] = { json.encodeToString(listOf(works)) }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ConfigureSystem))
            val presenter = OverviewPagePresenter(client)
            val props = OverviewPageProps(OverviewPage.HEALTH)
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<HealthModel> { it.hasSystemFailed && it.checks != null }
                model.hasFailed shouldBe false
                model.system.shouldBeNull()
            }
        }
    })
