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
package anystream.db

import anystream.db.tables.references.USER_TRACK_PREFERENCES
import anystream.models.AudioTrack
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.SubtitleMode
import anystream.models.SubtitleTrack
import anystream.models.TrackPreferences
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import kotlin.time.Clock

class TrackPreferencesDaoTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val userDao: UserDao by bindForTest({ UserDao(db) })
        val dao: TrackPreferencesDao by bindForTest({ TrackPreferencesDao(db) })

        test("preferences are stored for each user") {
            val user = userDao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            dao.find(user.id) shouldBe TrackPreferences()

            dao.save(user.id, TrackPreferences(listOf("eng")))
            val preferences = TrackPreferences(listOf("deu", "eng"), listOf("eng"), SubtitleMode.ALWAYS, true)
            dao.save(user.id, preferences)
            dao.find(user.id) shouldBe preferences

            userDao.deleteUser(user.id)
            dao.find(user.id) shouldBe TrackPreferences()
        }

        test("the tracks of titles are stored for each user") {
            val users = List(2) { userDao.insertUser(createUserObject(it), emptySet()).shouldNotBeNull() }
            val now = Clock.System.now()
            val movie = MetadataDao(db).insertMetadata(
                Metadata(MetadataId("movie"), mediaType = MediaType.MOVIE, mediaKind = MediaKind.MOVIE, createdAt = now, updatedAt = now),
            )
            val tracks = TitleTracks(AudioTrack(1, "aac", language = "jpn"), SubtitleTrack("embedded-3", "ass", language = "eng"))
            dao.saveTitleTracks(users[0].id, movie, TitleTracks(hidesSubtitles = true))
            dao.saveTitleTracks(users[0].id, movie, tracks)
            dao.findTitleTracks(users[0].id, movie) shouldBe tracks
            dao.findTitleTracks(users[1].id, movie) shouldBe TitleTracks()
        }

        test("values of other versions fall back to the defaults") {
            val user = userDao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            db
                .insertInto(USER_TRACK_PREFERENCES)
                .set(USER_TRACK_PREFERENCES.USER_ID, user.id)
                .set(USER_TRACK_PREFERENCES.PREFERENCES, """{"subtitleMode":"KARAOKE"}""")
                .awaitFirstOrNull()
            dao.find(user.id) shouldBe TrackPreferences()
        }
    })
