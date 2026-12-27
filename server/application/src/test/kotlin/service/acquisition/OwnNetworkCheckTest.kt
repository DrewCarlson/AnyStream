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
package anystream.service.acquisition

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.net.InetAddress
import java.net.UnknownHostException

class OwnNetworkCheckTest :
    FunSpec({
        test("a name with any address in the own network") {
            val names = mapOf(
                "public.test" to listOf("93.184.216.34"),
                "home.test" to listOf("192.168.1.1"),
                "both.test" to listOf("93.184.216.34", "10.0.0.1"),
                "server.test" to listOf("127.0.0.1"),
            )
            val check = OwnNetworkCheck { name ->
                names[name]?.map { InetAddress.getByName(it) } ?: throw UnknownHostException(name)
            }
            (names.keys + "unknown.test").filter { check.isInOwnNetwork(it) } shouldBe listOf("home.test", "both.test", "server.test")
        }
    })
