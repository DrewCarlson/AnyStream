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
package anystream.ui.server

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import anystream.models.api.SettingView
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.server.SettingEdit
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

private fun setting(
    key: String,
    type: String,
    value: String,
    tier: String = "basic",
    constraints: String? = null,
) = SettingView(key, value, type, tier, key.substringBefore('.'), "Title of $key", "", value, constraints, 0)

private fun ScreenFixture.enter(text: String) {
    // The one of the dialog is on top.
    fields
        .last()
        .config[SemanticsActions.SetText]
        .action!!(AnnotatedString(text))
    advance(200.milliseconds)
}

class ServerSettingsScreenTest :
    FunSpec({
        val watch = setting("libraries.watch", "bool", "true")
        val size = setting("libraries.size", "int", "10")
        val secret = setting("libraries.secret", "string", "********", constraints = """{"secret":true}""")
        val rare = setting("libraries.rare", "bool", "true", tier = "advanced")
        val settings = listOf(watch, size, secret, rare)

        test("settings are changed with the remote control") {
            val changes = mutableListOf<Pair<String, String>>()
            val edited = mutableListOf<String>()
            val model = ServerScreenModel.Settings(
                settings = settings,
                onChange = { setting, text -> changes += setting.key to text },
                onEdit = { edited += it.key },
            )
            ScreenFixture { ServerScreen(model, {}, {}) }.use { screen ->
                screen.moveTo("Title of libraries.watch", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                changes shouldBe listOf("libraries.watch" to "false")
                screen.moveTo("Title of libraries.size", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                edited shouldBe listOf("libraries.size")
                screen
                    .node("Title of libraries.secret")
                    .config[SemanticsProperties.Text]
                    .map { it.text } shouldBe listOf("Title of libraries.secret", "Set")

                screen.names shouldNotContain "Title of libraries.rare"
                screen.moveTo("Advanced", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Title of libraries.rare"
            }
        }

        test("the search also finds what is rarely needed") {
            ScreenFixture(isTelevision = false) { ServerScreen(ServerScreenModel.Settings(settings), {}, {}) }.use { screen ->
                screen.enter("rare")
                screen.names shouldContain "Title of libraries.rare"
                screen.names shouldNotContain "Title of libraries.watch"
                screen.enter("nothing")
                screen.names shouldContain "No settings match \"nothing\""
            }
        }

        test("a refused value stays in the dialog") {
            val saved = mutableListOf<String>()
            var edit by mutableStateOf(SettingEdit(size, onSave = { saved += it }))
            ScreenFixture { ServerScreen(ServerScreenModel.Settings(settings, edit = edit), {}, {}) }.use { screen ->
                // The keyboard of a TV opens then.
                screen.press(Key.DirectionCenter)
                screen.enter("-1")
                screen.click("Save")
                saved shouldBe listOf("-1")

                edit = edit.copy(error = "It is too small")
                screen.advance(200.milliseconds)
                screen.names shouldContain "It is too small"
                screen.fields
                    .last()
                    .config[SemanticsProperties.EditableText]
                    .text shouldBe "-1"
            }
        }

        test("the value of a secret isn't shown, and only what was changed can be restored") {
            var isRestored = false
            val changed = SettingEdit(secret, onReset = { isRestored = true })
            ScreenFixture { ServerScreen(ServerScreenModel.Settings(settings, edit = changed), {}, {}) }.use { screen ->
                screen.fields
                    .last()
                    .config[SemanticsProperties.EditableText]
                    .text shouldBe ""
                screen.click("Restore default")
                isRestored shouldBe true
            }
            ScreenFixture { ServerScreen(ServerScreenModel.Settings(settings, edit = SettingEdit(size)), {}, {}) }.use {
                it.names shouldNotContain "Restore default"
            }
        }
    })
