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
package anystream.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import anystream.client.SessionDataStore
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitlePosition
import anystream.client.SubtitlePreferences
import anystream.client.SubtitleSize
import anystream.client.SubtitleStyle
import anystream.models.TrackPreferences
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.presentation.settings.SubtitleSettingsScreenModel
import anystream.ui.ScreenFixture
import anystream.ui.video.SubtitleEdge
import anystream.ui.video.SubtitleLook
import anystream.ui.video.toLook
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

private const val SYSTEM_SETTINGS = "Use the captioning settings of the system"

class SubtitleStyleSettingsTest :
    FunSpec({
        fun createPreferences() =
            SubtitlePreferences(
                object : SessionDataStore {
                    private val map = mutableMapOf<String, String>()

                    override fun read(key: String) = map[key]

                    override fun write(
                        key: String,
                        value: String,
                    ) {
                        map[key] = value
                    }

                    override fun remove(key: String) {
                        map.remove(key)
                    }
                },
            )

        fun open(
            preferences: SubtitlePreferences,
            systemLook: SubtitleLook?,
        ): ScreenFixture {
            val content: @Composable () -> Unit = { Column { SubtitleStyleSettings(preferences, systemLook) } }
            return ScreenFixture(height = 1200, hasTabs = false, screens = mapOf("screen" to content))
        }

        fun ScreenFixture.click(name: String) {
            node(name).config[SemanticsActions.OnClick].action!!()
            advance(600.milliseconds)
        }

        test("what is chosen is kept") {
            val preferences = createPreferences()
            open(preferences, systemLook = null).use { screen ->
                screen.names shouldNotContain SYSTEM_SETTINGS
                listOf("Size" to "Large", "Color" to "Yellow", "Background" to "Black box", "Position" to "High").forEach { (row, choice) ->
                    screen.click(row)
                    screen.click(choice)
                }
            }
            preferences.style shouldBe
                SubtitleStyle(SubtitleSize.LARGE, SubtitleColor.YELLOW, SubtitleBackground.BLACK, SubtitlePosition.HIGH)
        }

        test("only the position is left to choose with the settings of the system") {
            val preferences = createPreferences()
            open(preferences, SubtitleLook(scale = 2f)).use { screen ->
                fun disabled() =
                    listOf("Size", "Color", "Background", "Position").filter { SemanticsProperties.Disabled in screen.node(it).config }
                disabled() shouldBe emptyList()
                screen.click(SYSTEM_SETTINGS)
                preferences.usesSystemStyle shouldBe true
                disabled() shouldBe listOf("Size", "Color", "Background")
            }
        }

        test("the page starts at the subtitles that are shown, also after they couldn't be loaded") {
            var retries = 0
            val saved = mutableListOf<TrackPreferences>()
            var tracks: PlaybackSettingsScreenModel by mutableStateOf(PlaybackSettingsScreenModel.LoadingFailed { retries++ })
            ScreenFixture { SubtitleSettingsScreen(SubtitleSettingsScreenModel(tracks), createPreferences(), {}) }.use { screen ->
                screen.focused shouldBe "Try again"
                screen.press(Key.DirectionCenter)
                retries shouldBe 1

                tracks = PlaybackSettingsScreenModel.Loaded(TrackPreferences(), isSaving = false, hasFailedToSave = false) { saved += it }
                screen.advance(600.milliseconds)
                screen.focused shouldBe "Show subtitles"
                screen.click("Describe sounds")
                saved shouldBe listOf(TrackPreferences(prefersHearingImpaired = true))
            }
        }

        test("a box replaces the outline") {
            SubtitleStyle().toLook() shouldBe SubtitleLook()
            SubtitleStyle(color = SubtitleColor.GREEN, background = SubtitleBackground.BLACK).toLook() shouldBe
                SubtitleLook(color = Color(0xFF7CF37C), edge = SubtitleEdge.NONE, background = Color.Black)
        }
    })
