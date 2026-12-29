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

import anystream.db.INTERNAL_SETTINGS
import anystream.db.SettingsDao
import anystream.db.bindTestDatabase
import anystream.models.api.SettingFieldType
import anystream.models.api.check
import anystream.models.api.hasSeveralValues
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.matchers.string.shouldNotContain
import org.jooq.DSLContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ServerSettingsTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()

        test("every row of the migrations is declared or listed as one without effect") {
            val keys = SettingsDao(db).findAll().map { it.key }.toSet()
            val declared = ServerSettings.all.map { it.key }
            declared.shouldBeUnique()
            (keys - declared.toSet() - SETTINGS_WITHOUT_EFFECT).shouldBeEmpty()
            (SETTINGS_WITHOUT_EFFECT - keys).shouldBeEmpty()
            (declared intersect SETTINGS_WITHOUT_EFFECT).shouldBeEmpty()
            (declared intersect INTERNAL_SETTINGS).shouldBeEmpty()
        }

        test("the defaults are those of the migrations and survive being read and saved") {
            val rows = SettingsDao(db).findAll().associateBy { it.key }
            ServerSettings.all.forEach { setting ->
                withClue(setting.key) {
                    rows[setting.key]?.let { row ->
                        setting.storedDefault shouldBe row.defaultValue
                        setting.oldType shouldBe row.type
                        setting.read(row.value) shouldBe setting.default
                    }
                    setting.read(setting.storedDefault) shouldBe setting.default
                    val shown = checkNotNull(setting.show(setting.storedDefault))
                    if (!setting.isSecret) {
                        (setting.field.defaults ?: listOf(setting.field.default)) shouldBe shown
                        setting.field.check(shown).run {
                            problem shouldBe null
                            values shouldBe shown
                        }
                    }
                    setting.read(setting.store(shown)) shouldBe setting.default
                }
            }
        }

        test("each setting can be shown") {
            ServerSettings.all.forEach { setting ->
                val field = setting.field
                withClue(setting.key) {
                    field.title.shouldNotBeBlank()
                    setting.oldDescription() shouldNotContain "  "
                    listOfNotNull(field.min, field.max).size shouldBe if (field.min == null) 0 else 2
                    (field.defaults != null) shouldBe field.hasSeveralValues
                    (field.default == null) shouldBe (field.hasSeveralValues || setting.isSecret)
                    if (field.type == SettingFieldType.DURATION) field.units.size shouldBe 2
                    field.presets.forEach { field.check(it).value shouldBe it }
                }
            }
        }

        test("what older versions stored stays readable") {
            fun <T : Any> check(
                setting: Setting<T>,
                vararg values: Pair<String, T?>,
            ) = values.forEach { (stored, value) -> withClue("${setting.key}=$stored") { setting.read(stored) shouldBe value } }
            check(ServerSettings.WatchFiles, "true" to true, "\"false\"" to false, "maybe" to null)
            check(
                ServerSettings.ScanInterval,
                "\"24h\"" to 24.hours,
                "90m" to 90.minutes,
                "0" to Duration.ZERO,
                "0h" to Duration.ZERO,
                "often" to null,
                "-1h" to null,
            )
            check(ServerSettings.BackupInterval, "\"0\"" to Duration.ZERO)
            // 0 has no meaning for these, titles would be updated all the time.
            ServerSettings.all.filter { it.key.startsWith("refresh.") }.forEach { setting ->
                listOf("0", "\"0\"", "0h", "0s").forEach { withClue("${setting.key}=$it") { setting.read(it) shouldBe null } }
            }
            check(
                ServerSettings.RetryDelays,
                "\"30s,2m\"" to listOf(30.seconds, 2.minutes),
                "1h, 1d" to listOf(1.hours, 24.hours),
                "30s,2m," to listOf(30.seconds, 2.minutes),
                "10s,1m,1.5h" to listOf(10.seconds, 1.minutes),
                "later" to null,
                "" to null,
            )
            check(ServerSettings.WatcherDelay, "2000" to 2.seconds, "500" to 500.milliseconds)
            check(ServerSettings.RemoteBandwidth, "20" to 20.0, "2.5" to 2.5, "2,5" to 2.5, "\"8\"" to 8.0, "fast" to null)
            check(
                ServerSettings.HardwareDecoding,
                "ALL" to HARDWARE_CODECS.keys,
                "\"hevc, h264, divx\"" to setOf("h264", "hevc"),
                "" to emptySet(),
            )
            check(
                ServerSettings.SubtitleLanguages,
                "en, de" to listOf("eng", "deu"),
                "en;fr de" to listOf("eng", "fra", "deu"),
                "" to emptyList(),
            )
            check(ServerSettings.HomeNetworks, "\"10.0.0.0/8\"" to listOf("10.0.0.0/8"), "10.0.0.0/8,::1" to listOf("10.0.0.0/8", "::1"))
            check(ServerSettings.PreRollFolder, "\"/media/intro\"" to "/media/intro", "" to "")
            check(ServerSettings.LowPowerEncoding, "ON" to "on", "always" to null)
            check(ServerSettings.ServerName, "" to "AnyStream", "Living room" to "Living room")
        }

        test("values are stored in the form that older versions read") {
            fun check(
                setting: Setting<*>,
                stored: String,
                vararg values: String,
            ) = withClue(setting.key) {
                setting.store(setting.field.check(values.toList()).values) shouldBe stored
                setting.show(stored) shouldBe values.toList()
            }
            check(ServerSettings.WatcherDelay, "2500", "2.5")
            check(ServerSettings.WatcherDelay, "0", "0")
            check(ServerSettings.ScanInterval, "\"24h\"", "86400")
            check(ServerSettings.ScanInterval, "\"7d\"", "604800")
            check(ServerSettings.ScanInterval, "\"36h\"", "129600")
            check(ServerSettings.ScanInterval, "\"90m\"", "5400")
            check(ServerSettings.ScanInterval, "\"0\"", "0")
            check(ServerSettings.RetryDelays, "\"90s,2m,24h\"", "90", "120", "86400")
            check(ServerSettings.DownloadStorage, "2.5", "2.5")
            check(ServerSettings.DownloadStorage, "0", "0")
            check(ServerSettings.HardwareDecoding, "all", *HARDWARE_CODECS.keys.toTypedArray())
            check(ServerSettings.HardwareDecoding, "h264, hevc", "h264", "hevc")
            check(ServerSettings.HardwareDecoding, "")
            check(
                ServerSettings.SubtitleLanguages,
                "en, de",
                *ServerSettings.SubtitleLanguages.field
                    .check(listOf("eng", "deu"))
                    .values
                    .toTypedArray(),
            )
            check(ServerSettings.HomeNetworks, "10.0.0.0/8, ::1", "10.0.0.0/8", "::1")
            check(ServerSettings.OpenSubtitlesPassword, "\"\\\"quoted\\\"\"", "\"quoted\"")
        }

        test("every language that can be chosen is read again") {
            val setting = ServerSettings.SubtitleLanguages
            setting.field.options.forEach { option ->
                withClue(option.title) {
                    setting.show(setting.store(listOf(option.value))) shouldBe
                        listOf(option.value)
                }
            }
        }

        test("texts of older apps are kept as they were typed when they can be read") {
            fun check(
                setting: Setting<*>,
                text: String,
                stored: String?,
            ) = withClue("${setting.key}=$text") { setting.storeOld(text) shouldBe stored }
            check(ServerSettings.ScanInterval, "36h", "36h")
            check(ServerSettings.ScanInterval, "\"0\"", "\"0\"")
            check(ServerSettings.ScanInterval, "1,5h", "\"90m\"")
            check(ServerSettings.ScanInterval, "often", null)
            check(ServerSettings.RetryDelays, "\"10s,1m\"", "\"10s,1m\"")
            check(ServerSettings.RetryDelays, "1.5m, 2m", "\"90s,2m\"")
            check(ServerSettings.RetryDelays, "10", null)
            check(ServerSettings.RetryDelays, "10s,later", null)
            check(ServerSettings.RetryDelays, "10s,1.5h", "\"10s,90m\"")
            check(ServerSettings.DownloadStorage, "2,5", "2.5")
            check(ServerSettings.HardwareDecoding, "h264, divx", null)
            check(ServerSettings.SubtitleLanguages, "en, nonsense", null)
            check(ServerSettings.SubtitleLanguages, "en, de", "en, de")
        }

        test("the rows are created once, and values stay when the texts are updated") {
            val dao = SettingsDao(db)
            db.execute("DELETE FROM setting WHERE key = 'backups.kept'")
            db.execute("UPDATE setting SET value = 'often', title = 'Old' WHERE key = 'libraries.scan_interval'")
            repeat(2) { dao.createSettings(ServerSettings.all) }
            val rows = dao.findAll().associateBy { it.key }
            rows.keys shouldBe ServerSettings.all.map { it.key }.toSet() + SETTINGS_WITHOUT_EFFECT
            rows.getValue("libraries.scan_interval").run {
                value shouldBe "often"
                title shouldBe ServerSettings.ScanInterval.field.title
            }
            rows.getValue("backups.kept").value shouldBe "7"
            dao.get(ServerSettings.ScanInterval) shouldBe 24.hours
        }

        test("a new default also counts for servers that never changed the setting, but not for a choice") {
            val dao = SettingsDao(db)
            val setting = ServerSettings.FindUsers

            fun store(
                value: String,
                default: String,
            ) = db.execute("UPDATE setting SET value = ?, default_value = ? WHERE key = ?", value, default, setting.key)
            dao.createSettings(ServerSettings.all)
            dao.get(setting) shouldBe ServerSettings.FIND_USERS_BY_PART
            store(ServerSettings.FIND_USERS_BY_USERNAME, ServerSettings.FIND_USERS_BY_USERNAME)
            dao.createSettings(ServerSettings.all)
            dao.get(setting) shouldBe ServerSettings.FIND_USERS_BY_PART
            store(ServerSettings.FIND_USERS_OFF, ServerSettings.FIND_USERS_BY_USERNAME)
            dao.createSettings(ServerSettings.all)
            dao.get(setting) shouldBe ServerSettings.FIND_USERS_OFF
            // Chosen again since.
            dao.save(mapOf(setting.key to ServerSettings.FIND_USERS_BY_USERNAME))
            dao.createSettings(ServerSettings.all)
            dao.get(setting) shouldBe ServerSettings.FIND_USERS_BY_USERNAME
        }

        test("a change always has another time, and unknown keys change nothing") {
            val dao = SettingsDao(db)

            suspend fun findTime() = dao.findAll().single { it.key == "backups.kept" }.updatedAt
            db.execute("UPDATE setting SET updated_at = ? WHERE key = 'backups.kept'", Long.MAX_VALUE / 2)
            val before = findTime()
            dao.save(mapOf("backups.kept" to "3", "unknown" to "1"))
            findTime() shouldBe before + 1
            dao.get(ServerSettings.KeptBackups) shouldBe 3
            dao.findAll().find { it.key == "unknown" } shouldBe null
            ServerSettings.find("unknown") shouldBe null
            ServerSettings.find("backups.kept") shouldNotBe null
        }
    })
