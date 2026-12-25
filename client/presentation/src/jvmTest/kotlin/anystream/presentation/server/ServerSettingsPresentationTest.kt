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
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.routing.ServerPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent

private const val SETTINGS = "/api/settings"

private fun setting(
    key: String,
    type: String,
    value: String,
    defaultValue: String = value,
    tier: String = "basic",
    constraints: String? = null,
) = SettingView(key, value, type, tier, key.substringBefore('.'), key, "About $key", defaultValue, constraints, 0)

class ServerSettingsPresentationTest :
    FunSpec({
        val interval = setting("libraries.scan_interval", "duration", "\"24h\"")
        val watch = setting("libraries.watch_filesystem", "bool", "true")
        val size = setting("downloads.max_gb", "int", "10", defaultValue = "50")

        fun FakeServer.presenter(): ServerScreenPresenter {
            val client = client()
            session.writePermissions(setOf(Permission.ConfigureSystem))
            return ServerScreenPresenter(client)
        }

        fun FakeServer.answer(setting: SettingView) {
            statuses.remove("$SETTINGS/${setting.key}")
            bodies["$SETTINGS/${setting.key}"] = { json.encodeToString(setting) }
        }

        fun FakeServer.refuse(
            setting: SettingView,
            reason: String,
        ) {
            statuses["$SETTINGS/${setting.key}"] = HttpStatusCode.BadRequest
            bodies["$SETTINGS/${setting.key}"] = { reason }
        }

        test("a refused value is explained in the dialog, which closes once it is saved") {
            val server = FakeServer()
            val presenter = server.presenter()
            val props = ServerScreenProps(ServerPage.SETTINGS)
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<ServerScreenModel.Settings> { it.hasFailed }
                server.bodies[SETTINGS] = {
                    json.encodeToString(listOf(interval, watch, size, setting("libraries.scan_on_add", "bool", "true")))
                }
                failed.onRetry()
                val loaded = models.awaitModel<ServerScreenModel.Settings> { it.settings != null }
                loaded.settings shouldBe listOf(interval, watch, size)

                server.refuse(interval, "That is no time")
                loaded.onEdit(interval)
                val opened = models.awaitModel<ServerScreenModel.Settings> { it.edit != null }.edit.shouldNotBeNull()
                opened.onReset.shouldBeNull()
                opened.onSave("soon")
                val refused = models.awaitModel<ServerScreenModel.Settings> { it.edit?.error != null && !it.isBusy }
                refused.edit.shouldNotBeNull().error shouldBe "That is no time"
                refused.feedback.message.shouldBeNull()

                val changed = interval.copy(value = "\"12h\"")
                server.answer(changed)
                refused.edit.shouldNotBeNull().onSave(" 12h ")
                val saved = models.awaitModel<ServerScreenModel.Settings> { it.edit == null && !it.isBusy }
                saved.settings shouldBe listOf(changed, watch, size)
            }
            val body = server.requests.last { it.method == HttpMethod.Put }.body as TextContent
            json.decodeFromString<SettingUpdateRequest>(body.text).value shouldBe "\"12h\""
        }

        test("a refused switch keeps its value and tells why") {
            val server = FakeServer()
            server.bodies[SETTINGS] = { json.encodeToString(listOf(watch)) }
            server.refuse(watch, "Not now")
            val presenter = server.presenter()
            val props = ServerScreenProps(ServerPage.SETTINGS)
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<ServerScreenModel.Settings> { it.settings != null }
                loaded.onChange(watch, "false")
                val refused = models.awaitModel<ServerScreenModel.Settings> { it.feedback.message != null && !it.isBusy }
                refused.feedback.message shouldBe "Couldn't change Watch for new files. Not now"
                refused.settings shouldBe listOf(watch)

                val changed = watch.copy(value = "false")
                server.answer(changed)
                refused.onChange(watch, "false")
                models.awaitModel<ServerScreenModel.Settings> { it.settings == listOf(changed) }
            }
        }

        test("the default is restored") {
            val server = FakeServer()
            server.bodies[SETTINGS] = { json.encodeToString(listOf(size)) }
            server.bodies["$SETTINGS/${size.key}/reset"] = { json.encodeToString(size.copy(value = "50")) }
            val presenter = server.presenter()
            val props = ServerScreenProps(ServerPage.SETTINGS)
            present({ presenter.model(props) }) { models ->
                models.awaitModel<ServerScreenModel.Settings> { it.settings != null }.onEdit(size)
                val opened = models.awaitModel<ServerScreenModel.Settings> { it.edit != null }
                opened.edit
                    .shouldNotBeNull()
                    .onReset
                    .shouldNotBeNull()
                    .invoke()
                val restored = models.awaitModel<ServerScreenModel.Settings> { it.edit == null }
                restored.settings shouldBe listOf(size.copy(value = "50"))
            }
        }

        test("settings are named, searched and grouped") {
            val quality = setting("hardware.quality", "enum", "auto", tier = "advanced", constraints = """{"members":["auto","high"]}""")
            val secret = setting("subtitles.key", "string", "********", constraints = """{"secret":true}""")
            quality.choices shouldBe listOf("auto" to "Automatic", "high" to "High")
            quality.isSecret shouldBe false
            secret.isSecret shouldBe true
            interval.text shouldBe "24h"
            size.toValue(" 5 ") shouldBe "5"
            listOf(watch, quality).matching("watch for NEW") shouldBe listOf(watch)

            val categories = listOf(setting("other.a", "int", "1"), quality, watch).toCategories()
            categories.map { it.title } shouldBe listOf("Libraries", "Hardware acceleration", "Other")
            categories[1].basic shouldBe emptyList()
            categories[1].advanced shouldBe listOf(quality)
        }
    })
