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
package anystream.presentation.settings.pages

import anystream.models.api.NumberStyle
import anystream.models.api.SettingValue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class SettingSearchTest :
    FunSpec({
        fun search(
            query: String,
            values: Map<String, SettingValue> = allValues,
            isChangedOnly: Boolean = false,
        ): List<SettingResult>? {
            val video = SettingSlot.Rows(listOf(quality), mapOf(quality.id to valueOf("8"))) {}
            val slots =
                slotsWith(video, entries = listOf(SettingEntry("server.log", "Log", words = listOf("errors"), path = listOf("Server"))))
            val known = KnownSettings(allPages, values, slots)
            return searchSettings(allPages.fill(slots, known::findValues), slots, known, NumberStyle.English, query, isChangedOnly)
        }

        fun titles(query: String) = search(query)?.map { it.title }

        test("names, texts, words, choices and keys are found, the best first") {
            search("  ").shouldBeNull()
            titles("SCAN") shouldBe listOf("Scan interval", "Storage", "Family movies")
            titles("debounce") shouldBe listOf("Delay before reading changed files")
            titles("copying") shouldBe listOf("Delay before reading changed files")
            titles("card a")?.first() shouldBe "Preferred graphics card"
            titles("hevc") shouldBe listOf("Hardware decoding")
            titles("no limit") shouldBe listOf("Storage")
            titles("watcher.debounce_ms") shouldBe listOf("Delay before reading changed files")
            titles("graphics") shouldBe listOf("Preferred graphics card", "Hardware decoding")
            titles("nothing like this")?.shouldBeEmpty()
        }

        test("the name of the page only helps to choose") {
            titles("transcoding hardware") shouldBe listOf("Use hardware acceleration", "Hardware decoding", "Color")
            titles("gpu") shouldBe listOf("Transcoding")
        }

        test("results tell the value and the way") {
            search("scan interval")?.single() shouldBe SettingResult(
                title = "Scan interval",
                text = "Every day",
                path = listOf("Libraries"),
                place = SettingPlace("libraries", "libraries.scanning", "libraries.scan_interval"),
            )
            search("delay before")?.single()?.place?.isAdvanced shouldBe true
            search("username")?.single()?.run {
                path shouldBe listOf("Integrations", "Trakt")
                place?.isInForm shouldBe true
            }
            search("scan interval", values = emptyMap())?.single()?.text.shouldBeNull()
        }

        test("a form is one result when its name fits") {
            search("trakt")?.map { it.title to it.place } shouldBe listOf("Trakt" to SettingPlace("integrations", "integrations.trakt"))
        }

        test("settings of the device, content of screens and other pages are found, too") {
            search("1080p")?.single()?.run {
                title shouldBe "Maximum quality"
                text shouldBe "1080p, 8 Mbps"
                place?.pageId shouldBe "playback"
            }
            search("/media")?.single()?.place shouldBe SettingPlace("libraries", "libraries", "movies")
            search("errors")?.single()?.run {
                place.shouldBeNull()
                entry?.id shouldBe "server.log"
                path shouldBe listOf("Server")
            }
        }

        test("what isn't shown isn't found") {
            val values = allValues + (hardware.id to valueOf("false"))
            search("hevc", values)?.shouldBeEmpty()
            titles("saved on this device")?.shouldBeEmpty()
        }

        test("only what is changed") {
            search("", isChangedOnly = true)?.map { it.title } shouldBe listOf("Maximum quality")
            val values = allValues + mapOf(
                delay.id to valueOf("2.5"),
                interval.id to valueOf("0"),
                user.id to valueOf("kim"),
            )
            search("", values, isChangedOnly = true)?.map { it.title to it.text } shouldBe listOf(
                "Maximum quality" to "1080p, 8 Mbps",
                "Scan interval" to "Off",
                "Delay before reading changed files" to "2.5 seconds",
                "Username" to "kim",
            )
            search("scan", values, isChangedOnly = true)?.map { it.title } shouldBe listOf("Scan interval")
        }
    })
