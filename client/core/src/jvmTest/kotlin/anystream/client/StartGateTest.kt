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

import anystream.client.api.AnyStreamApiCore
import anystream.client.api.HouseholdApiClient
import anystream.client.api.InMemoryDataStore
import anystream.client.api.SwitchProfileResult
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.models.api.SwitchProfileResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.content.TextContent
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.cancel
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val VIEWER = setOf(Permission.ViewCollection)

class StartGateTest :
    FunSpec({
        val user = UserPublic(UserId("user"), "user", "User")
        val child = UserPublic(UserId("child"), "child", "Child", isManaged = true)

        class Household : AutoCloseable {
            val store = InMemoryDataStore()
            var pin: String? = "1234"
            var version = "1"
            var isOnline = true
            var hasChild = false
            var switches = 0
            var isLimited = false

            /** What something else says that has taken the place of the server. */
            var other: Pair<HttpStatusCode, String>? = null

            /** Of a server without profiles. */
            var isOld = false
            private val cores = mutableListOf<AnyStreamApiCore>()

            private fun profiles() =
                listOfNotNull(
                    Profile(user, hasPin = pin != null, pinVersion = version.takeIf { pin != null && it.isNotEmpty() }),
                    Profile(child, hasPin = false).takeIf { hasChild },
                )

            /** Another start of the app on the same device. */
            fun start(store: SessionDataStore = this.store): AnyStreamApiCore {
                val engine = MockEngine { request ->
                    if (!isOnline) throw IOException("No connection")
                    val body = (request.body as? TextContent)?.text.orEmpty()
                    val json = headersOf("Content-Type", "application/json")
                    other?.let { (status, type) -> return@MockEngine respond("Not found", status, headersOf("Content-Type", type)) }
                    if (isOld && "household" in request.url.encodedPath) {
                        return@MockEngine respond("<html></html>", headers = headersOf("Content-Type", "text/html"))
                    }
                    when {
                        request.url.encodedPath.endsWith("/library") -> {
                            respond("[]", headers = json)
                        }

                        isLimited && request.url.encodedPath.endsWith("/switch") -> {
                            respond("", HttpStatusCode.TooManyRequests)
                        }

                        request.url.encodedPath.endsWith("/pin") -> {
                            pin = Regex("\\d{4,}").find(body)?.value
                            version += "1"
                            respond("")
                        }

                        request.url.encodedPath.endsWith("/profiles") -> {
                            respond(anystream.client.json.encodeToString(profiles()), headers = json)
                        }

                        else -> {
                            switches++
                            val next = if ("\"child\"" in body) child else user
                            val isRight = next == child || "\"$pin\"" in body
                            val answer = SwitchProfileResponse(if (next == child) "child-token" else "token", next, VIEWER)
                            if (isRight) {
                                respond(anystream.client.json.encodeToString(answer), headers = json)
                            } else {
                                respond("", HttpStatusCode.Forbidden)
                            }
                        }
                    }
                }
                return AnyStreamApiCore("https://test.local", HttpClient(engine) { install(WebSockets) }, SessionManager(store))
                    .also(cores::add)
            }

            suspend fun signIn(): AnyStreamApiCore =
                start().also {
                    it.sessionManager.replace("token", user, VIEWER)
                    HouseholdApiClient(it).getProfiles()
                }

            override fun close() = cores.forEach { it.scope.cancel() }
        }

        fun AnyStreamApiCore.gate() = sessionManager.fetchGate()

        test("signing in isn't followed by a question, the next start is") {
            Household().use { home ->
                home.signIn().gate() shouldBe StartGate.PASSED
                home.start().gate() shouldBe StartGate.PIN
                home.pin = null
                HouseholdApiClient(home.start()).getProfiles()
                home.start().gate() shouldBe StartGate.NOT_NEEDED
                home.hasChild = true
                HouseholdApiClient(home.start()).getProfiles()
                home.start().gate() shouldBe StartGate.CHOOSE
            }
        }

        test("nobody gets in before it is known whether there is a PIN") {
            Household().use { home ->
                home.start().sessionManager.replace("token", user, VIEWER)
                home.isOnline = false
                val core = home.start()
                core.gate() shouldBe StartGate.UNKNOWN
                HouseholdApiClient(core).enter() shouldBe SwitchProfileResult.Unreachable
                HouseholdApiClient(core).confirmPin("1234") shouldBe SwitchProfileResult.Unreachable
                core.gate().isLocked shouldBe true
                home.isOnline = true
                HouseholdApiClient(core).getProfiles()
                core.gate() shouldBe StartGate.PIN
            }
        }

        test("the server checks the PIN, and the session stays") {
            Household().use { home ->
                home.signIn()
                val core = home.start()
                val household = HouseholdApiClient(core)
                household.confirmPin("0000") shouldBe SwitchProfileResult.WrongPin
                core.gate() shouldBe StartGate.PIN
                household.confirmPin("1234") shouldBe SwitchProfileResult.Switched
                core.gate() shouldBe StartGate.PASSED
                core.sessionManager.fetchToken() shouldBe "token"
                home.switches shouldBe 2
            }
        }

        test("a PIN that was entered once also works without the server") {
            Household().use { home ->
                home.signIn()
                HouseholdApiClient(home.start()).confirmPin("1234")
                home.store.read("KNOWN_HOUSEHOLD").shouldNotBeNull() shouldNotContain "1234"
                home.isOnline = false
                val core = home.start()
                HouseholdApiClient(core).confirmPin("4321") shouldBe SwitchProfileResult.WrongPin
                core.gate() shouldBe StartGate.PIN
                HouseholdApiClient(core).confirmPin("1234") shouldBe SwitchProfileResult.Switched
                core.gate() shouldBe StartGate.PASSED
            }
        }

        test("wrong PINs without the server have to wait, also after another start") {
            Household().use { home ->
                home.signIn()
                HouseholdApiClient(home.start()).confirmPin("1234")
                home.isOnline = false
                repeat(5) { HouseholdApiClient(home.start()).confirmPin("0000") shouldBe SwitchProfileResult.WrongPin }
                val refused = HouseholdApiClient(home.start()).confirmPin("1234")
                (refused as SwitchProfileResult.TooManyAttempts).wait.let { it > 20.seconds && it <= 30.seconds } shouldBe true
            }
        }

        test("a changed or removed PIN and signing out are forgotten") {
            Household().use { home ->
                fun hash() =
                    SessionManager(home.store)
                        .householdStore.household.value
                        ?.pin
                home.signIn()
                HouseholdApiClient(home.start()).confirmPin("1234")
                hash().shouldNotBeNull()
                home.version = "2"
                HouseholdApiClient(home.start()).getProfiles()
                hash().shouldBeNull()

                HouseholdApiClient(home.start()).confirmPin("1234")
                home.pin = null
                HouseholdApiClient(home.start()).getProfiles()
                hash().shouldBeNull()

                home.start().sessionManager.clear()
                home.store.read("KNOWN_HOUSEHOLD").shouldBeNull()
            }
        }

        test("the PIN that the user has just chosen isn't asked, and works without the server at the next start") {
            Household().use { home ->
                home.pin = null
                val core = home.signIn()
                HouseholdApiClient(core).setPin(user.id, "5678")
                core.gate() shouldBe StartGate.PASSED
                home.isOnline = false
                val next = home.start()
                next.gate() shouldBe StartGate.PIN
                HouseholdApiClient(next).confirmPin("5678") shouldBe SwitchProfileResult.Switched
            }
        }

        test("the question can be turned off, but not while there are other profiles") {
            Household().use { home ->
                HouseholdApiClient(home.signIn()).run {
                    known.value?.canChoose shouldBe true
                    setAsksForPin(false)
                }
                val core = home.start()
                core.gate() shouldBe StartGate.NOT_NEEDED
                home.hasChild = true
                HouseholdApiClient(core).getProfiles()
                // The first answer after the start corrects what this device knew.
                core.gate() shouldBe StartGate.PIN
                HouseholdApiClient(core).known.value?.canChoose shouldBe false
            }
        }

        test("later answers don't interrupt anybody") {
            Household().use { home ->
                home.pin = null
                home.signIn()
                val core = home.start()
                HouseholdApiClient(core).getProfiles()
                core.gate() shouldBe StartGate.PASSED
                home.pin = "1234"
                HouseholdApiClient(core).getProfiles()
                core.gate() shouldBe StartGate.PASSED
                home.start().gate() shouldBe StartGate.PIN
            }
        }

        listOf(HttpStatusCode.NotFound to "text/plain", HttpStatusCode.OK to "text/html").forEach { answer ->
            test("a proxy or network that answers ${answer.first.value} doesn't open the app") {
                Household().use { home ->
                    home.start().sessionManager.replace("token", user, VIEWER)
                    home.other = answer
                    val unknown = home.start()
                    shouldThrow<IllegalStateException> { HouseholdApiClient(unknown).getProfiles() }
                    unknown.gate() shouldBe StartGate.UNKNOWN

                    home.other = null
                    HouseholdApiClient(unknown).confirmPin("1234") shouldBe SwitchProfileResult.Switched
                    home.other = answer
                    val core = home.start()
                    val household = HouseholdApiClient(core)
                    shouldThrow<IllegalStateException> { household.getProfiles() }
                    core.gate() shouldBe StartGate.PIN
                    home.start().gate() shouldBe StartGate.PIN
                    // Like without a connection.
                    household.confirmPin("0000") shouldBe SwitchProfileResult.WrongPin
                    household.confirmPin("1234") shouldBe SwitchProfileResult.Switched
                }
            }
        }

        test("a server without profiles asks nothing") {
            Household().use { home ->
                home.isOld = true
                home.start().sessionManager.replace("token", user, VIEWER)
                val core = home.start()
                core.gate() shouldBe StartGate.UNKNOWN
                HouseholdApiClient(core).getProfiles().shouldBeNull()
                core.gate() shouldBe StartGate.PASSED
                home.start().gate() shouldBe StartGate.NOT_NEEDED
            }
        }

        test("what can start without a screen asks the server when nothing is known") {
            Household().use { home ->
                home.start().sessionManager.replace("token", user, VIEWER)
                home.isOnline = false
                val core = home.start()
                HouseholdApiClient(core).findGate() shouldBe StartGate.UNKNOWN
                home.isOnline = true
                HouseholdApiClient(core).findGate() shouldBe StartGate.PIN
                home.pin = null
                home.store.remove("KNOWN_HOUSEHOLD")
                HouseholdApiClient(home.start()).findGate() shouldBe StartGate.PASSED
            }
        }

        test("a new PIN is asked at the first answer, however late it is") {
            Household().use { home ->
                home.pin = null
                home.signIn()
                val launched = home.start()
                launched.gate() shouldBe StartGate.NOT_NEEDED
                home.pin = "1234"
                HouseholdApiClient(launched).getProfiles()
                launched.gate() shouldBe StartGate.PIN

                home.pin = null
                home.hasChild = true
                HouseholdApiClient(home.start()).getProfiles()
                home.isOnline = false
                val chosen = home.start()
                HouseholdApiClient(chosen).enter() shouldBe SwitchProfileResult.Switched
                chosen.gate().isOpen shouldBe true
                home.isOnline = true
                home.pin = "1234"
                HouseholdApiClient(chosen).getProfiles()
                chosen.gate() shouldBe StartGate.PIN
            }
        }

        test("whoever was chosen without the server isn't asked again who is watching") {
            Household().use { home ->
                home.pin = null
                home.hasChild = true
                home.signIn()
                home.isOnline = false
                val core = home.start()
                HouseholdApiClient(core).enter() shouldBe SwitchProfileResult.Switched
                home.isOnline = true
                HouseholdApiClient(core).getProfiles()
                core.gate() shouldBe StartGate.PASSED
            }
        }

        test("a PIN that was set while the profiles are shown is asked") {
            Household().use { home ->
                home.pin = null
                home.hasChild = true
                home.signIn()
                val core = home.start()
                val household = HouseholdApiClient(core)
                household.getProfiles()
                home.pin = "1234"
                household.enter() shouldBe SwitchProfileResult.WrongPin
                core.gate() shouldBe StartGate.PIN
            }
        }

        test("a new PIN is asked again after the question was turned off for the one before") {
            Household().use { home ->
                HouseholdApiClient(home.signIn()).run {
                    setAsksForPin(false)
                    setPin(user.id, "4321")
                    known.value?.asksForPin shouldBe false
                    setPin(user.id, null)
                    setPin(user.id, "5678")
                    known.value?.asksForPin shouldBe true
                }
                home.start().gate() shouldBe StartGate.PIN
            }
        }

        test("the PIN of an older server works offline, until the server refuses it") {
            Household().use { home ->
                home.version = ""
                home.signIn()
                HouseholdApiClient(home.start()).confirmPin("1234") shouldBe SwitchProfileResult.Switched
                home.isOnline = false
                HouseholdApiClient(home.start()).confirmPin("1234") shouldBe SwitchProfileResult.Switched

                home.isOnline = true
                home.pin = "5678"
                HouseholdApiClient(home.start()).confirmPin("0000") shouldBe SwitchProfileResult.WrongPin
                home
                    .start()
                    .sessionManager.householdStore.household.value
                    ?.pin
                    .shouldNotBeNull()
                HouseholdApiClient(home.start()).confirmPin("1234") shouldBe SwitchProfileResult.WrongPin
                home.isOnline = false
                HouseholdApiClient(home.start()).confirmPin("1234") shouldBe SwitchProfileResult.Unreachable
            }
        }

        test("wrong PINs on another device don't keep the user out where the PIN is known") {
            Household().use { home ->
                home.signIn()
                home.isLimited = true
                (HouseholdApiClient(home.start()).confirmPin("1234") is SwitchProfileResult.TooManyAttempts) shouldBe true
                home.isLimited = false
                HouseholdApiClient(home.start()).confirmPin("1234")
                home.isLimited = true
                val core = home.start()
                HouseholdApiClient(core).confirmPin("0000") shouldBe SwitchProfileResult.WrongPin
                core.gate() shouldBe StartGate.PIN
                HouseholdApiClient(core).confirmPin("1234") shouldBe SwitchProfileResult.Switched
            }
        }

        test("a clock that was ahead starts the wait once more, and changing it doesn't give endless tries") {
            var now = Instant.fromEpochSeconds(2_000_000_000)
            val clock = object : Clock {
                override fun now(): Instant = now
            }
            val data = InMemoryDataStore()
            val store = HouseholdStore(data, clock)
            store.update(user.id, listOf(Profile(user, hasPin = true, pinVersion = "1")))
            store.remember(user.id, "1234")
            repeat(5) { store.check(user.id, "0000") shouldBe PinCheck.Wrong }
            now -= 3000.hours
            store.check(user.id, "1234") shouldBe PinCheck.Wait(30.seconds)
            now += 20.seconds
            store.check(user.id, "1234") shouldBe PinCheck.Wait(10.seconds)
            now += 10.seconds
            store.check(user.id, "1234") shouldBe PinCheck.Right

            repeat(20) {
                now += 1.hours
                store.check(user.id, "0000") shouldBe PinCheck.Wrong
            }
            now += 1.hours
            HouseholdStore(data, clock).check(user.id, "1234") shouldBe PinCheck.Unknown
        }

        test("the last profile without a PIN is entered with one press, unless it got one") {
            Household().use { home ->
                home.pin = null
                home.hasChild = true
                home.signIn()
                val core = home.start()
                core.gate() shouldBe StartGate.CHOOSE
                HouseholdApiClient(core).enter() shouldBe SwitchProfileResult.Switched
                core.gate() shouldBe StartGate.PASSED
                home.switches shouldBe 0

                val next = home.start()
                home.pin = "1234"
                HouseholdApiClient(next).enter() shouldBe SwitchProfileResult.WrongPin
                next.gate() shouldBe StartGate.PIN
            }
        }

        test("the household is still known after a switch") {
            Household().use { home ->
                home.hasChild = true
                HouseholdApiClient(home.signIn()).switchProfile(child.id, null) shouldBe SwitchProfileResult.Switched
                val next = home.start()
                next.sessionManager.fetchUser() shouldBe child
                next.gate() shouldBe StartGate.CHOOSE
            }
        }

        test("a browser only asks once for all tabs, until it is closed") {
            Household().use { home ->
                class Tab : SessionDataStore by home.store {
                    override val isBrowser = true
                    override var openedBy: String?
                        get() = home.store.read("cookie")
                        set(value) {
                            if (value == null) home.store.remove("cookie") else home.store.write("cookie", value)
                        }
                }
                home.signIn()
                val first = home.start(Tab())
                val second = home.start(Tab())
                second.gate() shouldBe StartGate.PIN
                HouseholdApiClient(first).confirmPin("1234") shouldBe SwitchProfileResult.Switched
                SessionManager(home.store)
                    .householdStore.household.value
                    ?.pin
                    .shouldBeNull()
                second.sessionManager.reload()
                second.gate() shouldBe StartGate.PASSED
                home.start(Tab()).gate() shouldBe StartGate.PASSED
                first.sessionManager.clear()
                home.store.read("cookie").shouldBeNull()
            }
        }

        test("each further wrong PIN waits longer, and a clock that was set back doesn't help") {
            val now = Clock.System.now()

            fun wait(
                count: Int,
                since: Duration = Duration.ZERO,
            ) = StoredPin("", "", 1, false, "", count, now - since).wait(now)
            listOf(4, 5, 6, 7, 8, 9, 50).map { wait(it) } shouldBe
                listOf(Duration.ZERO, 30.seconds, 1.minutes, 5.minutes, 15.minutes, 1.hours, 1.hours)
            wait(6, since = 45.seconds) shouldBe 15.seconds
            wait(6, since = 2.minutes) shouldBe Duration.ZERO
            wait(6, since = (-3).hours) shouldBe 1.minutes
            StoredPin("", "", 1, false, "").wait(Instant.fromEpochSeconds(0)) shouldBe Duration.ZERO
        }

        test("the same PIN has another hash on each device") {
            val pins = List(2) { StoredPin.of("1234", "1", rounds = 10).shouldNotBeNull() }
            (pins[0].hash == pins[1].hash) shouldBe false
            pins.map { it.matches("1234") to it.matches("1235") } shouldBe List(2) { true to false }
        }
    })
