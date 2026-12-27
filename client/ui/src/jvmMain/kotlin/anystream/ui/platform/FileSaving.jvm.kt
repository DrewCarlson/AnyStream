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
package anystream.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Composable
internal actual fun rememberFileSaving(): FileSaving? =
    remember {
        FileSaving { name, write ->
            val target = withContext(Dispatchers.IO) { choosePlace(name) } ?: return@FileSaving false
            withContext(Dispatchers.IO) { writeFile(target, write) }
            true
        }
    }

private fun choosePlace(name: String): File? {
    val dialog = FileDialog(null as Frame?, "Save", FileDialog.SAVE)
    dialog.file = name
    // Goes on when a place was chosen.
    dialog.isVisible = true
    return dialog.files.firstOrNull()
}

/** The file that is replaced stays until the new one is complete. */
internal suspend fun writeFile(
    target: File,
    write: suspend (onPart: suspend (ByteArray) -> Unit) -> Unit,
) {
    val part = File.createTempFile(target.name.padEnd(3, '_'), ".part", target.absoluteFile.parentFile)
    try {
        part.outputStream().use { file -> write { bytes -> runInterruptible(Dispatchers.IO) { file.write(bytes) } } }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } finally {
        part.delete()
    }
}
