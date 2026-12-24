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
package anystream.presentation.player

import anystream.client.json
import anystream.models.api.CinemaMode
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode

private const val MODE = "/api/cinema"

class CinemaSettingsTest :
    FunSpec({
        test("the choice is saved on the server") {
            val server = FakeServer()
            server.bodies[MODE] = { json.encodeToString(CinemaMode()) }
            val cinema = server.client().cinema
            present({ rememberCinemaSettings(cinema) ?: Unit }) { models ->
                val settings = models.awaitModel<CinemaSettings>()
                settings.isOn shouldBe false
                server.bodies[MODE] = { json.encodeToString(CinemaMode(isOn = true)) }
                settings.onChange(true)
                models.awaitModel<CinemaSettings> { it.isOn && !it.isSaving }.hasFailedToSave shouldBe false
            }
        }

        test("a choice that can't be saved isn't shown") {
            val server = FakeServer()
            server.bodies[MODE] = { json.encodeToString(CinemaMode()) }
            val cinema = server.client().cinema
            present({ rememberCinemaSettings(cinema) ?: Unit }) { models ->
                val settings = models.awaitModel<CinemaSettings>()
                server.statuses[MODE] = HttpStatusCode.InternalServerError
                settings.onChange(true)
                models.awaitModel<CinemaSettings> { it.hasFailedToSave }.isOn shouldBe false
            }
        }
    })
