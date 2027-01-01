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

import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.DatabaseBackup
import anystream.presentation.FakeServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Clock

private const val BACKUPS = "/api/admin/backups"
private const val NAME = "backup-1.db"

class BackupsPresenterTest :
    FunSpec({
        val backup = DatabaseBackup(NAME, Clock.System.now(), sizeBytes = 1_000_000, reason = BackupReason.MANUAL)

        fun server(preparedRestore: String? = null) =
            FakeServer().apply { answer(BACKUPS, BackupsResponse(listOf(backup), folder = "/backups", preparedRestore = preparedRestore)) }

        test("a backup is made once at a time") {
            val server = server()
            val gate = CompletableDeferred<Unit>()
            val list = server.bodies.getValue(BACKUPS)
            server.answer(BACKUPS, backup)
            val created = server.bodies.getValue(BACKUPS)
            server.bodies[BACKUPS] = {
                if (server.requests.last().method == HttpMethod.Post) {
                    gate.await()
                    created()
                } else {
                    list()
                }
            }
            showThings(BackupsPresenter(server.client())) {
                val add = await { it.items != null }.add.shouldNotBeNull()
                add.help shouldBe "Saved in /backups"
                repeat(2) { add.onRun() }
                await { it.add?.isBusy == true }.add?.title shouldBe "Creating a backup…"
                gate.complete(Unit)
                await { it.add?.isBusy == false }.feedback?.text shouldBe "Backup created"
            }
            server.count(HttpMethod.Post, BACKUPS) shouldBe 1
        }

        test("restoring asks first and says that the server has to be restarted") {
            val server = server()
            server.bodies["$BACKUPS/$NAME/restore"] = { "" }
            showThings(BackupsPresenter(server.client()), openId = NAME) {
                awaitPage().actions.run("restore")
                awaitPage { it.question != null }.question?.text.orEmpty() shouldContain "all users will have to sign in again"
                server.count(HttpMethod.Post, "$BACKUPS/$NAME/restore") shouldBe 0
                server.answer(BACKUPS, BackupsResponse(listOf(backup), folder = "/backups", preparedRestore = NAME))
                confirm()
                val banner = await { it.banner != null }.banner.shouldNotBeNull()
                banner.text shouldContain "Restart the server to restore the backup of"
                banner.action?.title shouldBe "Cancel restore"
                openId.shouldBeNull()
            }
        }

        test("a prepared restore is taken back") {
            val server = server(preparedRestore = NAME)
            server.bodies["$BACKUPS/restore"] = { "" }
            showThings(BackupsPresenter(server.client())) {
                val banner = await { it.banner != null }.banner.shouldNotBeNull()
                server.answer(BACKUPS, BackupsResponse(listOf(backup), folder = "/backups"))
                banner.action.shouldNotBeNull().onRun()
                await { it.banner == null }
            }
            server.count(HttpMethod.Delete, "$BACKUPS/restore") shouldBe 1
        }

        test("before a prepared backup is deleted, the question says that it will still be restored") {
            showThings(BackupsPresenter(server().client()), openId = NAME) {
                awaitPage().actions.run("delete")
                awaitPage { it.question != null }.question?.text shouldBe "This can't be undone."
            }
            showThings(BackupsPresenter(server(preparedRestore = NAME).client()), openId = NAME) {
                awaitPage().actions.run("delete")
                awaitPage { it.question != null }.question?.text.orEmpty() shouldContain "will still be restored"
            }
        }

        test("a backup that can't be deleted stays with the reason") {
            val server = server()
            server.bodies["$BACKUPS/$NAME"] = { "" }
            server.statuses["$BACKUPS/$NAME"] = HttpStatusCode.InternalServerError
            showThings(BackupsPresenter(server.client())) {
                await { it.items != null }.item(NAME).actions.run("delete")
                confirm()
                awaitPage { it.question?.error != null }
                await().items?.size shouldBe 1
            }
        }
    })
