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
package anystream.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import anystream.client.DiscoveredServer
import anystream.presentation.auth.NearbyServers
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.auth.signup.SignupScreenModel
import anystream.ui.login.LoginScreen
import anystream.ui.login.SignupScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration.Companion.milliseconds

private val home = DiscoveredServer("Home", listOf("http://192.168.1.5:8888"))
private val kitchen = DiscoveredServer("Kitchen", listOf("http://192.168.1.6:8888"))

class NearbyServerListTest :
    FunSpec({
        test("servers appear below the address and are chosen with the remote") {
            val found = MutableStateFlow(emptyList<DiscoveredServer>())
            val chosen = mutableListOf<DiscoveredServer>()
            val model = LoginScreenModel(nearbyServers = NearbyServers(found, onSelect = { chosen += it }))
            ScreenFixture(hasTabs = false) { LoginScreen(model, {}) }.use { screen ->
                screen.names shouldNotContain "On your network"
                screen.focused shouldBe "Server address"

                found.value = listOf(home, kitchen)
                screen.advance(100.milliseconds)
                screen.names shouldContain "On your network"
                screen.focused shouldBe "Server address"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Home"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Kitchen"
                screen.press(Key.DirectionCenter)
                chosen shouldBe listOf(kitchen)
                screen.focused shouldBe "Kitchen"

                found.value = listOf(home, kitchen.copy(urls = kitchen.urls + "http://[fd00::6]:8888"))
                screen.advance(100.milliseconds)
                screen.focused shouldBe "Kitchen"
            }
        }

        test("the form shows the address of the chosen server instead of what was typed") {
            var url by mutableStateOf("")
            var nearby by mutableStateOf(NearbyServers())
            val screens = listOf<@Composable () -> Unit>(
                { LoginScreen(LoginScreenModel(serverUrl = url, nearbyServers = nearby), {}) },
                { SignupScreen(SignupScreenModel(serverUrl = url, nearbyServers = nearby), {}) },
            )
            screens.forEach { content ->
                url = ""
                nearby = NearbyServers()
                ScreenFixture(isTelevision = false, hasTabs = false, content = content).use { screen ->
                    fun address() =
                        screen.fields
                            .first()
                            .config[SemanticsProperties.EditableText]
                            .text
                    screen.fields
                        .first()
                        .config[SemanticsActions.SetText]
                        .action!!(AnnotatedString("https://typed"))
                    screen.advance(100.milliseconds)
                    address() shouldBe "https://typed"

                    url = "http://192.168.1.5:8888"
                    nearby = NearbyServers(replacements = 1)
                    screen.advance(100.milliseconds)
                    address() shouldBe "http://192.168.1.5:8888"
                }
            }
        }
    })
