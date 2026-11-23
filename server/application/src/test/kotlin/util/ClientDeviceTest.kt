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
package anystream.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private const val WEBKIT = "AppleWebKit/537.36 (KHTML, like Gecko)"

class ClientDeviceTest :
    FunSpec({
        listOf(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) $WEBKIT Chrome/131.0.0.0 Safari/537.36" to "Chrome on macOS",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $WEBKIT Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0" to "Edge on Windows",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) $WEBKIT Chrome/131.0.0.0 Mobile Safari/537.36" to "Chrome on Android",
            "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0" to "Firefox on Linux",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) $WEBKIT Version/18.1 Mobile/15E148 Safari/604.1" to "Safari on iPhone",
            "Mozilla/5.0 (Unknown)" to null,
            "ktor-client" to null,
        ).forEach { (userAgent, name) ->
            test("the browser of '$userAgent' is $name") {
                describeBrowser(userAgent) shouldBe name
            }
        }
    })
