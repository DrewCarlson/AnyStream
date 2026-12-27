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

import anystream.data.UserMediaStateQueries
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.settings.ServerSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.future.await
import org.jooq.impl.DSL

class MissingFilesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val statesDao by bindForTest({ PlaybackStatesDao(db) })

        test("titles without an existing file are not shown, their positions are kept") {
            val user = library.addUser("user")
            val gone = library.addMovie("gone")
            val partly = library.addMovie("partly")
            library.addFile(partly)
            val show = library.addShow("show", mapOf(1 to 2))
            val links = mediaLinkDao.all().groupBy { it.metadataId }
            library.addPosition(user, gone)
            val paths = listOf(
                links.getValue(gone).single(),
                links.getValue(partly).first(),
                links.values.flatten().first {
                    it.rootMetadataId ==
                        show
                },
            ).map { it.filePath!! }

            mediaLinkDao.markMissing(paths, 1).size shouldBe 3
            mediaLinkDao.markMissing(paths, 2).shouldBeEmpty()

            mediaLinkDao.findMissing().map { it.missingSince }.toSet() shouldBe setOf(1L)
            mediaLinkDao.all().size shouldBe 2
            statesDao.findWithShowByUserId(user, ContentAccess.All).shouldBeEmpty()
            statesDao.findByUserIdAndMetadataId(user, gone, ContentAccess.All) shouldBe null
            statesDao.all().size shouldBe 1
            val movies = library.libraryId(MediaKind.MOVIE)
            mediaLinkDao.findMissing(movies).size shouldBe 2
            mediaLinkDao.findMissing(library.libraryId(MediaKind.TV)).size shouldBe 1

            fun ids(view: String) = db.fetchCount(DSL.table(view))
            ids("recent_additions") shouldBe 2
            db.fetchValue("SELECT SUM(is_available) FROM tv_episode_availability") shouldBe 1
            db.fetchValue("SELECT SUM(total_count) FROM library_root_summary") shouldBe 2
        }

        test("a missing file with several episodes is hidden for each of them") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, episode -> episode == 1 })
            val (first, second, third) = (1..3).map { MetadataId("show-s1e$it") }
            val file = library.addFile(listOf(second, third), show)
            library.addPosition(user, second)
            val watchedDao = WatchedMediaDao(db)
            val states = UserMediaStateQueries(db, metadataDao, statesDao, watchedDao)

            suspend fun unwatched() =
                states.findStates(user, access = ContentAccess.All, shows = listOf(show)).getValue(show).unwatchedCount

            suspend fun playable() = db.fetchAsync(playableIds(ContentAccess.All)).await().map { it.value1() }

            fun available() = db.fetchValue("SELECT SUM(is_available) FROM tv_episode_availability")

            unwatched() shouldBe 3
            playable() shouldContainExactlyInAnyOrder listOf(first, second, third)
            available() shouldBe 3
            statesDao.findByUserIdAndMetadataId(user, third, ContentAccess.All)?.mediaLinkId shouldBe file

            mediaLinkDao.markMissing(listOf(mediaLinkDao.findById(file)!!.filePath!!), 1)

            mediaLinkDao.findByMetadataIds(listOf(second, third), ContentAccess.All).shouldBeEmpty()
            statesDao.findByUserIdAndMetadataIds(user, listOf(second, third), ContentAccess.All).shouldBeEmpty()
            unwatched() shouldBe 1
            playable() shouldBe listOf(first)
            available() shouldBe 1

            // It returns with all of its episodes.
            mediaLinkDao.clearMissing(listOf(file))
            mediaLinkDao.findByMetadataIds(listOf(second, third), ContentAccess.All).map { it.metadataId } shouldBe listOf(second, third)

            mediaLinkDao.markMissing(listOf(mediaLinkDao.findById(file)!!.filePath!!), 1)
            mediaLinkDao.deleteMissing(listOf(file)) shouldBe listOf(file)
            db.fetchCount(MEDIA_LINK_EPISODE) shouldBe 0
        }

        test("durations are read with and without quotes") {
            val settings = SettingsDao(db)

            suspend fun read(value: String): String {
                db.execute("UPDATE setting SET value = ? WHERE key = 'libraries.scan_interval'", value)
                return settings.get(ServerSettings.ScanInterval).toString()
            }
            read("\"24h\"") shouldBe "1d"
            read("90m") shouldBe "1h 30m"
            read("0") shouldBe "0s"
            read("\"often\"") shouldBe ServerSettings.ScanInterval.default.toString()
        }
    })
