/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.client.pairing.NearbyPairingAnswer
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.PairingDevice
import anystream.models.api.PairingLink
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.pairing.PairingScannerScreenModel.State
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenProps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val PATH = "/api/users/session"
private const val CODE = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"

private class Phone(
    link: String? = null,
    device: PairingDevice? = PairingDevice("Living Room TV", "Android TV"),
    val nearby: FakeNearbyPairing = FakeNearbyPairing(),
) {
    val server = FakeServer()
    val completed = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    private val props = PairingScannerScreenProps(link, { completed.complete(Unit) }, { cancelled.complete(Unit) })
    private val presenter = PairingScannerScreenPresenter(server.client(), nearby)

    init {
        find(device)
        approve(CreateSessionResponse.Success(UserPublic(UserId("user"), "user", "User"), emptySet()))
    }

    /** Null when nothing waits for the code. */
    fun find(device: PairingDevice?) {
        val path = "$PATH/pairing/$CODE"
        if (device == null) {
            server.missing += path
        } else {
            server.missing -= path
            server.bodies[path] = { json.encodeToString(device) }
        }
    }

    fun approve(answer: CreateSessionResponse) {
        server.bodies[PATH] = { json.encodeToString(answer) }
    }

    /** The codes that were sent to sign in a device. */
    val approvals get() = server.requests
        .filter { it.url.encodedPath == PATH && it.method == HttpMethod.Post }
        .map { json.decodeFromString<CreateSessionBody>((it.body as TextContent).text).password }
    val refusals get() = server.requests.filter { it.method == HttpMethod.Delete }.map { it.url.encodedPath }

    val asked get() = server.requests.map { it.url.encodedPath }.filter { it.startsWith(PATH) }

    suspend fun use(block: suspend (next: suspend ((State) -> Boolean) -> PairingScannerScreenModel) -> Unit) =
        present({ presenter.model(props) }) { models ->
            block { condition ->
                models.awaitModel<PairingScannerScreenModel> { condition(it.state) }
            }
        }
}

private val PairingScannerScreenModel.question get() = (state as State.Asking).question
private val PairingScannerScreenModel.failure get() = (state as State.Failed).reason

