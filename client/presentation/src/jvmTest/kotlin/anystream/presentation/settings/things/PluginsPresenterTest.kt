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

import anystream.models.api.PluginBody
import anystream.models.api.PluginFeature
import anystream.models.api.PluginInfo
import anystream.models.api.PluginSettingInfo
import anystream.models.api.PluginSettingType
import anystream.models.api.PluginsResponse
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingFormPresenter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod

private const val PLUGINS = "/api/admin/plugins"
private const val LIGHTS = "$PLUGINS/lights"

class PluginsPresenterTest :
    FunSpec({
        val room = PluginSettingInfo(key = "room", title = "Room", value = "Cinema", hasValue = true)

        fun key(hasValue: Boolean) =
            PluginSettingInfo(key = "key", title = "API key", type = PluginSettingType.SECRET, isRequired = true, hasValue = hasValue)

        fun plugin(
            isEnabled: Boolean = false,
            problem: String? = null,
            vararg settings: PluginSettingInfo,
        ) = PluginInfo(
            id = "lights",
            fileName = "lights.jar",
            name = "Lights",
            version = "1.2",
            author = "Kim",
            isEnabled = isEnabled,
            problem = problem,
            settings = settings.toList(),
        )

        fun server(vararg plugins: PluginInfo) = FakeServer().apply { answer(PLUGINS, PluginsResponse("/plugins", plugins.toList())) }

        fun FakeServer.presenter() = PluginsPresenter(client(), SettingFormPresenter())

        test("turning one on asks first, turning it off doesn't") {
            val server = server(plugin())
            server.answer(LIGHTS, plugin(isEnabled = true, problem = "It doesn't start."))
            showThings(server.presenter(), openId = "lights") {
                val page = awaitPage()
                page.text shouldBe "Version 1.2 by Kim"
                page.switch("/on").onChange(true)
                awaitPage { it.question != null }.question?.text.orEmpty() shouldContain "full access to your server"
                server.count(HttpMethod.Put, LIGHTS) shouldBe 0
                server.answer(PLUGINS, PluginsResponse("/plugins", listOf(plugin(isEnabled = true))))
                confirm()
                await { it.feedback != null }.feedback?.text shouldBe "It doesn't start."
                awaitPage { it.switch("/on").isOn && it.question == null }.switch("/on").onChange(false)
                await { server.count(HttpMethod.Put, LIGHTS) == 2 }
            }
            server.sent<PluginBody>(HttpMethod.Put, LIGHTS).map { it.isEnabled } shouldContainExactly listOf(true, false)
        }

        test("a required setting comes before turning it on") {
            showThings(server(plugin(settings = arrayOf(key(hasValue = false)))).presenter(), openId = "lights") {
                val switch = awaitPage().switch("/on")
                switch.isEnabled shouldBe false
                switch.help shouldBe "Enter the API key before you turn it on."
            }
        }

        test("only what was changed is sent") {
            val server = server(plugin(isEnabled = true, settings = arrayOf(room, key(hasValue = true))))
            server.answer(LIGHTS, plugin(isEnabled = true, settings = arrayOf(room, key(hasValue = true))))
            showThings(server.presenter(), openId = "lights", isOneForm = true) {
                enter("room", "Kitchen")
                awaitForm().onSave()
                await { it.open == null }
            }
            val body = server.sent<PluginBody>(HttpMethod.Put, LIGHTS).single()
            body.isEnabled shouldBe true
            body.settings shouldBe mapOf("room" to "Kitchen")
        }

        test("a setting of a newer server can only be seen") {
            val unknown = PluginSettingInfo(key = "area", title = "Area", type = null, value = "3,4")
            showThings(server(plugin(settings = arrayOf(unknown))).presenter(), openId = "lights") {
                val topic = awaitPage().topic("area")
                topic.text shouldBe "3,4"
                topic.lockedBy shouldBe "Update the app to change this"
            }
        }

        test("a file that isn't a plugin says why and has no page") {
            val file = PluginInfo(id = null, fileName = "x.jar", name = "x.jar", isUsable = false, problem = "This isn't a plugin.")
            showThings(server(file).presenter()) {
                val item = await { it.items != null }.item("x.jar")
                item.canOpen shouldBe false
                item.state shouldBe ThingState.WARNING
                item.text shouldBe "This isn't a plugin."
                item.actions.shouldBeEmpty()
            }
        }

        test("new ones are found from the empty list") {
            val server = server()
            server.answer("$PLUGINS/reload", PluginsResponse("/plugins", listOf(plugin())))
            showThings(server.presenter()) {
                val model = await { it.items != null }
                model.emptyTitle shouldBe "No plugins"
                server.answer(PLUGINS, PluginsResponse("/plugins", listOf(plugin())))
                model.actions.run("reload")
                await { it.items?.size == 1 }.items.shouldNotBeNull()
            }
        }

        test("the folder for plugins and what one adds are shown") {
            val running = PluginInfo(
                id = "lights",
                fileName = "lights.jar",
                name = "Lights",
                version = "1.2",
                isEnabled = true,
                isRunning = true,
                features = setOf(PluginFeature.SUBTITLES, PluginFeature.TASKS),
            )
            showThings(server(running).presenter(), openId = "lights") {
                await { it.items != null }.actions.single().help shouldBe "/plugins"
                awaitPage().text shouldBe "Version 1.2. Adds subtitles, scheduled tasks"
            }
        }

        test("a plugin that takes the place of another one is new") {
            val server = server(plugin())
            server.answer("$PLUGINS/reload", PluginsResponse("/plugins", listOf(plugin())))
            showThings(server.presenter()) {
                await { it.items != null }.actions.run("reload")
                await { it.feedback != null }.feedback?.text shouldBe "No new plugins"
            }

            val other = PluginInfo(id = "blinds", fileName = "blinds.jar", name = "Blinds")
            server.answer("$PLUGINS/reload", PluginsResponse("/plugins", listOf(other)))
            showThings(server.presenter()) {
                val model = await { it.items != null }
                server.answer(PLUGINS, PluginsResponse("/plugins", listOf(other)))
                model.actions.run("reload")
                val found = await { found -> found.items?.map { it.id } == listOf("blinds") && found.actions.none { it.isBusy } }
                found.feedback.shouldBeNull()
            }
        }
    })
