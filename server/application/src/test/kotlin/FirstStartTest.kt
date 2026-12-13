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
package anystream

import anystream.config.AnyStreamConfig
import anystream.db.runMigrations
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.writeText

class FirstStartTest :
    FunSpec({
        fun config(
            data: Path,
            database: Path,
        ) = AnyStreamConfig(paths = AnyStreamConfig.PathsConfig(data = data), databaseUrl = "jdbc:sqlite:$database")

        test("the folders of the data and the database are created") {
            val root = tempdir().toPath()
            val config = config(root.resolve("a/data"), root.resolve("b/database/anystream.db"))
            createFolders(config)
            config.paths.data.isDirectory() shouldBe true
            runMigrations(config.databaseUrl) shouldBe true
            createFolders(config)
        }

        test("a folder that can't be created is named") {
            val root = tempdir().toPath()
            val data = root.resolve("file").createFile().resolve("data")
            shouldThrow<IOException> { createFolders(config(data, root.resolve("anystream.db"))) }
                .message
                .orEmpty() shouldContain "The folder $data can't be created"
        }

        test("a missing config file is created with its folder and then read") {
            val file = tempdir().toPath().resolve("missing/anystream.yml")
            readConfig(file.toString())
            file.exists() shouldBe true
            file.writeText("port: 7777")
            readConfig(file.toString()).port shouldBe 7777
        }

        test("a config file with another extension is ignored") {
            val file = tempdir().toPath().resolve("anystream.conf")
            readConfig(file.toString())
            file.exists() shouldBe false
            file.writeText("port: 7777")
            readConfig(file.toString()).port shouldBe AnyStreamConfig().port
        }
    })
