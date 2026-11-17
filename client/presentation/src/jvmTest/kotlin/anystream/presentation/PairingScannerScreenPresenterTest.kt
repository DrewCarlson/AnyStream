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
import anystream.models.api.CreateSessionResponse
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.pairing.PairingScannerScreenProps
import io.kotest.core.spec.style.FunSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private const val PATH = "/api/users/session"

private fun body(response: CreateSessionResponse): String = json.encodeToString(response)

class PairingScannerScreenPresenterTest :
    FunSpec({
        test("another code can be scanned after one was refused") {
            val server = FakeServer()
            server.bodies[PATH] = {
                body(CreateSessionResponse.Error(passwordError = CreateSessionResponse.PasswordError.INCORRECT))
            }
            val completed = CompletableDeferred<Unit>()
            val props = PairingScannerScreenProps(onPairingCompleted = { completed.complete(Unit) }, onPairingCancelled = {})
            val presenter = PairingScannerScreenPresenter(server.client())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<PairingScannerScreenModel>().onScanned("expired")
                models.awaitModel<PairingScannerScreenModel> { it.hasFailed }.onRetry()

                server.bodies[PATH] = {
                    body(CreateSessionResponse.Success(UserPublic(UserId("user"), "user", "User"), emptySet()))
                }
                models.awaitModel<PairingScannerScreenModel> { !it.hasFailed }.onScanned("valid")
                withTimeout(5.seconds) { completed.await() }
            }
        }
    })