class PairingScannerScreenPresenterTest :
    FunSpec({
        test("a device is only signed in after the user has seen its name and confirmed it") {
            val link = PairingLink(CODE, "https://test.local")
            listOf(CODE, link.toWebUrl(), link.toAppUrl()).forEach { text ->
                val phone = Phone()
                phone.use { next ->
                    next { it == State.Scanning }.onScanned(text)
                    val question = next { it is State.Asking }.question
                    question.name shouldBe "Living Room TV"
                    question.client shouldBe "Android TV"
                    question.serverUrl shouldBe "https://test.local"
                    question.isSigningIn shouldBe false
                    delay(200.milliseconds)
                    phone.approvals.shouldBeEmpty()

                    question.onConfirm()
                    (next { it is State.SignedIn }.state as State.SignedIn).text shouldBe "Living Room TV is signed in"
                    phone.approvals shouldBe listOf(CODE)
                    withTimeout(5.seconds) { phone.completed.await() }
                    phone.refusals.shouldBeEmpty()
                }
            }
        }

        test("a refused device is told, and never signed in") {
            val phone = Phone()
            phone.use { next ->
                next { it == State.Scanning }.onScanned(CODE)
                next { it is State.Asking }.question.onDecline()
                withTimeout(5.seconds) { phone.cancelled.await() }
                phone.refusals shouldBe listOf("$PATH/pairing/$CODE")
                phone.approvals.shouldBeEmpty()
            }
        }

        test("leaving the question decides nothing") {
            val phone = Phone(link = PairingLink(CODE, "https://test.local").toAppUrl())
            phone.use { next -> next { it is State.Asking }.onCancelled() }
            phone.approvals.shouldBeEmpty()
            phone.refusals.shouldBeEmpty()
        }

        test("a link to another server is only looked for at the own one") {
            val phone = Phone(link = PairingLink(CODE, "https://other.example").toAppUrl(), device = null)
            phone.use { next -> next { it is State.Failed }.failure shouldBe "This code belongs to another server: other.example" }
            phone.server.requests
                .map { it.url.host }
                .toSet() shouldBe setOf("test.local")
            phone.approvals.shouldBeEmpty()

            // The same server can have two addresses.
            Phone(link = PairingLink(CODE, "https://other.example").toAppUrl()).use { next -> next { it is State.Asking } }
        }

        test("another code can be scanned after one that ended or was refused") {
            val phone = Phone(device = null)
            phone.approve(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT))
            phone.use { next ->
                next { it == State.Scanning }.onScanned(CODE)
                val expired = next { it is State.Failed }
                expired.failure shouldBe "This code has expired."
                expired.onRetry()

                phone.find(PairingDevice())
                next { it == State.Scanning }.onScanned(CODE)
                next { it is State.Asking }.question.onConfirm()
                val refused = next { it is State.Failed }
                refused.failure shouldBe "Couldn't sign in the device. Its code may have expired."
                phone.completed.isCompleted shouldBe false
                refused.onRetry()

                phone.approve(CreateSessionResponse.Success(UserPublic(UserId("user"), "user", "User"), emptySet()))
                next { it == State.Scanning }.onScanned(CODE)
                next { it is State.Asking }.question.onConfirm()
                withTimeout(5.seconds) { phone.completed.await() }
            }
        }

        test("the name of a device is only text in one line, however long it is") {
            val phone = Phone(device = PairingDevice("TV\n\n\u202Eoffice\u2028" + "a".repeat(100), "\u0000"))
            phone.use { next ->
                next { it == State.Scanning }.onScanned(CODE)
                next { it is State.Asking }.question.run {
                    name shouldBe "TV office " + "a".repeat(54)
                    client shouldBe null
                }
            }
        }

        test("an older server that can't tell the name is asked without it") {
            val phone = Phone()
            phone.server.contentTypes["$PATH/pairing/$CODE"] = "text/html"
            phone.server.bodies["$PATH/pairing/$CODE"] = { "<html></html>" }
            phone.use { next ->
                next { it == State.Scanning }.onScanned(CODE)
                val question = next { it is State.Asking }.question
                question.name shouldBe null
                phone.approvals.shouldBeEmpty()
                question.onConfirm()
                (next { it is State.SignedIn }.state as State.SignedIn).text shouldBe "The device is signed in"
            }
        }

        test("a device without a server is told one after it was scanned, and only signed in after the question") {
            val phone = Phone(nearby = FakeNearbyPairing(NearbyPairingAnswer.ServerUnreachable))
            phone.use { next ->
                next { it == State.Scanning }.onScanned(NEARBY_CODE)
                next { it is State.Failed }.onRetry()
                phone.nearby.sent shouldBe listOf("https://test.local")

                phone.nearby.answer = NearbyPairingAnswer.Waiting(CODE)
                next { it == State.Scanning }.onScanned(NEARBY_CODE)
                val question = next { it is State.Asking }.question
                question.name shouldBe "Living Room TV"
                phone.approvals.shouldBeEmpty()
                question.onConfirm()
                withTimeout(5.seconds) { phone.completed.await() }
                phone.approvals shouldBe listOf(CODE)
            }
        }

        test("a link doesn't make the phone connect to a device in its network") {
            val phone = Phone(link = NEARBY_CODE, nearby = FakeNearbyPairing(NearbyPairingAnswer.Waiting(CODE)))
            phone.use { next ->
                val found = next { it is State.FoundNearby }.state as State.FoundNearby
                delay(200.milliseconds)
                phone.nearby.sent.shouldBeEmpty()
                phone.asked.shouldBeEmpty()
                found.onContinue()
                next { it is State.Asking }.question.name shouldBe "Living Room TV"
                phone.approvals.shouldBeEmpty()
            }
        }

        test("other codes are never sent to the server or into the network") {
            mapOf(
                NEARBY_CODE.replace("192.168.0.7", "8.8.8.8") to "This code doesn't work with this version of the app.",
                "https://other.example/menu" to "This code isn't for signing in a device.",
                "WIFI:S:home;P:secret;;" to "This code isn't for signing in a device.",
            ).forEach { (text, reason) ->
                val phone = Phone()
                phone.use { next ->
                    next { it == State.Scanning }.onScanned(text)
                    next { it is State.Failed }.failure shouldBe reason
                }
                phone.asked.shouldBeEmpty()
                phone.nearby.sent.shouldBeEmpty()
            }
        }
    })
