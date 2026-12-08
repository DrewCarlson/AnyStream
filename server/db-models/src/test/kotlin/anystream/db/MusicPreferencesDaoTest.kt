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

import anystream.db.tables.references.USER_MUSIC_PREFERENCES
import anystream.models.LoudnessMode
import anystream.models.MusicPreferences
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlin.time.Duration.Companion.seconds

class MusicPreferencesDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val userDao by bindForTest({ UserDao(db) })
        val dao by bindForTest({ MusicPreferencesDao(db) })

        test("preferences are stored for each user") {
            val user = userDao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            dao.find(user.id) shouldBe MusicPreferences()
            dao.save(user.id, MusicPreferences(LoudnessMode.OFF))
            val preferences = MusicPreferences(LoudnessMode.ALBUM, crossfade = 4.seconds)
            dao.save(user.id, preferences)
            dao.find(user.id) shouldBe preferences

            userDao.deleteUser(user.id)
            dao.find(user.id) shouldBe MusicPreferences()
        }

        test("values of other versions fall back to the defaults") {
            val user = userDao.insertUser(createUserObject(), emptySet()).shouldNotBeNull()
            db
                .insertInto(USER_MUSIC_PREFERENCES)
                .set(USER_MUSIC_PREFERENCES.USER_ID, user.id)
                .set(USER_MUSIC_PREFERENCES.PREFERENCES, """{"loudness":"LOUDEST"}""")
                .awaitFirstOrNull()
            dao.find(user.id) shouldBe MusicPreferences()
        }
    })
