/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.tables.references.MEDIA_LINK
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Clock

class V53MigrationTest :
    FunSpec({
        val db by bindTestDatabase()

        test("audio files that an older version didn't support are read again") {
            val libraryDao = LibraryDao(db)
            libraryDao.insertDefaultLibraries()
            val libraries = libraryDao.fetchLibraries().associate { it.mediaKind to it.id }
            val now = Clock.System.now()

            suspend fun addFile(
                id: String,
                kind: MediaKind,
                descriptor: Descriptor = Descriptor.AUDIO,
                metadataId: MetadataId? = null,
            ) {
                val directory = libraryDao.insertDirectory(null, libraries.getValue(kind), "/$id")
                MediaLinkDao(db).insertLink(
                    MediaLink(
                        id = MediaLinkId(id),
                        metadataId = metadataId,
                        directoryId = directory.id,
                        createdAt = now,
                        updatedAt = now,
                        mediaKind = kind,
                        type = MediaLinkType.LOCAL,
                        filePath = "/$id/file",
                        descriptor = descriptor,
                    ),
                )
            }
            addFile("music", MediaKind.MUSIC)
            addFile("audiobook", MediaKind.AUDIOBOOK)
            addFile("cover", MediaKind.MUSIC, Descriptor.IMAGE)
            addFile("movie", MediaKind.MOVIE, Descriptor.VIDEO)
            addFile("known", MediaKind.MUSIC, metadataId = TestLibrary(db).addMovie("title", hasFile = false))
            db.execute("UPDATE media_link SET lifecycle_state = 'FAILED'")

            val migration = checkNotNull(V53MigrationTest::class.java.getResource("/db/migration/V53__Read_audio_files.sql"))
            db.execute(migration.readText())

            db
                .select(MEDIA_LINK.ID, MEDIA_LINK.LIFECYCLE_STATE)
                .from(MEDIA_LINK)
                .fetch()
                .filter { (_, state) -> state == "NEW" }
                .map { (id) -> id?.value }
                .toSet() shouldBe setOf("music", "audiobook")
        }
    })
