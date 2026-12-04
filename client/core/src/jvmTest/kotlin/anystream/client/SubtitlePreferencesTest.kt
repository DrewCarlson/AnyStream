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
package anystream.client

import anystream.client.api.InMemoryDataStore
import anystream.models.MediaLinkId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SubtitlePreferencesTest :
    FunSpec({
        val store = InMemoryDataStore()
        val preferences = SubtitlePreferences(store)

        test("the style is kept, and an unreadable one is the default") {
            preferences.style shouldBe SubtitleStyle()
            val style = SubtitleStyle(SubtitleSize.LARGE, SubtitleColor.YELLOW, SubtitleBackground.BLACK, SubtitlePosition.HIGH)
            preferences.style = style
            SubtitlePreferences(store).style shouldBe style

            listOf("", "[]", "{\"size\":\"HUGE\"}").forEach { value ->
                store.write("SUBTITLE_STYLE", value)
                preferences.style shouldBe SubtitleStyle()
            }
        }

        test("the style of the system is only used when the user wants that") {
            preferences.usesSystemStyle shouldBe false
            preferences.usesSystemStyle = true
            SubtitlePreferences(store).usesSystemStyle shouldBe true
        }

        test("every file has its own delay until it is removed") {
            val one = MediaLinkId("one")
            val two = MediaLinkId("two")
            preferences.delays[one] shouldBe ZERO
            preferences.delays[one] = 300.milliseconds
            preferences.delays[two] = (-12).seconds
            SubtitlePreferences(store).delays.run { get(one) to get(two) } shouldBe (300.milliseconds to (-12).seconds)
            preferences.delays[one] = ZERO
            store.read("SUBTITLE_DELAYS") shouldBe "{\"two\":-12000}"
        }

        test("only the delays that were changed last are kept") {
            val delays = MediaDelays(store, "DELAYS")
            repeat(500) { delays[MediaLinkId("$it")] = 1.seconds }
            delays[MediaLinkId("0")] = 2.seconds
            delays[MediaLinkId("new")] = 3.seconds
            listOf("0", "1", "2", "new").map { delays[MediaLinkId(it)] } shouldBe listOf(2.seconds, ZERO, 1.seconds, 3.seconds)
        }
    })
