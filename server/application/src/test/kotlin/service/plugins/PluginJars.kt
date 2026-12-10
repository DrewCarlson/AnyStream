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

import testplugin.TestPlugin
import java.nio.file.Path
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.io.path.createParentDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.relativeTo
import kotlin.io.path.toPath
import kotlin.io.path.walk

internal const val TEST_PLUGIN = "org.example.test"

internal fun testManifest(
    version: String = "1.0",
    id: String = TEST_PLUGIN,
    apiVersion: Int = 1,
) = """
    {
      "id": "$id",
      "name": "Test",
      "version": "$version",
      "apiVersion": $apiVersion,
      "main": "testplugin.TestPlugin",
      "description": "For tests",
      "futureField": true,
      "settings": [
        { "key": "greeting", "title": "Greeting", "default": "hello" },
        { "key": "token", "title": "Token", "type": "secret" },
        { "key": "count", "title": "Count", "type": "number" }
      ]
    }
    """

/** Writes a plugin with the classes of the package `testplugin`. */
internal fun Path.writePlugin(manifest: String? = testManifest()) {
    createParentDirectories()
    val classes = TestPlugin::class.java.protectionDomain.codeSource.location
        .toURI()
        .toPath()
    JarOutputStream(outputStream()).use { jar ->
        if (manifest != null) {
            jar.putNextEntry(ZipEntry(MANIFEST_PATH))
            jar.write(manifest.encodeToByteArray())
        }
        classes.resolve("testplugin").walk().filter { it.isRegularFile() }.forEach { file ->
            jar.putNextEntry(ZipEntry(file.relativeTo(classes).joinToString("/")))
            jar.write(file.readBytes())
        }
    }
}
