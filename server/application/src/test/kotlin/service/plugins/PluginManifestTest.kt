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
package anystream.service.plugins

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.io.path.writeText

class PluginManifestTest :
    FunSpec({
        val folder = tempdir().toPath()

        test("a manifest is read, also with fields of newer versions") {
            val jar = folder.resolve("good.jar").apply { writePlugin() }
            val manifest = readManifest(jar)
            manifest.findProblem().shouldBeNull()
            manifest.id shouldBe TEST_PLUGIN
            manifest.settings.map { it.key } shouldBe listOf("greeting", "token", "count")
        }

        test("files that aren't plugins are explained") {
            val text = folder.resolve("text.jar").apply { writeText("text") }
            shouldThrow<InvalidPluginException> { readManifest(text) }.message shouldContain "damaged"
            val library = folder.resolve("library.jar").apply { writePlugin(manifest = null) }
            shouldThrow<InvalidPluginException> { readManifest(library) }.message shouldContain "isn't an AnyStream plugin"
            val broken = folder.resolve("broken.jar").apply { writePlugin("""{ "id": "org.example" }""") }
            shouldThrow<InvalidPluginException> { readManifest(broken) }.message shouldContain "Couldn't read"
        }

        test("wrong values are a problem") {
            fun manifest(
                id: String = TEST_PLUGIN,
                apiVersion: Int = 1,
                settings: List<PluginSetting> = emptyList(),
            ) = PluginManifest(id, "Test", "1.0", apiVersion, "Main", settings = settings)

            manifest().findProblem().shouldBeNull()
            // The ids of providers in the server, and what would leave the folder or break an id of a title.
            listOf("wire", "", "../evil.x", "a..b", "A.b", "a.b:c", "a.b/", "a.").forEach {
                withClue(it) { manifest(id = it).findProblem().shouldNotBeNull() }
            }
            manifest(apiVersion = 99).findProblem().orEmpty() shouldContain "newer version of AnyStream"
            manifest(apiVersion = 0).findProblem().shouldNotBeNull()
            listOf(
                listOf(PluginSetting("key", "Title", type = "color")),
                listOf(PluginSetting("key", "Title", type = "choice")),
                listOf(PluginSetting("key", "Title", type = "number", default = "many")),
                listOf(PluginSetting("key", "One"), PluginSetting("key", "Two")),
            ).forEach { manifest(settings = it).findProblem().shouldNotBeNull() }
        }

        test("a required setting needs a value") {
            val settings = listOf(
                PluginSetting("days", "Days", type = "number", default = "30", isRequired = true),
                PluginSetting("token", "Token", type = "secret", isRequired = true),
                PluginSetting("other", "Other"),
            )
            val manifest = PluginManifest(TEST_PLUGIN, "Test", "1.0", 1, "Main", settings = settings)
            manifest.findMissing(mapOf("token" to " "))?.key shouldBe "token"
            manifest.findMissing(mapOf("token" to "s3cret")).shouldBeNull()
        }

        test("a stored value that doesn't fit anymore is replaced by the default") {
            val setting = PluginSetting("size", "Size", type = "choice", default = "small", choices = listOf("small", "large"))
            setting.valueOf("large") shouldBe "large"
            setting.valueOf("huge") shouldBe "small"
            setting.valueOf(null) shouldBe "small"
        }
    })
