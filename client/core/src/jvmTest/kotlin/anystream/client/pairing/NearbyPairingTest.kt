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
package anystream.client.pairing

import anystream.client.pairing.NearbyPairingAnswer.Waiting
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket

private const val SECRET = "0123456789abcdef012345"
private const val KEY = "0123456789abcdef01234-"
private const val SERVER = "https://home.example/media"

private fun parse(rest: String) = NearbyPairingCode.parse("anystream-pair:$rest")

/** With an address of this computer that is allowed in codes. */
private fun code(
    secret: String,
    keyId: String,
    port: Int,
): NearbyPairingCode = checkNotNull(NearbyPairingCode.of(secret, keyId, port, findNetworkAddresses()))

private suspend fun CoroutineScope.listen(onServer: suspend (String) -> NearbyPairingAnswer): NearbyPairingCode {
    val codes = SocketNearbyPairing(::findNetworkAddresses).codes(onServer).stateIn(this)
    return NearbyPairingCode.parse(codes.filterNotNull().first()).shouldNotBeNull()
}

private suspend fun withListener(
    onServer: suspend (String) -> NearbyPairingAnswer,
    block: suspend CoroutineScope.(code: NearbyPairingCode) -> Unit,
) = coroutineScope {
    block(listen(onServer))
    currentCoroutineContext().cancelChildren()
}

class NearbyPairingTest :
    FunSpec({
        val hasNetwork = NetworkInterface.getNetworkInterfaces().hasMoreElements() && findNetworkAddresses().any(::isLocalAddress)

        test("a code contains where the device is") {
            val code = NearbyPairingCode.of(SECRET, KEY, 4000, listOf("127.0.0.1", "8.8.8.8", "192.168.0.7", "10.1.2.3")).shouldNotBeNull()
            code.toString() shouldBe "anystream-pair:1:$SECRET:$KEY:4000:192.168.0.7,10.1.2.3"
            NearbyPairingCode.parse(code.toString()).toString() shouldBe code.toString()
            NearbyPairingCode.of(SECRET, KEY, 4000, listOf("127.0.0.1", "8.8.8.8")).shouldBeNull()
        }

        test("codes for something else than a local device are refused") {
            parse("1:$SECRET:$KEY:4000:192.168.0.7").shouldNotBeNull()
            listOf("8.8.8.8", "127.0.0.1", "0.0.0.0", "172.32.0.1", "192.168.0.256", "010.0.0.1", "example.com", "", "10.0.0.1,1.1.1.1")
                .forEach { parse("1:$SECRET:$KEY:4000:$it").shouldBeNull() }
            parse("2:$SECRET:$KEY:4000:192.168.0.7").shouldBeNull()
            parse("1:short:$KEY:4000:192.168.0.7").shouldBeNull()
            parse("1:$SECRET:short:4000:192.168.0.7").shouldBeNull()
            parse("1:$SECRET:$KEY:80:192.168.0.7").shouldBeNull()
            parse("1:$SECRET:$KEY:4000:192.168.0.7:more").shouldBeNull()
            NearbyPairingCode.parse("1:$SECRET:$KEY:4000:192.168.0.7").shouldBeNull()
        }

        test("the proof is the one of RFC 4231") {
            hmacSha256("Jefe".encodeToByteArray(), "what do ya want for nothing?".encodeToByteArray()).toHexString() shouldBe
                "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        }

        test("a message is only read with the secret") {
            val line = writeMessage(SECRET, "text")
            readMessage(SECRET, line) shouldBe "text"
            readMessage(SECRET.reversed(), line).shouldBeNull()
            readMessage(SECRET, "${line}s").shouldBeNull()
            readMessage(SECRET, "text").shouldBeNull()
            readMessage(SECRET, "").shouldBeNull()
        }

        test("only the device with the key of the code can answer, and only that request") {
            val key = PairingKey.create()
            val line = key.sign("request", "an answer")
            PairingKey.verify(key.id, "request", line) shouldBe "an answer"
            PairingKey.verify(key.id, "other", line).shouldBeNull()
            PairingKey.verify(key.id, "request", "${line}s").shouldBeNull()
            PairingKey.verify(key.id, "request", PairingKey.create().sign("request", "an answer")).shouldBeNull()
            PairingKey.verify(key.id, "request", "an answer").shouldBeNull()
        }

        test("a phone tells the server and gets the code to approve").config(enabled = hasNetwork) {
            val servers = mutableListOf<String>()
            val onServer = { url: String ->
                servers += url
                Waiting("code $url")
            }
            withListener(onServer) { code ->
                val phone = SocketNearbyPairing(::findNetworkAddresses)
                // Anything else than the plain address of a server never gets to the app.
                phone.send(code, "javascript:alert(1)") shouldBe NearbyPairingAnswer.ServerUnreachable
                phone.send(code, "https://user:password@home.example") shouldBe NearbyPairingAnswer.ServerUnreachable
                phone.send(code, SERVER) shouldBe Waiting("code $SERVER")
                // Each code only works for one server.
                phone.send(code, SERVER).shouldBeNull()
                servers shouldBe listOf(SERVER)
            }
        }

        test("nobody without the code can tell a server").config(enabled = hasNetwork) {
            var requests = 0
            val onServer = { _: String ->
                requests++
                Waiting("code")
            }
            withListener(onServer) { code ->
                SocketNearbyPairing(::findNetworkAddresses).send(code(SECRET, code.keyId, code.port), SERVER).shouldBeNull()
                // Neither do they stop the others.
                val silent = List(3) { Socket(InetAddress.getByName(code.addresses.first()), code.port) }
                Socket(InetAddress.getByName(code.addresses.first()), code.port).use {
                    it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray())
                    it.getInputStream().read() shouldBe -1
                }
                requests shouldBe 0
                SocketNearbyPairing(::findNetworkAddresses).send(code, SERVER) shouldBe Waiting("code")
                silent.forEach(Socket::close)
            }
        }

        test("an answer from something else than the device is ignored").config(enabled = hasNetwork) {
            withListener({ Waiting("code") }) { code ->
                SocketNearbyPairing(::findNetworkAddresses).send(code(code.secret, KEY, code.port), SERVER).shouldBeNull()
            }
        }

        test("a second phone is told that the device is busy").config(enabled = hasNetwork) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val onServer: suspend (String) -> NearbyPairingAnswer = {
                started.complete(Unit)
                finish.await()
                Waiting("code")
            }
            withListener(onServer) { code ->
                val phone = SocketNearbyPairing(::findNetworkAddresses)
                val first = async { phone.send(code, SERVER) }
                started.await()
                phone.send(code, SERVER) shouldBe NearbyPairingAnswer.Busy
                finish.complete(Unit)
                first.await() shouldBe Waiting("code")
            }
        }
    })
