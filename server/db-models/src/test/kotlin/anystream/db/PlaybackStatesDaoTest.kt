/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import anystream.models.*
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.equals.shouldBeEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PlaybackStatesDaoTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val userDao by bindForTest({ UserDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val playbackStatesDao by bindForTest({ PlaybackStatesDao(db) })

        test("insert playbackState") {
            libraryDao.insertDefaultLibraries()
            val library = libraryDao
                .all()
                .firstOrNull { it.mediaKind == MediaKind.MOVIE }
                .shouldNotBeNull()
            val directory = libraryDao.insertDirectory(
                parentId = null,
                libraryId = library.id,
                path = "/dir",
            )
            val metadata = Metadata(
                id = MetadataId("metadata"),
                mediaType = MediaType.MOVIE,
                mediaKind = MediaKind.MOVIE,
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
            )
            val mediaLink = MediaLink(
                id = MediaLinkId("media-link"),
                updatedAt = Clock.System.now(),
                createdAt = Clock.System.now(),
                type = MediaLinkType.LOCAL,
                descriptor = Descriptor.VIDEO,
                directoryId = directory.id,
                mediaKind = MediaKind.MOVIE,
                metadataId = metadata.id,
            )
            val user = User(
                id = UserId("user"),
                displayName = "User",
                passwordHash = "passwordHash",
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                username = "user",
                authSource = AuthSource.INTERNAL,
                disabled = false,
                permissionsManaged = false,
                loginVersion = 0,
            )

            metadataDao
                .insertMetadata(metadata)
                .shouldBe(metadata.id)
            mediaLinkDao
                .insertLink(mediaLink)
                .shouldBeTrue()
            userDao
                .insertUser(user, emptySet())
                .shouldNotBeNull()
                .shouldBeEqual(user)

            val playbackState = PlaybackState(
                id = PlaybackStateId("playback-state"),
                mediaLinkId = MediaLinkId("media-link"),
                metadataId = MetadataId("metadata"),
                position = Duration.ZERO,
                runtime = 100.seconds,
                createdAt = Clock.System.now(),
                updatedAt = Clock.System.now(),
                userId = UserId("user"),
            )

            playbackStatesDao.insert(playbackState).shouldBeTrue()

            playbackStatesDao
                .fetchById(playbackState.id)
                .shouldNotBeNull()
                .shouldBe(playbackState)

            playbackStatesDao
                .fetchByIds(listOf(playbackState.id))
                .shouldContainExactly(playbackState)
        }

        test("the latest position of a title is found") {
            val library = TestLibrary(db)
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            // As text, the first one would be the latest.
            val time = Instant.parse("2026-01-01T00:00:00Z")
            library.addPosition(user, movie, 20.minutes, time)
            library.addPosition(user, movie, 60.minutes, time + 500.milliseconds)
            library.addPosition(user, movie, 10.minutes, time - 1.days)
            playbackStatesDao.findByUserIdAndMetadataId(user, movie, ContentAccess.All).shouldNotBeNull().position shouldBe 60.minutes
        }

        test("fetch when empty") {
            playbackStatesDao.fetchById(PlaybackStateId("")).shouldBeNull()
            playbackStatesDao.fetchByIds(listOf(PlaybackStateId(""))).shouldBeEmpty()
        }
    })
