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
package anystream.service.stream

import anystream.data.UserMediaStateQueries
import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk

class WatchedStateServiceTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })

        test("players that are open for an audiobook hear about its marks") {
            val user = library.addUser("user")
            val book = library.addAudiobook("book")
            val metadataDao = MetadataDao(db)
            val mediaLinkDao = MediaLinkDao(db)
            val watchedMediaDao = WatchedMediaDao(db)
            val audiobookDao = AudiobookDao(db, TagsDao(db), mediaLinkDao)
            val changes = mutableListOf<Boolean>()
            val streamService = mockk<StreamService> {
                coEvery { changeWatched(user, listOf(book), any(), any()) } coAnswers {
                    changes += thirdArg<Boolean>()
                    arg<suspend () -> Unit>(3)()
                }
            }
            val service = WatchedStateService(
                streamService,
                UserMediaStateQueries(db, metadataDao, PlaybackStatesDao(db), watchedMediaDao),
                watchedMediaDao,
                BookDao(db, metadataDao, TagsDao(db), mediaLinkDao),
                audiobookDao,
            )

            suspend fun isFinished() =
                audiobookDao
                    .findByIds(listOf(book), ContentAccess.All, user)
                    .single()
                    .progress
                    ?.isFinished
            service.setWatched(user, book, ContentAccess.All, isWatched = true) shouldBe true
            isFinished() shouldBe true
            service.setWatched(user, book, ContentAccess.All, isWatched = false) shouldBe true
            isFinished() shouldBe null
            changes shouldBe listOf(true, false)
        }
    })
