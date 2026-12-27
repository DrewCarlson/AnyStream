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
package anystream.presentation.settings.things

import anystream.models.api.UserDevice
import anystream.presentation.FakeServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlin.time.Clock

private const val DEVICES = "/api/users/session/list"

class DevicesPresenterTest :
    FunSpec({
        val own = UserDevice(id = "own", name = "Laptop", signedInAt = Clock.System.now(), isCurrent = true)
        val phone = UserDevice(id = "phone", name = "Phone", signedInAt = Clock.System.now())

        fun server(vararg devices: UserDevice) = FakeServer().apply { answer(DEVICES, devices.toList()) }

        test("the device in use can't be signed out here") {
            val server = server(own, phone)
            showThings(DevicesPresenter(server.client())) {
                val model = await { it.items != null }
                model.item("own").actions.shouldBeEmpty()
                model.item("phone").actions.map { it.id } shouldContainExactly listOf("sign-out")
                model.actions.map { it.id } shouldContainExactly listOf("sign-out-others")
                model.add.shouldBeNull()
            }
        }

        test("without other devices there is nothing to sign out") {
            showThings(DevicesPresenter(server(own).client())) {
                await { it.items != null }.actions.shouldBeEmpty()
            }
        }

        test("another device is signed out after a question, and its page closes") {
            val server = server(own, phone)
            server.bodies["$DEVICES/phone"] = { "" }
            showThings(DevicesPresenter(server.client()), openId = "phone") {
                awaitPage().actions.run("sign-out")
                awaitPage { it.question != null }.question?.title shouldBe "Sign out Phone?"
                server.count(HttpMethod.Delete, "$DEVICES/phone") shouldBe 0
                server.answer(DEVICES, listOf(own))
                confirm()
                await { it.open == null && it.items?.size == 1 }.feedback?.text shouldBe "Signed out Phone"
                openId.shouldBeNull()
            }
            server.count(HttpMethod.Delete, "$DEVICES/phone") shouldBe 1
        }

        test("all others are signed out from the list") {
            val server = server(own, phone)
            server.bodies["/api/users/session/revoke-others"] = { "" }
            showThings(DevicesPresenter(server.client())) {
                await { it.items != null }.actions.run("sign-out-others")
                confirm()
                await { it.feedback != null }.open.shouldBeNull()
            }
            server.count(HttpMethod.Post, "/api/users/session/revoke-others") shouldBe 1
        }

        test("the page of a device that is gone leads back to the list") {
            showThings(DevicesPresenter(server(own).client()), openId = "phone") {
                await { it.feedback != null }.feedback?.text shouldBe "This device is already signed out."
                openId.shouldBeNull()
            }
        }
    })
