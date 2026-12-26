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
package anystream.ui.browse

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import anystream.models.MetadataId
import anystream.ui.downloads.AppGraphOwner
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import kotlin.time.Duration.Companion.seconds

private const val COVER_WIDTH = 320
private val LOADING_TIMEOUT = 10.seconds
private val ID = Regex("[A-Za-z0-9_-]+")

/**
 * Covers for cars, which can't load them from the server without the session of the user. Every app can read them, but
 * has to know the id of the title, and only gets what the current user may see.
 */
class AudioCovers : ContentProvider() {
    override fun onCreate(): Boolean = true

    /** Doesn't run on the main thread, as others ask for it. */
    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val id = uri.lastPathSegment?.takeIf { mode == "r" && ID.matches(it) } ?: throw FileNotFoundException()
        val context = checkNotNull(context)
        val appGraph = (context.applicationContext as AppGraphOwner).appGraph
        val client = appGraph.client
        val userId = client.user
            .authedUser()
            ?.id
            ?.value
            ?.takeIf(ID::matches) ?: throw FileNotFoundException()
        appGraph.downloads
            ?.findArtworkUrl("poster", MetadataId(id))
            ?.let { File(URI(it)) }
            ?.takeIf(File::exists)
            ?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        val covers = File(context.cacheDir, "audio-covers")
        val file = File(File(covers, userId), id)
        if (!file.exists()) {
            covers
                .listFiles()
                .orEmpty()
                .filter { it.name != userId }
                .forEach(File::deleteRecursively)
            val picture = try {
                runBlocking { withTimeout(LOADING_TIMEOUT) { client.images.load("poster", MetadataId(id), COVER_WIDTH) } }
            } catch (_: Exception) {
                throw FileNotFoundException()
            }
            store(file, picture)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** Several can load the same one, and nobody may see a part of it. */
    private fun store(
        file: File,
        picture: ByteArray,
    ) {
        val directory = checkNotNull(file.parentFile)
        directory.mkdirs()
        val incomplete = File.createTempFile("cover", null, directory)
        incomplete.writeBytes(picture)
        incomplete.renameTo(file)
    }

    override fun getType(uri: Uri): String = "image/jpeg"

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ) = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ) = null

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ) = 0

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
    ) = 0

    internal companion object {
        fun uriOf(
            context: Context,
            id: MetadataId,
        ): Uri = "content://${context.packageName}.covers/${id.value}".toUri()
    }
}
