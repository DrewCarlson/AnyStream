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
package anystream.presentation.settings.things

import anystream.client.json
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.DownloadClientsResponse
import anystream.models.api.PathMapping
import anystream.models.api.SettingUnit
import anystream.models.api.limitsOf
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingInput
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred

private const val CLIENTS = "/api/download-clients"
private const val CHECK = "$CLIENTS/check"
private const val QB = "$CLIENTS/qb"

private val LIMITS = listOf("limit.metadata", "limit.start", "limit.stalled")

class DownloadClientsPresenterTest :
    FunSpec({
        fun info(
            id: String = "qb",
            name: String = "qBittorrent",
            type: DownloadClientType = DownloadClientType.QBITTORRENT,
            isEnabled: Boolean = true,
            seedMinutesGoal: Int? = null,
            mappings: List<PathMapping> = emptyList(),
            seeds: Boolean = true,
            seedsPrivate: Boolean = true,
        ) = DownloadClientInfo(
            id = DownloadClientId(id),
            settings = DownloadClientSettings(
                type = type,
                name = name,
                isEnabled = isEnabled,
                url = "http://nas.test:8080",
                username = "admin".takeIf { type == DownloadClientType.QBITTORRENT },
                pathMappings = mappings,
                seedMinutesGoal = seedMinutesGoal,
                seeds = seeds,
                seedsPrivate = seedsPrivate,
            ),
            hasSecret = true,
        )

        fun server(vararg clients: DownloadClientInfo) =
            FakeServer().apply {
                answer(CLIENTS, DownloadClientsResponse(clients.toList(), DownloadClientType.entries.map(::limitsOf)))
                clients.forEach { answer("$CLIENTS/${it.id}", it) }
                answer(CHECK, DownloadClientCheck(isWorking = true, version = "5.1"))
            }

        fun FakeServer.presenter() = DownloadClientsPresenter(client(), SettingFormPresenter(), StepsPresenter())

        test("a saved password is never sent to another address, also not by a test") {
            val server = server(info())
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("connection").onOpen()
                enter("url", "http://other.test:8080")
                awaitForm().onTest.shouldNotBeNull().invoke()
                awaitForm { it.row("secret.password").error != null }.row("secret.password").error shouldBe
                    "Enter it again for this address"
                awaitForm { !it.isBusy }.onSave()
                awaitForm { it.errorCount == 2 }
                server.count(HttpMethod.Post, CHECK) shouldBe 0
                server.count(HttpMethod.Put, QB) shouldBe 0
                enter("secret.password", "s3cret")
                await().toString() shouldNotContain "s3cret"
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            val body = server.sent<DownloadClientBody>(HttpMethod.Put, QB).single()
            body.secret shouldBe "s3cret"
            body.settings.url shouldBe "http://other.test:8080"
        }

        test("the same server with another path keeps the password") {
            val server = server(info())
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("connection").onOpen()
                enter("url", "http://NAS.test:8080/qb")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            server
                .sent<DownloadClientBody>(HttpMethod.Put, QB)
                .single()
                .secret
                .shouldBeNull()
        }

        test("a connection that doesn't work can be saved anyway") {
            val server = server(info())
            server.answer(CHECK, DownloadClientCheck(isWorking = false, problem = ClientDownloadsProblem.UNREACHABLE))
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("connection").onOpen()
                enter("username", "root")
                val form = awaitForm()
                form.mainText shouldBe "Test and save"
                form.onSaveAnyway.shouldBeNull()
                form.onSave()
                val refused = awaitForm { it.onSaveAnyway != null && !it.isBusy }
                refused.row("url").error.orEmpty() shouldContain "Couldn't connect to qBittorrent"
                server.count(HttpMethod.Put, QB) shouldBe 0
                refused.onSaveAnyway.shouldNotBeNull().invoke()
                awaitPage { it.form == null }
            }
            server.count(HttpMethod.Post, CHECK) shouldBe 1
            server.count(HttpMethod.Put, QB) shouldBe 1
        }

        test("a topic only changes its own values, and days stay as exact as they were") {
            val server = server(info(seedMinutesGoal = 1000))
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("limits").onOpen()
                val form = awaitForm()
                form.rows.map { it.id } shouldContainExactly listOf("limit.metadata", "limit.start", "limit.stalled")
                form.row("limit.start").onEdit(SettingInput.Amounts(SettingAmount("2", SettingUnit.HOURS)))
                awaitForm { it !== form }.onSave()
                awaitPage { it.form == null }
            }
            val body = server.sent<DownloadClientBody>(HttpMethod.Put, QB).single()
            body.settings.startLimitMinutes shouldBe 120
            body.settings.metadataLimitMinutes shouldBe 30
            body.settings.seedMinutesGoal shouldBe 1000
            body.settings.username shouldBe "admin"
            body.secret.shouldBeNull()
            server.count(HttpMethod.Post, CHECK) shouldBe 0
        }

        test("all path mappings can be changed, with one empty one") {
            val server = server(info(mappings = listOf(PathMapping("/a", "/mnt/a"), PathMapping("/b", "/mnt/b"))))
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("mappings").onOpen()
                awaitForm().rows.size shouldBe 6
                enter("mapping-2.client", "/c")
                awaitForm().rows.size shouldBe 8
                awaitForm().onSave()
                awaitForm { it.errorCount == 1 }.row("mapping-2.server").error shouldBe "Enter both paths, or none."
                enter("mapping-2.server", "/mnt/c")
                enter("mapping-0.client", "")
                enter("mapping-0.server", "")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            server
                .sent<DownloadClientBody>(HttpMethod.Put, QB)
                .single()
                .settings.pathMappings shouldBe
                listOf(PathMapping("/b", "/mnt/b"), PathMapping("/c", "/mnt/c"))
        }

        test("the result of a test goes when what it was about is changed") {
            val server = server(info())
            server.bodies[QB] = {
                val body = server.requests.last { it.method == HttpMethod.Put }.body as TextContent
                val settings = json.decodeFromString<DownloadClientBody>(body.text).settings
                json.encodeToString(DownloadClientInfo(DownloadClientId("qb"), settings, hasSecret = true))
            }

            fun ThingPage.result() = rows.filterIsInstance<ThingRow.Run>().first { it.action.id == "test" }.result

            suspend fun ShownThings.change(
                topic: String,
                vararg values: Pair<String, String>,
            ): ThingPage {
                awaitPage { it.form == null }.topic(topic).onOpen()
                values.forEach { (id, value) -> enter(id, value) }
                awaitForm().onSave()
                return awaitPage { it.form == null }
            }
            showThings(server.presenter(), openId = "qb") {
                awaitPage().actions.run("test")
                awaitPage { it.result() != null }
                change("name", "name" to "Torrents").result().shouldNotBeNull()
                change("mappings", "mapping-0.client" to "/downloads", "mapping-0.server" to "/mnt/downloads").result().shouldBeNull()

                awaitPage().actions.run("test")
                awaitPage { it.result() != null }.topic("connection").onOpen()
                server.answer(CHECK, DownloadClientCheck(isWorking = false, problem = ClientDownloadsProblem.UNREACHABLE))
                enter("username", "root")
                awaitForm().onSave()
                awaitForm { it.onSaveAnyway != null && !it.isBusy }.onSaveAnyway.shouldNotBeNull().invoke()
                awaitPage { it.form == null }.result().shouldBeNull()
            }
        }

        test("turning one on asks when it turns off another one") {
            val server = server(info(), info(id = "second", name = "qBittorrent 2", isEnabled = false))
            showThings(server.presenter(), openId = "second") {
                awaitPage().switch("on").onChange(true)
                awaitPage { it.question != null }.question?.text shouldBe
                    "Saving turns off qBittorrent, as only one client for torrents can be on."
                server.count(HttpMethod.Put, "$CLIENTS/second") shouldBe 0
                confirm()
                awaitPage { it.question == null }
            }
            server
                .sent<DownloadClientBody>(HttpMethod.Put, "$CLIENTS/second")
                .single()
                .settings.isEnabled shouldBe true
        }

        test("torrents aren't seeded anymore, but those of private trackers are until that is changed too") {
            val server = server(info(seedMinutesGoal = 1000))
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("seeding").onOpen()
                awaitForm().rows.map { it.id } shouldContainExactly listOf("seeds", "ratio", "seed-time")
                enter("seeds", "false")
                awaitForm { it.rows.size == 2 }.rows.map { it.id } shouldContainExactly listOf("seeds", "unseeded-private")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            val settings = server.sent<DownloadClientBody>(HttpMethod.Put, QB).single().settings
            settings.seeds shouldBe false
            settings.seedsPrivate shouldBe true
            // It comes back when they are seeded again.
            settings.seedMinutesGoal shouldBe 1000
        }

        test("other changes keep whether torrents are seeded") {
            val server = server(info(seeds = false, seedsPrivate = false))
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("name").onOpen()
                enter("name", "Torrents")
                awaitForm().onSave()
                awaitPage { it.form == null }.switch("on").onChange(false)
                await { server.count(HttpMethod.Put, QB) == 2 }
            }
            server.sent<DownloadClientBody>(HttpMethod.Put, QB).map { it.settings.seeds to it.settings.seedsPrivate } shouldBe
                List(2) { false to false }
        }

        test("one for Usenet has nothing about seeding") {
            val sab = info(id = "sab", name = "SABnzbd", type = DownloadClientType.SABNZBD)
            showThings(server(sab).presenter(), openId = "sab") {
                val topics = awaitPage().topics
                topics shouldNotContain "seeding"
                topics shouldNotContain "folder"
                topics shouldContain "category"
            }
        }

        test("one for Usenet has the limits that its server describes") {
            val sab = info(id = "sab", name = "SABnzbd", type = DownloadClientType.SABNZBD)
            val server = server(sab)
            showThings(server.presenter(), openId = "sab") {
                awaitPage().topic("limits").onOpen()
                val form = awaitForm()
                form.rows.map { it.id to it.text } shouldContainExactly listOf("limit.stalled" to "1 day", "limit.start" to "6 hours")
                enter("limit.stalled", "30")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            server.sent<DownloadClientBody>(HttpMethod.Put, "$CLIENTS/sab").single().settings.run {
                listOf(metadataLimitSeconds, startLimitSeconds, stalledLimitSeconds) shouldBe listOf(1800, 21_600, 30)
            }
        }

        test("limits of Usenet do nothing on older servers, so only those of torrents are shown") {
            val sab = info(id = "sab", name = "SABnzbd", type = DownloadClientType.SABNZBD)
            val server = server(sab, info())
            server.answer(CLIENTS, DownloadClientsResponse(listOf(sab, info())))
            showThings(server.presenter(), openId = "sab") { awaitPage().topics shouldNotContain "limits" }
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("limits").onOpen()
                awaitForm().rows.map { it.id } shouldContainExactly LIMITS
            }
        }

        test("a new one is tested before the last step") {
            val server = server()
            server.answer(CHECK, DownloadClientCheck(isWorking = false, problem = ClientDownloadsProblem.UNREACHABLE))
            val list = server.bodies.getValue(CLIENTS)
            server.answer(CLIENTS, info())
            val created = server.bodies.getValue(CLIENTS)
            server.bodies[CLIENTS] = { if (server.requests.last().method == HttpMethod.Post) created() else list() }
            showThings(server.presenter(), openId = NEW_THING) {
                await { it.items != null }
                awaitSteps { it.count == 5 }.form.onSave()
                answer("url", "http://nas.test:8080")
                fill("username", "admin")
                answer("secret.password", "secret")
                val problem = awaitSteps { it.problem != null }
                problem.problem?.text shouldBe
                    "There was no answer from http://nas.test:8080. Check the address and that qBittorrent is running."
                problem.problem?.backText shouldBe "Change address"
                problem.onSolve.shouldNotBeNull().invoke()
                awaitSteps { it.index == 1 }.form.onSave()
                val warning = DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_FOUND, path = "/downloads")
                server.answer(CHECK, DownloadClientCheck(isWorking = true, warnings = listOf(warning)))
                awaitSteps { it.index == 2 }.form.onSave()
                awaitSteps { it.index == 3 }.form.onSave()
                val last = awaitSteps { it.index == 4 }
                last.mainText shouldBe "Add download client"
                last.form.rows.map { it.id } shouldContainExactly
                    listOf("on", "name", "category", "folder") + LIMITS + listOf("mapping-0.client", "mapping-0.server")
                last.form.onSave()
                val end = awaitSteps { it.end != null }.end.shouldNotBeNull()
                end.text shouldContain "add a path mapping under Advanced"
            }
            val body = server.sent<DownloadClientBody>(HttpMethod.Post, CLIENTS).single()
            body.secret shouldBe "secret"
            body.settings.name shouldBe "qBittorrent"
            body.settings.username shouldBe "admin"
        }

        test("everything can be set before a new one is added") {
            val server = server(info())
            showThings(server.presenter(), openId = NEW_THING, isOneForm = true) {
                await { it.items != null }
                val form = awaitSteps { steps -> steps.form.rows.any { it.id == "on" } }.form
                form.rows.map { it.id } shouldContainExactly
                    listOf("type", "on", "url", "login", "username", "secret.password", "seeds", "ratio", "seed-time", "removes") +
                    listOf("name", "category", "folder") + LIMITS + listOf("mapping-0.client", "mapping-0.server")
                form.row("on").help shouldBe "Adding it turns off qBittorrent, as only one client for torrents can be on."
                form.sections.map { it.title to it.isAdvanced } shouldContainExactly
                    listOf("Finished downloads" to false, "Advanced" to true, "Time limits" to true, "Path mapping" to true)
                fill("on", "false")
                fill("url", "http://nas.test:8080")
                fill("username", "admin")
                fill("secret.password", "secret")
                fill("category", "tv")
                fill("limit.metadata", "30")
                fill("mapping-0.client", "/downloads")
                fill("mapping-0.server", "/mnt/downloads")
                awaitSteps().form.rows.map { it.id } shouldContain "mapping-1.client"

                awaitSteps()
                    .form.onTest
                    .shouldNotBeNull()
                    .invoke()
                awaitSteps { it.form.testResult != null && !it.form.isBusy }.form.testResult?.isSuccessful shouldBe true
                server.count(HttpMethod.Post, CLIENTS) shouldBe 0
                server
                    .sent<DownloadClientBody>(HttpMethod.Post, CHECK)
                    .single()
                    .settings.category shouldBe "tv"

                val list = server.bodies.getValue(CLIENTS)
                server.answer(CLIENTS, info(id = "new"))
                val created = server.bodies.getValue(CLIENTS)
                server.bodies[CLIENTS] = { if (server.requests.last().method == HttpMethod.Post) created() else list() }
                awaitSteps().form.onSave()
                await { server.count(HttpMethod.Post, CLIENTS) == 1 }
            }
            server.sent<DownloadClientBody>(HttpMethod.Post, CLIENTS).single().settings.run {
                isEnabled shouldBe false
                category shouldBe "tv"
                metadataLimitSeconds shouldBe 30
                // For older servers.
                metadataLimitMinutes shouldBe 1
                pathMappings shouldBe listOf(PathMapping("/downloads", "/mnt/downloads"))
            }
        }

        test("limits of older servers are read, and seconds can be chosen") {
            val old = info()
            old.settings.metadataLimitSeconds.shouldBeNull()
            val server = server(old)
            showThings(server.presenter(), openId = "qb") {
                awaitPage().topic("limits").onOpen()
                val form = awaitForm()
                form.row("limit.start").text shouldBe "6 hours"
                (form.row("limit.start").control as SettingControl.Number).choices.first().title shouldBe "30 seconds"
                enter("limit.stalled", "90")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            server.sent<DownloadClientBody>(HttpMethod.Put, QB).single().settings.run {
                stalledLimitSeconds shouldBe 90
                stalledLimitMinutes shouldBe 2
                startLimitSeconds shouldBe 6 * 60 * 60
            }
        }

        test("one for Usenet only needs an address and a key") {
            val server = server()
            showThings(server.presenter(), openId = NEW_THING) {
                await { it.items != null }
                fill("type", "SABNZBD")
                awaitSteps { it.count == 5 }.form.onSave()
                answer("url", "http://nas.test:8085")
                val login = awaitSteps { it.index == 2 }
                login.form.rows.map { it.id } shouldContainExactly listOf("secret.key")
                login.form.onSave()
                awaitSteps { it.form.errorCount == 1 }.form.row("secret.key").error shouldBe "Enter the API key."
            }
            server.sent<DownloadClientBody>(HttpMethod.Post, CHECK).shouldBeEmpty()
        }

        test("deleting works when nobody knows what is unfinished") {
            val server = server(info())
            showThings(server.presenter(), openId = "qb") {
                awaitPage().actions.run("delete")
                awaitPage { it.question != null }.question?.text shouldBe
                    "Running downloads go on in the client, but are no longer added to your library."
                server.answer(CLIENTS, DownloadClientsResponse())
                confirm()
                await { it.items?.isEmpty() == true && it.open == null }
            }
            server.count(HttpMethod.Delete, QB) shouldBe 1
        }

        test("deleting one isn't asked for on the page of another one") {
            val server = server(info(), info(id = "second", name = "qBittorrent 2"))
            val gate = CompletableDeferred<Unit>()
            var queues = 0
            server.bodies["/api/acquisitions"] = {
                queues += 1
                gate.await()
                ""
            }
            showThings(server.presenter(), openId = "qb") {
                awaitPage().actions.run("delete")
                await { queues == 1 }
                openId = "second"
                awaitPage { it.id == "second" }
                gate.complete(Unit)
                awaitPage { page -> page.actions.none { it.isBusy } }.question.shouldBeNull()
            }
        }
    })
