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

import anystream.data.MetadataDbQueries
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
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
            statesDao.findWithShowByUserId(user).shouldBeEmpty()
            statesDao.findByUserIdAndMetadataId(user, gone) shouldBe null
            statesDao.all().size shouldBe 1
            val movies = library.libraryId(MediaKind.MOVIE)
            mediaLinkDao.findMissing(movies).size shouldBe 2
            mediaLinkDao.findMissing(library.libraryId(MediaKind.TV)).size shouldBe 1

            fun ids(view: String) = db.fetchCount(DSL.table(view))
            ids("recent_additions") shouldBe 2
            db.fetchValue("SELECT SUM(is_available) FROM tv_episode_availability") shouldBe 1
            db.fetchValue("SELECT SUM(total_count) FROM library_root_summary") shouldBe 2
        }

        test("durations are read with and without quotes") {
            val settings = SettingsDao(db)

            suspend fun read(value: String): String {
                db.execute("UPDATE setting SET value = ? WHERE key = 'libraries.scan_interval'", value)
                return settings.getDuration("libraries.scan_interval", kotlin.time.Duration.INFINITE).toString()
            }
            read("\"24h\"") shouldBe "1d"
            read("90m") shouldBe "1h 30m"
            read("0") shouldBe "0s"
            read("\"often\"") shouldBe "Infinity"
        }
    })
