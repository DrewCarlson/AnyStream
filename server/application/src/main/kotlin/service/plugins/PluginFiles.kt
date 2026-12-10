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

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.outputStream

/** A file in the plugins folder. */
internal class PluginFile(
    val name: String,
    private val hash: String,
    /** What is loaded, so the file itself can be replaced at any time. */
    val copy: Path,
    /** Null when it can't be read, for the reason in [problem]. */
    val manifest: PluginManifest?,
    val problem: String?,
) {
    fun isSameAs(
        name: String,
        hash: String,
    ): Boolean = this.name == name && this.hash == hash && copy.exists()
}

/** Reads the plugins that administrators have put into the [folder]. */
internal class PluginFiles(
    val folder: Path,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private var copies: Path? = null

    /** Files that are still the same stay the same objects as those in [known]. */
    fun find(known: List<PluginFile>): List<PluginFile> {
        folder.createDirectories()
        val target = copies?.takeIf { it.exists() } ?: createTempDirectory("anystream-plugins-").also { copies = it }
        return folder
            .listDirectoryEntries("*.jar")
            .filter { it.isRegularFile() }
            .sortedBy { it.name }
            .mapNotNull { file ->
                try {
                    read(file, target, known)
                } catch (_: NoSuchFileException) {
                    // It was just deleted.
                    null
                } catch (e: IOException) {
                    logger.warn("The plugin {} can't be read", file, e)
                    PluginFile(file.name, hash = "", copy = file, manifest = null, problem = "The file can't be read: $e")
                }
            }
    }

    private fun read(
        file: Path,
        target: Path,
        known: List<PluginFile>,
    ): PluginFile {
        val copy = createTempFile(target, suffix = ".jar")
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { input -> copy.outputStream().use { input.copyTo(it) } }
        val hash = digest.digest().toHexString()
        known.firstOrNull { it.isSameAs(file.name, hash) }?.let {
            copy.deleteIfExists()
            return it
        }
        return try {
            val manifest = readManifest(copy)
            PluginFile(file.name, hash, copy, manifest, manifest.findProblem())
        } catch (e: InvalidPluginException) {
            PluginFile(file.name, hash, copy, manifest = null, problem = e.message)
        }
    }

    fun deleteCopies() {
        copies?.deleteRecursively()
        copies = null
    }
}
