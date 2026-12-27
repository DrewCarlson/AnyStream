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
package anystream.routing

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import java.io.File

/** Where addresses are written, all other code uses the functions there. */
private val ADDRESS_FILES = setOf("Addresses.kt", "OldAddresses.kt")

/** The browser tests of the web client can't read its sources. */
class WebAddressesTest :
    FunSpec({
        test("no link of the web client has an address of the settings of its own") {
            val sources = File("../web/src/jsMain/kotlin").walk().filter { it.extension == "kt" }.toList()
            sources.shouldNotBeEmpty()
            val address = Regex("\"/(settings|problems|requests|admin)[/\"?#$]")
            sources
                .filter { it.name !in ADDRESS_FILES }
                .flatMap { file -> file.readLines().filter { address in it }.map { "${file.name}: ${it.trim()}" } }
                .shouldBeEmpty()
        }
    })
