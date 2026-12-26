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
package anystream.ui.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import anystream.models.MetadataId
import java.io.File
import java.io.FileNotFoundException

private val ID = Regex("[A-Za-z0-9_-]+")

/**
 * Pictures for the launcher, which can't load them from the server without the session of the user. Every app can read
 * them, but has to know the id of the title.
 */
class WatchNextArtwork : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val id = uri.lastPathSegment?.takeIf { mode == "r" && ID.matches(it) } ?: throw FileNotFoundException()
        return ParcelFileDescriptor.open(fileOf(checkNotNull(context), MetadataId(id)), ParcelFileDescriptor.MODE_READ_ONLY)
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
        private fun directory(context: Context) = File(context.cacheDir, "watch-next")

        private fun fileOf(
            context: Context,
            id: MetadataId,
        ) = File(directory(context), id.value)

        fun find(
            context: Context,
            id: MetadataId,
        ): Uri? = if (fileOf(context, id).exists()) "content://${context.packageName}.watchnext/${id.value}".toUri() else null

        fun store(
            context: Context,
            id: MetadataId,
            picture: ByteArray,
        ) {
            val file = fileOf(context, id)
            file.parentFile?.mkdirs()
            // The launcher never reads a part of it.
            val incomplete = File(file.path + ".tmp")
            incomplete.writeBytes(picture)
            incomplete.renameTo(file)
        }

        fun retain(
            context: Context,
            ids: Set<MetadataId>,
        ) {
            directory(context)
                .listFiles()
                .orEmpty()
                .filter { MetadataId(it.name) !in ids }
                .forEach(File::delete)
        }
    }
}
