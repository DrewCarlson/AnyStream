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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.util.prefs.AbstractPreferences
import java.util.prefs.Preferences

private class MemoryPreferences : AbstractPreferences(null, "") {
    val values = mutableMapOf<String, String>()

    override fun putSpi(
        key: String,
        value: String,
    ) {
        values[key] = value
    }

    override fun getSpi(key: String): String? = values[key]

    override fun removeSpi(key: String) {
        values.remove(key)
    }

    override fun removeNodeSpi() = Unit

    override fun keysSpi(): Array<String> = values.keys.toTypedArray()

    override fun childrenNamesSpi(): Array<String> = emptyArray()

    override fun childSpi(name: String): AbstractPreferences = throw UnsupportedOperationException()

    override fun syncSpi() = Unit

    override fun flushSpi() = Unit
}

class DesktopSessionDataStoreTest :
    FunSpec({
        val preferences = MemoryPreferences()
        val store = DesktopSessionDataStore(preferences)

        test("values of any length are kept") {
            listOf(20_000, Preferences.MAX_VALUE_LENGTH, 10, 0).forEach { length ->
                val value = String(CharArray(length) { 'a' + it % 26 })
                store.write("LONG", value)
                store.read("LONG") shouldBe value
            }
            preferences.values.keys shouldBe setOf("long")
        }

        test("nothing is left of a removed value") {
            store.write("LONG", "a".repeat(20_000))
            store.remove("LONG")
            store.read("LONG") shouldBe null
            preferences.values.keys.shouldBeEmpty()
        }
    })
