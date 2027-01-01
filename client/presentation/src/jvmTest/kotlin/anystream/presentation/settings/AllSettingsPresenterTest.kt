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
package anystream.presentation.settings

import androidx.compose.runtime.Composable
import anystream.client.LeaveAction
import anystream.client.SkipMode
import anystream.client.json
import anystream.models.ORIGINAL_LANGUAGE
import anystream.models.Permission
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CinemaMode
import anystream.models.api.NewEpisodesResponse
import anystream.models.api.NumberStyle
import anystream.models.api.Profile
import anystream.models.api.SwitchProfileResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.pages.SettingsPlatform
import anystream.presentation.settings.pages.SettingsPresenter
import anystream.presentation.settings.pages.allPages
import anystream.presentation.settings.pages.allValues
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.routing.OverviewPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import anystream.models.api.SettingValues as Values

private const val ASK_PIN = "device.ask-pin"
private const val TRACKS = "/api/track-preferences"

class AllSettingsPresenterTest :
    FunSpec({
        fun server() =
            FakeServer().apply {
                bodies["/api/settings/pages"] = { json.encodeToString(allPages) }
                bodies["/api/settings/values"] = { json.encodeToString(Values(allValues)) }
            }

        fun FakeServer.run(
            platform: SettingsPlatform = SettingsPlatform(),
            things: Map<ThingKind, ThingsPresenter> = emptyMap(),
            permissions: Set<Permission> = emptySet(),
            block: suspend StateFlow<Any>.() -> Unit,
        ) {
            val client = client()
            session.writePermissions(permissions)
            val presenter = AllSettingsPresenter(client, SettingsPresenter(client), things, platform = platform)
            present({ presenter.model(AllSettingsProps(NumberStyle.English)) }) { it.block() }
        }

        fun SettingsModel.rows(): Map<String, SettingRow> =
            sections
                .flatMap { it.pages }
                .flatMap { it.groups }
                .flatMap { (it.content as? SettingGroupContent.Rows)?.rows.orEmpty() }
                .associateBy { it.id }

        suspend fun StateFlow<Any>.await(isExpected: (Map<String, SettingRow>) -> Boolean) =
            awaitModel<SettingsModel> { isExpected(it.rows()) }.rows()

        test("each client has the settings that it can use") {
            server().run { await { "device.quality" in it }.keys.filter { it.startsWith("device.") }.size shouldBe 9 }
            val television = SettingsPlatform(isTelevision = true, leaveActions = listOf(LeaveAction.PAUSE, LeaveAction.SOUND))
            server().run(television) {
                val rows = await { "device.quality" in it }
                rows["device.leave"]?.text shouldBe "Pause"
                rows["device.google-cast"].shouldBeNull()
                rows["device.mobile-quality"].shouldBeNull()
                rows["device.saved-quality"].shouldBeNull()
            }
            server().run(SettingsPlatform(isBrowser = true, asksForGoogleCast = true, hasMobileData = true, hasSystemCaptions = true)) {
                val rows = await { "device.quality" in it }
                rows["device.google-cast"].shouldNotBeNull()
                rows["device.mobile-quality"].shouldNotBeNull()
                rows["device.system-captions"].shouldNotBeNull()
            }
        }

        test("a setting of the device is saved at once") {
            server().run {
                await { "device.skip" in it }.getValue("device.skip").onSave(SettingInput.Values(SkipMode.AUTOMATIC.name))
                await { it["device.skip"]?.text == SkipMode.AUTOMATIC.label }
            }
        }

        test("the PIN at the start is only optional without other profiles, and turning it off needs the PIN") {
            val server = server()
            val own = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = true)
            val child = Profile(UserPublic(UserId("child"), "child", "Child", isManaged = true), hasPin = false)
            var profiles = listOf(own)
            server.bodies["/api/household/profiles"] = { json.encodeToString(profiles) }
            server.bodies["/api/household/switch"] = { json.encodeToString(SwitchProfileResponse("test-token", own.user, emptySet())) }
            val client = server.client()
            server.session.writePermissions(emptySet())
            client.household.getProfiles()
            val presenter = AllSettingsPresenter(client, SettingsPresenter(client), emptyMap())
            present({ presenter.model(AllSettingsProps(NumberStyle.English)) }) { models ->
                fun turnOff(rows: Map<String, SettingRow>) = rows.getValue(ASK_PIN).onSave(SettingInput.Values("false"))
                turnOff(models.await { it[ASK_PIN]?.text == "On" })
                models
                    .awaitModel<SettingsModel> { it.pinPrompt != null }
                    .pinPrompt
                    ?.prompt
                    ?.onDismiss
                    ?.invoke()
                val kept = models.awaitModel<SettingsModel> { it.pinPrompt == null && it.rows()[ASK_PIN]?.isSaving == false }
                kept.rows()[ASK_PIN]?.run { text to error } shouldBe ("On" to null)
                kept.feedback.shouldBeNull()

                turnOff(kept.rows())
                models
                    .awaitModel<SettingsModel> { it.pinPrompt != null }
                    .pinPrompt
                    ?.prompt
                    ?.onConfirm
                    ?.invoke("1234")
                // The hash of the PIN takes real time.
                withContext(Dispatchers.Default) {
                    withTimeout(30.seconds) { client.household.known.first { it?.asksForPin == false } }
                }
                models.await { it[ASK_PIN]?.text == "Off" }

                profiles = listOf(own, child)
                client.household.getProfiles()
                models.await { "device.quality" in it && ASK_PIN !in it }
            }
        }

        test("settings of the user are saved on the server and hidden where it has none") {
            val server = server()
            server.bodies[TRACKS] = {
                val request = server.requests.last { it.url.encodedPath == TRACKS }
                (request.body as? TextContent)?.text ?: json.encodeToString(TrackPreferences(audioLanguages = listOf("deu")))
            }
            server.missing += "/api/cinema"
            server.bodies["/api/music/preferences"] = { "" }
            server.statuses["/api/music/preferences"] = HttpStatusCode.ServiceUnavailable
            server.run {
                val rows = await { it["account.audio-language"]?.text == "German" && "account.cinema" !in it }
                // Tried again until there is an answer.
                rows["account.loudness"].shouldNotBeNull().control.shouldBeNull()
                rows.getValue("account.sdh").onSave(SettingInput.Values("true"))
                await { it["account.sdh"]?.text == "On" }["account.audio-language"]?.text shouldBe "German"
            }
        }

        test("a setting that is loaded last is shown, whether it is on or off") {
            listOf(true, false).forEach { isOn ->
                val gate = CompletableDeferred<Unit>()
                val server = server()
                server.bodies[TRACKS] = { json.encodeToString(TrackPreferences()) }
                server.bodies["/api/cinema"] = { json.encodeToString(CinemaMode(isOn = true)) }
                server.bodies["/api/new-episodes"] = {
                    gate.await()
                    json.encodeToString(NewEpisodesResponse(followsWatched = isOn))
                }
                server.run {
                    val rows = await { it["account.audio-language"]?.text != null && it["account.cinema"]?.text == "On" }
                    rows.getValue("account.follow-watched").control.shouldBeNull()
                    gate.complete(Unit)
                    await { it["account.follow-watched"]?.control != null }["account.follow-watched"]?.control shouldBe
                        SettingControl.Switch(isOn)
                }
            }
        }

        test("saving one language keeps what another device has changed") {
            val server = server()
            var saved = TrackPreferences(audioLanguages = listOf("deu"))
            server.bodies[TRACKS] = {
                (server.requests.last { it.url.encodedPath == TRACKS }.body as? TextContent)?.let { saved = json.decodeFromString(it.text) }
                json.encodeToString(saved)
            }
            server.run {
                val row = await { it["account.audio-language"]?.text == "German" }.getValue("account.audio-language")
                saved = saved.copy(subtitleLanguages = listOf("fra"))
                row.onSave(SettingInput.Values("eng"))
                await { it["account.audio-language"]?.text == "English" }["account.subtitle-language"]?.text shouldBe "French"
            }
            saved shouldBe TrackPreferences(audioLanguages = listOf("eng"), subtitleLanguages = listOf("fra"))
        }

        test("the original language can be chosen for the sound, but not for subtitles") {
            val server = server()
            var saved = TrackPreferences()
            server.bodies[TRACKS] = {
                (server.requests.last { it.url.encodedPath == TRACKS }.body as? TextContent)?.let { saved = json.decodeFromString(it.text) }
                json.encodeToString(saved)
            }
            server.run {
                val rows = await { it["account.audio-language"]?.text == "File default" }
                val subtitles = rows.getValue("account.subtitle-language")
                (subtitles.control as SettingControl.Choice).options.map { it.title } shouldNotContain "Original language"
                val sound = rows.getValue("account.audio-language").control as SettingControl.Choice
                sound.options.take(4).map { it.title } shouldContainExactly
                    listOf("File default", "Original language", "English", "Spanish")
                rows.getValue("account.audio-language").onSave(SettingInput.Values(ORIGINAL_LANGUAGE))
                await { it["account.audio-language"]?.text == "Original language" }
            }
            saved.audioLanguages shouldBe listOf(ORIGINAL_LANGUAGE)
        }

        test("pages below the overview are found by those who can open them") {
            fun search(permissions: Set<Permission>): List<OverviewPage?> {
                var found = emptyList<OverviewPage?>()
                FakeServer().run(permissions = permissions) {
                    awaitModel<SettingsModel> { !it.isLoadingPages }.search.onQuery("storage")
                    val results = awaitModel<SettingsModel> { it.search.results != null }.search.results
                    found = results.shouldNotBeNull().mapNotNull { it.entry }.map { it.overviewPage }
                }
                return found
            }
            search(setOf(Permission.Global)) shouldBe listOf(OverviewPage.STORAGE)
            search(setOf(Permission.ConfigureSystem)) shouldBe emptyList()
        }

        test("things are searched, but only loaded for a search") {
            var models = 0
            val libraries = object : ThingsPresenter {
                @Composable
                override fun model(props: ThingsProps): ThingsModel {
                    models += 1
                    return FakeThings.list
                }
            }
            server().run(things = mapOf(ThingKind.LIBRARY to libraries)) {
                val model = awaitModel<SettingsModel> { it.isLoadingPages.not() }
                models shouldBe 0
                model.search.onQuery("lights")
                val result = awaitModel<SettingsModel> { it.search.results?.isNotEmpty() == true }
                    .search
                    .results
                    .shouldNotBeNull()
                    .single()
                result.title shouldBe "Lights"
                result.entry?.thing shouldBe ThingKind.LIBRARY
                result.entry?.id shouldBe "lights"
                model.search.onQuery("nothing like this")
                awaitModel<SettingsModel> { it.search.results?.isEmpty() == true }
                    .search.results
                    .shouldNotBeNull()
                    .shouldBeEmpty()
            }
        }
    })
