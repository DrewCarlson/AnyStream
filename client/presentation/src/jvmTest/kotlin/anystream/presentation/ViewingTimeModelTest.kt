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
package anystream.presentation

import anystream.client.json
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ExtraViewingTimeBody
import anystream.models.api.MINUTES_PER_DAY
import anystream.models.api.Profile
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.presentation.profile.ViewingTimeModel
import anystream.presentation.profile.fromOptions
import anystream.presentation.profile.maxMinutesOptions
import anystream.presentation.profile.produceViewingTime
import anystream.presentation.profile.startingAt
import anystream.presentation.profile.untilOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred

private const val PATH = "/api/household/profiles/child/viewing-time"

class ViewingTimeModelTest :
    FunSpec({
        val owner = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = false)
        val child = Profile(UserPublic(UserId("child"), "child", "Child", isManaged = true), hasPin = false)

        fun server(viewingTime: ViewingTime = ViewingTime(ViewingLimits(), "UTC", watchedMinutes = 0)) =
            FakeServer().apply {
                bodies[PATH] = { json.encodeToString(viewingTime) }
                bodies["$PATH/extra"] = { json.encodeToString(viewingTime.copy(minutesLeft = 15)) }
                bodies["/api/household/profiles"] = { json.encodeToString(listOf(owner, child)) }
            }

        test("the first limits are in the time zone of the device") {
            val server = server()
            val client = server.client()
            val closed = CompletableDeferred<Unit>()
            present({
                produceViewingTime(client, child, hasOwnerPin = true, onClose = { closed.complete(Unit) }, "Europe/Berlin")
            }) { models ->
                val loaded = models.awaitModel<ViewingTimeModel> { it.viewingTime != null }
                loaded.timeZone shouldBe "Europe/Berlin"
                loaded.otherTimeZone.shouldBeNull()
                loaded.canExtend shouldBe false
                loaded.onDayChange(0, ViewingDay(maxMinutes = 30))
                models.awaitModel<ViewingTimeModel> { it.canCopyMonday }.onCopyMonday()
                models.awaitModel<ViewingTimeModel> { !it.canCopyMonday }.onSave()
                closed.await()
            }
            val request = server.requests.single { it.method == HttpMethod.Put }
            json.decodeFromString<ViewingLimits>((request.body as TextContent).text) shouldBe
                ViewingLimits(List(7) { ViewingDay(maxMinutes = 30) }, "Europe/Berlin")
        }

        test("time is added without losing what is edited, also after a failure") {
            val server = server(ViewingTime(ViewingLimits(timeZone = "Asia/Tokyo"), "Asia/Tokyo", watchedMinutes = 60, minutesLeft = 0))
            server.statuses["$PATH/extra"] = HttpStatusCode.InternalServerError
            val client = server.client()
            present({ produceViewingTime(client, child, hasOwnerPin = false, onClose = {}, "Europe/Berlin") }) { models ->
                val loaded = models.awaitModel<ViewingTimeModel> { it.viewingTime != null }
                loaded.timeZone to loaded.otherTimeZone shouldBe ("Asia/Tokyo" to "Europe/Berlin")
                loaded.pinHint.shouldNotBeNull()
                loaded.onDayChange(6, ViewingDay(maxMinutes = 90))
                loaded.onExtend(15)
                val failed = models.awaitModel<ViewingTimeModel> { it.failure != null && !it.isBusy }
                server.statuses.remove("$PATH/extra")
                failed.onExtend(15)
                val extended = models.awaitModel<ViewingTimeModel> { it.viewingTime?.minutesLeft == 15 && !it.isBusy }
                extended.failure.shouldBeNull()
                extended.days.last().maxMinutes shouldBe 90
            }
            val request = server.requests.last { it.method == HttpMethod.Post }
            json.decodeFromString<ExtraViewingTimeBody>((request.body as TextContent).text).minutes shouldBe 15
        }

        test("only who manages profiles can open it") {
            val server = server()
            val presenter = ProfilesScreenPresenter(server.client())
            present({ presenter.model(ProfilesScreenProps(onSwitched = {})) }) { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onShowViewingTime.shouldNotBeNull()(child)
                val opened = models.awaitModel<ProfilesScreenModel.Loaded> { it.viewingTime?.viewingTime != null }
                opened.viewingTime.shouldNotBeNull().run {
                    name shouldBe "Child"
                    hasOwnerPin shouldBe false
                    onClose()
                }
                models.awaitModel<ProfilesScreenModel.Loaded> { it.viewingTime == null }
            }
            server.bodies["/api/household/profiles"] = { json.encodeToString(listOf(owner)) }
            val other = ProfilesScreenPresenter(server.client())
            present({ other.model(ProfilesScreenProps(onSwitched = {})) }) { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onShowViewingTime.shouldBeNull()
            }
        }

        test("what can be chosen fits together") {
            val day = ViewingDay(maxMinutes = 50, fromMinute = 8 * 60, untilMinute = 20 * 60)
            day.label shouldBe "50 min, 8:00 to 20:00"
            ViewingDay().label shouldBe "No limit"
            day.maxMinutesOptions.count { it.first == 50 } shouldBe 1
            day.fromOptions.run { first() to last() } shouldBe ((0 to "0:00") to (23 * 60 + 30 to "23:30"))
            day.untilOptions.run { first() to last() } shouldBe ((8 * 60 + 30 to "8:30") to (MINUTES_PER_DAY to "24:00"))
            day.startingAt(9 * 60).untilMinute shouldBe 20 * 60
            day.startingAt(21 * 60).untilMinute shouldBe MINUTES_PER_DAY
        }
    })
