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
package anystream.service.settings

import anystream.db.SettingsDao
import anystream.db.TitleCastDao
import anystream.db.UserDao
import anystream.db.bindTestDatabase
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreviewScheduler
import anystream.library.observability.NotificationBus
import anystream.models.Permission
import anystream.models.api.SettingActionRequest
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingProblemReason
import anystream.service.dlna.DlnaSettings
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.readHardwareOptions
import anystream.settings.ServerSettings
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotBeBlank
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jooq.DSLContext
import java.nio.file.FileSystems
import kotlin.time.Duration.Companion.days

private val CONFIGURE = setOf(Permission.ConfigureSystem)

/** Settings without a row, with the reason. */
private val NOT_SHOWN = emptyMap<String, String>()

class SettingsServiceTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()

        class Fixture(
            isHardwareAllowed: Boolean = true,
            efficientCodecsAllowed: Boolean = true,
            devices: Map<String, String>? = emptyMap(),
        ) {
            val dao = SettingsDao(db)
            val actions = mockk<SettingActions> { coEvery { run(any(), any()) } returns SettingActionResult(true, "Works") }
            val casts = mockk<TitleCastDao>(relaxed = true)
            val previews = mockk<PreviewScheduler>(relaxed = true)
            val markers = mockk<MarkerScheduler>(relaxed = true)
            val loudness = mockk<LoudnessScheduler>(relaxed = true)
            private val dlna = mockk<DlnaSettings> {
                coEvery { canWatch(any()) } answers { arg<String>(0).lowercase() == "kim" }
                coEvery { findRejection(any(), any()) } returns null
            }
            private val facts = SettingFacts(
                UserDao(db),
                dlna,
                mockk<HardwareConversions> {
                    every { isAllowed } returns isHardwareAllowed
                    every { allowsEfficientCodecs } returns efficientCodecsAllowed
                    every { workingDevices } returns devices
                },
                FileSystems.getDefault(),
            )
            val service =
                SettingsService(
                    dao,
                    facts,
                    actions,
                    OldSettings(facts, dlna),
                    NotificationBus(),
                    mockk(relaxed = true),
                    casts,
                    previews,
                    markers,
                    loudness,
                    mockk(relaxed = true),
                )

            suspend fun value(id: String) = service.getValues(CONFIGURE).values.getValue(id)

            suspend fun save(vararg changes: SettingChange) = service.save(CONFIGURE, changes.toList())

            suspend fun store(
                key: String,
                value: String,
            ) = dao.save(mapOf(key to value))
        }

        suspend fun fixture(
            isHardwareAllowed: Boolean = true,
            efficientCodecsAllowed: Boolean = true,
            devices: Map<String, String>? = emptyMap(),
        ) = Fixture(isHardwareAllowed, efficientCodecsAllowed, devices).also { it.dao.createSettings(ServerSettings.all) }

        fun problemOf(result: SettingsService.Result) =
            result
                .shouldBeInstanceOf<SettingsService.Result.Rejected>()
                .rejection.problems
                .single()

        test("another language asks for the voice actors of its dubs") {
            fixture().run {
                save(SettingChange(ServerSettings.Language.key, "en"))
                save(SettingChange("libraries.scan_interval", "86400"))
                coVerify(exactly = 0) { casts.requestAll(any()) }
                save(SettingChange(ServerSettings.Language.key, "de")).shouldBeInstanceOf<SettingsService.Result.Saved>()
                coVerify(exactly = 1) { casts.requestAll(any()) }
            }
        }

        test("work in the background looks again when its setting changes") {
            fixture().run {
                fun checkCalls(
                    ofPreviews: Int,
                    ofMarkers: Int,
                    ofLoudness: Int,
                ) {
                    verify(exactly = ofPreviews) { previews.wakeUp() }
                    verify(exactly = ofMarkers) { markers.wakeUp() }
                    verify(exactly = ofLoudness) { loudness.wakeUp() }
                }
                save(SettingChange("libraries.scan_interval", "3600"))
                save(SettingChange(ServerSettings.CreatePreviews.key, "true"))
                checkCalls(0, 0, 0)
                save(SettingChange(ServerSettings.CreatePreviews.key, "false")).shouldBeInstanceOf<SettingsService.Result.Saved>()
                checkCalls(1, 0, 0)
                save(SettingChange(ServerSettings.DetectMarkers.key, "false")).shouldBeInstanceOf<SettingsService.Result.Saved>()
                checkCalls(1, 1, 0)
                save(SettingChange(ServerSettings.MeasureLoudness.key, "false")).shouldBeInstanceOf<SettingsService.Result.Saved>()
                checkCalls(1, 1, 1)
            }
        }

        test("each setting is on exactly one page") {
            val rows = SettingsLayout.groups.flatMap { it.rows }
            rows.flatMap { row -> row.settings.map { it.key } }.run {
                shouldBeUnique()
                toSet() + NOT_SHOWN.keys shouldBe ServerSettings.all.map { it.key }.toSet()
                toSet().intersect(NOT_SHOWN.keys).shouldBeEmpty()
            }
            rows.map { it.field.id }.shouldBeUnique()
            val sections = SettingsLayout.visibleTo(setOf(Permission.Global)).sections
            sections.map { it.id }.shouldBeUnique()
            val pages = sections.flatMap { it.pages }
            pages.map { it.id }.shouldBeUnique()
            pages.flatMap { it.groups }.map { it.id }.shouldBeUnique()
            pages.forEach { page ->
                page.title.shouldNotBeBlank()
                page.groups.forEach { group ->
                    withClue(group.id) {
                        (group.screen == null || group.fields.isEmpty()) shouldBe true
                        if (group.saveTogether) (group.title != null) shouldBe true
                        (group.fields.map { it.shownIf } + group.shownIf).filterNotNull().forEach { condition ->
                            rows.any { it.field.id == condition.id } shouldBe true
                        }
                    }
                }
            }
        }

        test("a value that can't be read is shown as the default with a note, and can be replaced") {
            val fixture = fixture()
            fixture.store("libraries.scan_interval", "often")
            fixture.value("libraries.scan_interval").run {
                value shouldBe "86400"
                text shouldBe "Every day"
                (note != null) shouldBe true
            }
            fixture.save(SettingChange("libraries.scan_interval", "86400")).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.value("libraries.scan_interval").note shouldBe null
        }

        test("what is only read at the start waits for a restart until it is as before") {
            val fixture = fixture()
            val id = "jobs.scan_inflight_cap"
            fixture.service.countWaiting() shouldBe 0
            fixture.save(SettingChange(id, "8"))
            fixture.save(SettingChange(id, "9"))
            fixture.save(SettingChange("libraries.scan_interval", "3600"))
            fixture.service.countWaiting() shouldBe 1
            fixture.save(SettingChange(id, "16"))
            fixture.service.countWaiting() shouldBe 0
        }

        test("0 only turns off what can be turned off") {
            val fixture = fixture()
            fixture.store("refresh.ended_cadence", "\"0\"")
            fixture.store("backups.interval", "\"0\"")
            fixture.value("refresh.ended_cadence").run {
                text shouldBe "Every 90 days"
                (note != null) shouldBe true
            }
            fixture.dao.get(ServerSettings.EndedRefresh) shouldBe 90.days
            fixture.value("backups.interval").run {
                text shouldBe "Off"
                note shouldBe null
            }
        }

        test("a stored value outside of the limits stays until it is changed") {
            val fixture = fixture()
            fixture.store("libraries.scan_interval", "\"5m\"")
            fixture.store("backups.kept", "500")
            fixture.value("libraries.scan_interval").value shouldBe "300"
            fixture
                .save(SettingChange("libraries.scan_interval", "300"), SettingChange("backups.kept", "8"))
                .shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.dao
                .findAll()
                .single { it.key == "libraries.scan_interval" }
                .value shouldBe "\"5m\""
            problemOf(fixture.save(SettingChange("libraries.scan_interval", "301"))).reason shouldBe SettingProblemReason.OUT_OF_RANGE
        }

        test("what the configuration turns off can't be turned on") {
            val fixture = fixture(isHardwareAllowed = false)
            fixture.value("hardware.enabled").run {
                value shouldBe "false"
                text shouldBe "Off"
                (lockedBy != null) shouldBe true
            }
            listOf("true", null).forEach {
                problemOf(fixture.save(SettingChange("hardware.enabled", it))).reason shouldBe SettingProblemReason.LOCKED
            }
            fixture.service.updateOld("hardware.enabled", "false").shouldBeInstanceOf<OldSettings.Result.Rejected>()
            fixture.service.resetOld("hardware.enabled").shouldBeInstanceOf<OldSettings.Result.Rejected>()
            fixture.dao.get(ServerSettings.UseHardware) shouldBe true
        }

        test("the server can disable efficient output without disabling hardware acceleration") {
            val fixture = fixture(efficientCodecsAllowed = false)
            fixture.value("hardware.enabled").value shouldBe "true"
            val id = ServerSettings.EfficientCodecs.key
            fixture.value(id).value shouldBe "false"
            problemOf(fixture.save(SettingChange(id, "true"))).reason shouldBe SettingProblemReason.LOCKED
        }

        test("efficient codecs can be turned off and reset to on") {
            val fixture = fixture()
            val id = ServerSettings.EfficientCodecs.key
            fixture.value(id).value shouldBe "true"
            fixture.save(SettingChange(id, "false")).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.dao.readHardwareOptions().usesEfficientCodecs shouldBe false
            fixture.save(SettingChange(id, null)).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.dao.readHardwareOptions().usesEfficientCodecs shouldBe true
        }

        test("the preferred card is one of the server, by its id or name") {
            val fixture = fixture(devices = mapOf("card-a" to "Arc A380", "card-b" to "UHD 770"))
            fixture.value("hardware.preferred_device").run {
                text shouldBe "Least busy"
                options shouldBe listOf(SettingOption("card-a", "Arc A380"), SettingOption("card-b", "UHD 770"))
            }
            problemOf(fixture.save(SettingChange("hardware.preferred_device", "card-c"))).reason shouldBe SettingProblemReason.NOT_AVAILABLE
            fixture.save(SettingChange("hardware.preferred_device", "card-b")).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.store("hardware.preferred_device", "arc a380")
            fixture.value("hardware.preferred_device").run {
                value shouldBe "card-a"
                text shouldBe "Arc A380"
                note shouldBe null
            }
            fixture.store("hardware.preferred_device", "gone")
            fixture.value("hardware.preferred_device").run {
                options?.last() shouldBe SettingOption("gone", "gone")
                (note != null) shouldBe true
            }
            // Nothing is known before the hardware was tested.
            fixture(devices = null).run {
                value("hardware.preferred_device").note shouldBe null
                save(SettingChange("hardware.preferred_device", "card-a")).shouldBeInstanceOf<SettingsService.Result.Saved>()
            }
        }

        test("the hours are one value in two rows") {
            val fixture = fixture()
            fixture.value("prepared.hours").run {
                value shouldBe ""
                text shouldBe "All day"
            }
            val before = fixture.value("prepared.hours").version
            fixture
                .save(
                    SettingChange("prepared.hours", "22:00-06:00", version = before),
                ).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.dao.get(ServerSettings.OptimizeFromHour) shouldBe 22
            fixture.dao.get(ServerSettings.OptimizeUntilHour) shouldBe 6
            fixture.value("prepared.hours").run {
                text shouldBe "22:00 to 06:00"
                version shouldNotBe before
            }
            // An older app changes one of them.
            fixture.service.updateOld("prepared.end_hour", "7").shouldBeInstanceOf<OldSettings.Result.Saved>()
            fixture.value("prepared.hours").value shouldBe "22:00-07:00"
            fixture.save(SettingChange("prepared.hours", null)).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.value("prepared.hours").value shouldBe ""
        }

        test("DLNA is one value in two rows") {
            val fixture = fixture()
            problemOf(fixture.save(SettingChange("dlna", "nobody"))).reason shouldBe SettingProblemReason.NOT_AVAILABLE
            fixture.save(SettingChange("dlna", "kim")).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.dao.get(ServerSettings.DlnaEnabled) shouldBe true
            fixture.dao.get(ServerSettings.DlnaUser) shouldBe "kim"
            fixture.save(SettingChange("dlna", "")).shouldBeInstanceOf<SettingsService.Result.Saved>()
            fixture.dao.get(ServerSettings.DlnaEnabled) shouldBe false
            fixture.value("dlna").text shouldBe "Off"
            fixture.store("dlna.enabled", "true")
            // As somebody typed it in an older app, usernames are in lower case.
            fixture.service.updateOld("dlna.user", "Kim").shouldBeInstanceOf<OldSettings.Result.Saved>()
            fixture.value("dlna").run {
                value shouldBe "kim"
                options?.map { it.value } shouldBe listOf("kim")
                note shouldBe null
            }
            fixture.store("dlna.user", "gone")
            fixture.value("dlna").run {
                value shouldBe "gone"
                (note != null) shouldBe true
            }
        }

        test("an action uses the saved values of what isn't sent, and saves nothing") {
            val fixture = fixture()
            fixture.store("scrobbling.lastfm_key", "saved-key")
            fixture.store("scrobbling.lastfm_secret", "saved-secret")

            suspend fun run(vararg changes: SettingChange) =
                fixture.service.tryOut(CONFIGURE, TEST_LASTFM, SettingActionRequest(changes.toList()))
            run(SettingChange("scrobbling.lastfm_secret", "new-secret"))
                .shouldBeInstanceOf<SettingsService.Result.Tried>()
                .result
                .isSuccessful shouldBe true
            coVerify {
                fixture.actions.run(TEST_LASTFM, mapOf("scrobbling.lastfm_key" to "saved-key", "scrobbling.lastfm_secret" to "new-secret"))
            }
            run(SettingChange("scrobbling.lastfm_key", null))
            coVerify {
                fixture.actions.run(
                    TEST_LASTFM,
                    mapOf("scrobbling.lastfm_key" to "", "scrobbling.lastfm_secret" to "saved-secret"),
                )
            }
            fixture.dao.get(ServerSettings.LastFmSecret) shouldBe "saved-secret"

            problemOf(run(SettingChange("scrobbling.lastfm_key", "${HIDDEN_SECRET}x"))).reason shouldBe SettingProblemReason.INVALID
            problemOf(run(SettingChange("backups.kept", "3"))).reason shouldBe SettingProblemReason.UNKNOWN
            fixture.service.tryOut(CONFIGURE, "nothing", SettingActionRequest()) shouldBe SettingsService.Result.Unknown
            fixture.service.tryOut(setOf(Permission.ManageCollection), TEST_LASTFM, SettingActionRequest()) shouldBe
                SettingsService.Result.Forbidden
        }

        test("secrets are never part of an answer") {
            val fixture = fixture()
            val secrets = ServerSettings.all.filter { it.isSecret }
            secrets.map { it.key }.toSet() shouldBe
                setOf(
                    "subtitles.opensubtitles_key",
                    "subtitles.opensubtitles_password",
                    "scrobbling.lastfm_key",
                    "scrobbling.lastfm_secret",
                    "scrobbling.trakt_id",
                    "scrobbling.trakt_secret",
                )
            secrets.forEach { setting ->
                withClue(setting.key) {
                    val saved = fixture.save(SettingChange(setting.key, "geheim")).shouldBeInstanceOf<SettingsService.Result.Saved>()
                    (listOf(saved.values.values.getValue(setting.key), fixture.value(setting.key))).forEach { value ->
                        value.toString().contains("geheim") shouldBe false
                        value.hasValue shouldBe true
                        value.text shouldBe "Saved"
                    }
                    listOf(HIDDEN_SECRET, "geheim$HIDDEN_SECRET", "", " ", "geheim\n2").forEach { entered ->
                        problemOf(fixture.save(SettingChange(setting.key, entered))).text.contains("geheim") shouldBe false
                    }
                    fixture.service
                        .updateOld(setting.key, "geheim$HIDDEN_SECRET")
                        .shouldBeInstanceOf<OldSettings.Result.Rejected>()
                        .text
                        .contains("geheim") shouldBe false
                    fixture.service.findOldByKey(setting.key)?.value shouldBe HIDDEN_SECRET
                    fixture.save(SettingChange(setting.key)).shouldBeInstanceOf<SettingsService.Result.Saved>()
                    fixture.value(setting.key).hasValue shouldBe false
                    fixture.service.findOldByKey(setting.key)?.value shouldBe ""
                }
            }
        }

        test("older apps can't store what can't be read, but amounts with a comma") {
            val fixture = fixture()

            suspend fun update(
                key: String,
                value: String,
            ) = fixture.service.updateOld(key, value)
            listOf(
                "libraries.scan_interval" to "often",
                "libraries.scan_interval" to "\"5m\"",
                "jobs.retry_backoff" to "10s,later",
                "jobs.retry_backoff" to "",
                "refresh.ended_cadence" to "0",
                "subtitles.auto_languages" to "en, nonsense",
                "hardware.decoded_codecs" to "h264, divx",
                "streaming.remote_max_mbps" to "0.5",
                "streaming.remote_max_mbps" to "1,000",
                "libraries.trash_days" to "2.5",
                "discovery.name" to "x".repeat(64),
            ).forEach { (key, value) ->
                withClue("$key=$value") { update(key, value).shouldBeInstanceOf<OldSettings.Result.Rejected>().text.shouldNotBeBlank() }
            }
            update("streaming.remote_max_mbps", "2,5").shouldBeInstanceOf<OldSettings.Result.Saved>().setting.value shouldBe "2.5"
            fixture.dao.get(ServerSettings.RemoteBandwidth) shouldBe 2.5
            update("background.paused_until", "x") shouldBe null
        }

        test("only a secret has no value and no default") {
            val fixture = fixture()
            val values = fixture.service.getValues(CONFIGURE).values
            SettingsLayout.groups.flatMap { it.rows }.forEach { row ->
                withClue(row.field.id) {
                    val value = values.getValue(row.field.id)
                    val isSecret = row.field.type == SettingFieldType.SECRET
                    (value.value == null && value.values == null) shouldBe isSecret
                    (value.hasValue != null) shouldBe isSecret
                    if (!isSecret) (value.values ?: listOf(value.value)) shouldBe (row.field.defaults ?: listOf(row.field.default))
                }
            }
            fixture.service
                .getValues(emptySet())
                .values.keys
                .shouldBeEmpty()
        }
    })
