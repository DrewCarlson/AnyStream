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
package anystream.library

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.jobs.DaoJobScopeResolver
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext

class LibraryBootstrapTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val jobDao by bindForTest({ InMemoryJobDao() })
        val fs by bindFileSystem()
        val bootstrap by bindForTest({
            val scopes = DaoJobScopeResolver(libraryDao, MediaLinkDao(db), MetadataDao(db), WantedTitleDao(db))
            LibraryBootstrap(libraryDao, LibraryCoordinator(CommandCoordinator(jobDao, NoOpPolicyResolver(), scopes), libraryDao))
        })

        suspend fun movieFolders(): List<String> {
            val library = libraryDao.all().single { it.mediaKind == MediaKind.MOVIE }
            return libraryDao.fetchLibraryRootDirectories(library.id).map { it.filePath }
        }

        test("folders configured after the first start are added once") {
            bootstrap.initializeLibraries(emptyMap())
            movieFolders() shouldBe emptyList()

            val configured = mapOf(MediaKind.MOVIE to listOf(fs.getPath("/media/Movies")))
            repeat(2) { bootstrap.initializeLibraries(configured) }
            movieFolders() shouldBe listOf("/media/Movies")
            jobDao.enqueued.size shouldBe 1
        }

        test("a folder that a user removed is not added again") {
            bootstrap.initializeLibraries(emptyMap())
            libraryDao.addRemovedFolder("/media/Movies/")
            val configured = listOf("/media/Movies", "/media/Movies 2").map { fs.getPath(it) }
            bootstrap.initializeLibraries(mapOf(MediaKind.MOVIE to configured))
            movieFolders() shouldBe listOf("/media/Movies 2")
        }

        test("folders that a library contains already are not added") {
            bootstrap.initializeLibraries(emptyMap())
            val library = libraryDao.all().single { it.mediaKind == MediaKind.MOVIE }
            libraryDao.insertDirectory(null, library.id, "/media/Movies/")

            val configured = listOf("/media/Movies", "/media/Movies/Kids", "/media/Movies 2").map { fs.getPath(it) }
            bootstrap.initializeLibraries(mapOf(MediaKind.MOVIE to configured))
            movieFolders().toSet() shouldBe setOf("/media/Movies/", "/media/Movies 2")
        }
    })
