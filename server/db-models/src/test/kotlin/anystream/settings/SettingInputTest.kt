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
package anystream.settings

import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValues
import anystream.models.api.check
import anystream.models.api.formatSettingHours
import anystream.models.api.formatSettingNumber
import anystream.models.api.parseSettingHours
import anystream.models.api.parseSettingNumber
import anystream.models.api.textOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class SettingInputTest :
    FunSpec({
        test("numbers can have a point or a comma") {
            mapOf(
                "2" to 2.0,
                " 2.5 " to 2.5,
                "2,5" to 2.5,
                ".5" to 0.5,
                ",5" to 0.5,
                "0,500" to 0.5,
                "1.000" to 1.0,
                "-1" to -1.0,
                "1,000" to null,
                "1,000,000" to null,
                "1.2.3" to null,
                "1e3" to null,
                "NaN" to null,
                "" to null,
                "." to null,
                "5 GB" to null,
                "9999999999999" to null,
            ).forEach { (text, number) -> (text to parseSettingNumber(text)) shouldBe (text to number) }
        }

        test("numbers are written without what they don't need") {
            listOf(2.0, 2.5, 0.125, 0.0004, -0.5, -0.0001, 1_000_000.0).map(::formatSettingNumber) shouldBe
                listOf("2", "2.5", "0.125", "0", "-0.5", "0", "1000000")
        }

        fun problemOf(
            setting: Setting<*>,
            vararg entered: String,
        ) = setting.field.check(entered.toList()).problem

        test("the limits are part of what is wrong") {
            problemOf(ServerSettings.WatcherDelay, "61") shouldBe "Enter 0 to 60 seconds."
            problemOf(ServerSettings.WatcherDelay, "2,5") shouldBe null
            problemOf(ServerSettings.DownloadStorage, "0.5") shouldBe "Enter 1 to 1,000,000 GB."
            problemOf(ServerSettings.DownloadStorage, "1,000") shouldBe "Enter the number without a comma."
            problemOf(ServerSettings.IdentifyWorkers, "2.5") shouldBe "Enter a whole number, 1 to 32."
            problemOf(ServerSettings.ScanInterval, "60") shouldBe "Enter 1 hour to 30 days."
            problemOf(ServerSettings.RetryDelays, "30", "0") shouldBe "Enter 1 second to 24 hours."
            problemOf(ServerSettings.RetryDelays) shouldBe "Add at least one."
            problemOf(ServerSettings.LowPowerEncoding, "maybe") shouldBe "Choose one of: When needed, Always, Never."
            problemOf(ServerSettings.HardwareDecoding, "h264", "divx") shouldBe "'divx' can't be chosen."
            problemOf(ServerSettings.ServerName, "a\nb") shouldBe "Enter this on one line."
            problemOf(ServerSettings.LastFmKey, "") shouldBe "Enter a value."
            ServerSettings.WatcherDelay.field
                .check("61")
                .reason shouldBe SettingProblemReason.OUT_OF_RANGE
            ServerSettings.WatcherDelay.field
                .check("x")
                .reason shouldBe SettingProblemReason.INVALID
        }

        test("a value with a name is allowed outside of the limits") {
            ServerSettings.DownloadStorage.field
                .check("0")
                .value shouldBe "0"
            ServerSettings.MissingFileDays.field
                .check("0")
                .value shouldBe "0"
            ServerSettings.ScanInterval.field
                .check("0")
                .value shouldBe "0"
            // Only that value has it, not what is rounded to it.
            listOf("0.0004", "-0.0004", "0,4").forEach {
                problemOf(ServerSettings.RemoteBandwidth, it) shouldBe "Enter 1 to 1,000 Mbps."
                problemOf(ServerSettings.ScanInterval, it) shouldBe "Enter 1 hour to 30 days."
            }
            problemOf(ServerSettings.KeptBackups, "1.0004") shouldBe "Enter a whole number, 1 to 100."
            problemOf(ServerSettings.KeptBackups, "0") shouldBe "Enter 1 to 100."
            problemOf(ServerSettings.HomeNetworks) shouldBe null
        }

        test("choices are in the order of the options, and equal entries are only kept where they mean something") {
            ServerSettings.HardwareDecoding.field
                .check(listOf("av1", "h264"))
                .values shouldBe listOf("h264", "av1")
            ServerSettings.HomeNetworks.field
                .check(listOf(" ::1", "::1"))
                .values shouldBe listOf("::1")
            ServerSettings.RetryDelays.field
                .check(listOf("60", "60"))
                .values shouldBe listOf("60", "60")
        }

        test("hours are full and different") {
            val field = SettingField("hours", SettingFieldType.TIME_RANGE, "Hours")
            field.check("22:00-06:00").value shouldBe "22:00-06:00"
            field.check("").isValid shouldBe true
            listOf("22:00-22:00", "22:30-06:00", "24:00-06:00", "22-6").forEach { field.check(it).isValid shouldBe false }
            parseSettingHours("22:00-06:00") shouldBe (22 to 6)
            formatSettingHours(9, 17) shouldBe "09:00-17:00"
            field.textOf(listOf("22:00-06:00")) shouldBe "22:00 to 06:00"
        }

        test("values in words") {
            fun textOf(
                setting: Setting<*>,
                vararg values: String,
            ) = setting.field.textOf(values.toList())
            textOf(ServerSettings.WatcherDelay, "2") shouldBe "2 seconds"
            textOf(ServerSettings.WatcherDelay, "1") shouldBe "1 second"
            textOf(ServerSettings.WatcherDelay, "0.5") shouldBe "0.5 seconds"
            textOf(ServerSettings.DownloadStorage, "0") shouldBe "No limit"
            textOf(ServerSettings.DownloadStorage, "2.5") shouldBe "2.5 GB"
            textOf(ServerSettings.OptimizedStorage, "2000") shouldBe "2,000 GB"
            textOf(ServerSettings.MissingFileDays, "365") shouldBe "1 year"
            textOf(ServerSettings.MissingFileDays, "0") shouldBe "Until I remove them"
            textOf(ServerSettings.ScanInterval, "604800") shouldBe "Every week"
            textOf(ServerSettings.ScanInterval, "86400") shouldBe "Every day"
            textOf(ServerSettings.ScanInterval, "43200") shouldBe "Every 12 hours"
            textOf(ServerSettings.ScanInterval, "129600") shouldBe "Every 36 hours"
            textOf(ServerSettings.ScanInterval, "91800") shouldBe "Every 25.5 hours"
            textOf(ServerSettings.ScanInterval, "100000") shouldBe "Every 27.778 hours"
            textOf(ServerSettings.UnreleasedImminentRefresh, "3600") shouldBe "Every hour"
            textOf(ServerSettings.EndedRefresh, "7776000") shouldBe "Every 90 days"
            textOf(ServerSettings.AiringTrail, "21600") shouldBe "6 hours"
            textOf(ServerSettings.RetryDelays, "30", "90", "3600") shouldBe "30 seconds, 90 seconds, 1 hour"
            textOf(ServerSettings.UseHardware, "true") shouldBe "On"
            textOf(ServerSettings.HardwareDecoding, *HARDWARE_CODECS.keys.toTypedArray()) shouldBe "All codecs"
            textOf(ServerSettings.HardwareDecoding, "h264", "hevc") shouldBe "H.264, HEVC"
            textOf(ServerSettings.HardwareDecoding) shouldBe "Off"
            textOf(ServerSettings.SubtitleLanguages) shouldBe "Off"
            textOf(ServerSettings.SubtitleLanguages, "eng", "deu") shouldBe "English, German"
            textOf(ServerSettings.LowPowerEncoding, "auto") shouldBe "When needed"
            textOf(ServerSettings.HomeNetworks) shouldBe "None"
        }

        test("clients can read what only newer servers know") {
            val json = Json { ignoreUnknownKeys = true }
            val field = json.decodeFromString<SettingField>(
                """{"id":"a","type":"COLOR","title":"Color","unit":"LUX","itemType":"SHADE","brightness":5}""",
            )
            field.type shouldBe null
            field.itemType shouldBe null
            field.textOf(listOf("red")) shouldBe "red"
            field.check("red").isValid shouldBe false
            SettingField("b", SettingFieldType.NUMBER, "Light", unit = "LUX").textOf(listOf("5")) shouldBe "5 LUX"
            json
                .decodeFromString<SettingValues>("""{"values":{"a":{"value":"red","text":"Red","version":"1","mood":"calm"}}}""")
                .values
                .getValue("a")
                .text shouldBe "Red"
            json
                .decodeFromString<SettingRejection>("""{"problems":[{"id":"a","reason":"TOO_RED","text":"Too red."}]}""")
                .problems
                .single()
                .reason shouldBe null
        }
    })
