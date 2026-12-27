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

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import anystream.ui.util.isTelevision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal actual fun rememberFileSaving(): FileSaving? {
    val context = LocalContext.current.applicationContext
    if (isTelevision()) return null
    val choice = remember { PlaceChoice() }
    val launcher = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { choice.onChosen(it) }
    return remember(context, launcher) {
        FileSaving { name, write ->
            val place = choice.wait(launcher, name) ?: return@FileSaving false
            context.write(place, write)
            true
        }
    }
}

private class PlaceChoice {
    private var waiting: CompletableDeferred<Uri?>? = null

    suspend fun wait(
        launcher: ActivityResultLauncher<String>,
        name: String,
    ): Uri? {
        val next = CompletableDeferred<Uri?>()
        waiting?.complete(null)
        waiting = next
        launcher.launch(name)
        return next.await()
    }

    fun onChosen(place: Uri?) {
        waiting?.complete(place)
        waiting = null
    }
}

private suspend fun Context.write(
    place: Uri,
    write: suspend (onPart: suspend (ByteArray) -> Unit) -> Unit,
) {
    var isComplete = false
    try {
        withContext(Dispatchers.IO) {
            val file = contentResolver.openOutputStream(place, "wt") ?: throw IOException("The file can't be written")
            file.use { output -> write { bytes -> withContext(Dispatchers.IO) { output.write(bytes) } } }
        }
        isComplete = true
    } finally {
        if (!isComplete) {
            // The system has already created it.
            withContext(NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(contentResolver, place) } }
        }
    }
}
