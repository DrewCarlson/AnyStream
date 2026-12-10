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
package anystream.db

import anystream.models.ServerPlugin
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class ServerPluginDaoTest :
    FunSpec({
        val db by bindTestDatabase()

        test("a plugin is added, replaced and removed") {
            val dao = ServerPluginDao(db)
            dao.find("org.example.first").shouldBeNull()
            val plugin = ServerPlugin(id = "org.example.first", isEnabled = true, settings = """{"key":"value"}""")
            dao.save(plugin)
            dao.save(ServerPlugin(id = "org.example.second", isEnabled = false, settings = "{}"))
            dao.find(plugin.id) shouldBe plugin

            dao.save(plugin.copy(isEnabled = false, settings = "{}"))
            dao.findAll().map { Triple(it.id, it.isEnabled, it.settings) } shouldBe
                listOf(Triple("org.example.first", false, "{}"), Triple("org.example.second", false, "{}"))

            dao.delete("org.example.first")
            dao.delete("org.example.second")
            dao.findAll().shouldBeEmpty()
        }
    })
