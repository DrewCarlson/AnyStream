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

import anystream.models.ImportSourceId
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.Namesake
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.TitleAvailability
import anystream.models.WantedVersionId
import anystream.models.api.WantedKey
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.string.shouldNotContain
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.Query
import org.jooq.impl.DSL
import java.util.concurrent.CopyOnWriteArrayList

/** Libraries have thousands of movies in several versions, and most of these queries run all the time. */
class WantedQueriesTest :
    FunSpec({
        val db by bindTestDatabase()
        val queries = CopyOnWriteArrayList<Query>()
        val listener = object : ExecuteListener {
            override fun executeStart(ctx: ExecuteContext) {
                ctx.query()?.let(queries::add)
            }
        }
        val recorded by bindForTest({ DSL.using(db.configuration().derive(listener)) })
        val now = ACQUISITION_TIME

        test("wanted titles and stored releases are found with an index") {
            val items = WantedItemDao(recorded)
            val stored = StoredReleaseDao(recorded)
            val sources = ImportSourceDao(recorded)
            val movie = MetadataId("movie")
            items.findDue(now)
            items.findNextSearchTime()
            items.find(WantedVersionId("version"), movie)
            items.findAll(listOf(movie))
            stored.findAll()
            stored.findDue(now)
            sources.findManaged(ImportSourceId("source"))
            sources.handOver(ImportSourceId("source"), now, emptyList())
            sources.handBack(ImportSourceId("source"))
            TitleReleaseDateDao(recorded).findAll(listOf(movie))
            WantedTitleDao(recorded).findAll(listOf(movie))
            WantedTitleDao(recorded).setMonitored(listOf(WantedVersionId("version")), true, now)
            TitleReleaseDateDao(recorded).isAwaited(movie)
            TitleSearchDao(recorded).findInfos(listOf(movie))
            // Most of a change is only done when there is one.
            val library = TestLibrary(db)
            val version = createWantedVersion(library.addMovie("movie", hasFile = false), library.libraryId(MediaKind.MOVIE))
            WantedTitleDao(db).add(createWantedTitle(movie), version.copy(isMonitored = false))
            WantedTitleDao(recorded).changeAll(listOf(version.id), listOf(movie), true, TEST_PROFILE, TitleAvailability.CINEMA, now)
            items.keepFiles(listOf(version.id), movie)
            val file = library.addFile(movie)
            val release = MediaLinkReleaseRow(mediaLinkId = file, versionId = version.id, origin = ReleaseOrigin.FILE_NAME)
            items.bindFile(release)
            items.chooseFile(movie, release)
            items.findByVersions(listOf(version.id))
            items.updateAll(version.id) { it.copy(lastSearchAt = now) }
            stored.save(
                listOf(WantedKey(version.id, movie)),
                createReleaseSearch(ReleaseSearchId("search"), version).copy(purpose = StoredSearchPurpose.SUGGESTED),
                emptyList(),
            )
            items.findAllByStoredSearch(ReleaseSearchId("search"))
            WantedTitleDao(recorded).forgetRequests(listOf(WantedKey(version.id, movie)))
            stored.leave(listOf(WantedKey(version.id, movie)))
            WantedTitleDao(recorded).turnOn(movie, listOf(version.id), now) { _, item -> item }
            MonitoringChoiceDao(recorded).find(movie)
            MonitoringChoiceDao(recorded).change(movie, MonitoringChange(removedSeasons = setOf(1), removedEpisodes = setOf(movie)))
            ReleaseOrderDao(recorded).find(movie)
            items.findIncomplete(listOf(version.id))
            items.findNextAirDates(listOf(version.id), now)
            items.saveEpisodes(version.id, listOf(createWantedItem(version))) { it.copy(lastSearchAt = now) }
            items.bindFiles(listOf(release))
            WantedTitleDao(recorded).setNamesake(movie, Namesake.FOUND)
            WantedTitleDao(recorded).findChoices(listOf(movie))
            stored.save(
                listOf(WantedKey(version.id, movie)),
                createReleaseSearch(ReleaseSearchId("search"), version).copy(purpose = StoredSearchPurpose.SUGGESTED),
                emptyList(),
            )
            WantedTitleDao(recorded).decideAgain(listOf(WantedKey(version.id, movie)), now)

            val plans = queries.filter {
                it.sql.contains("wanted_") || it.sql.contains("monitored_") || it.sql.contains("release_order") ||
                    it.sql.contains("release_search") ||
                    it.sql.contains("title_")
            }
            plans.shouldNotBeEmpty()
            plans.forEach { query ->
                withClue(query.sql) {
                    db
                        .fetch("EXPLAIN QUERY PLAN " + db.renderInlined(query))
                        .getValues("detail", String::class.java)
                        .forEach { it shouldNotContain "SCAN" }
                }
            }
        }

        test("nothing has to be read completely when a row that others refer to is deleted") {
            val tables = db.fetch("SELECT name FROM sqlite_master WHERE type = 'table'").getValues("name", String::class.java)
            val new =
                setOf(
                    "monitored_season",
                    "monitored_episode",
                    "release_order",
                    "import_record",
                    "wanted_version",
                    "wanted_item",
                    "title_release_date",
                    "release_search",
                )
            val withoutIndex = tables.filter { it in new }.flatMap { table ->
                db
                    .fetch("PRAGMA foreign_key_list($table)")
                    .getValues("from", String::class.java)
                    .filter { column ->
                        db
                            .fetch("EXPLAIN QUERY PLAN SELECT 1 FROM $table WHERE $column = 'a'")
                            .getValues("detail", String::class.java)
                            .any { "SCAN" in it }
                    }.map { "$table.$it" }
            }
            // There are few profiles and folders, and they're hardly ever deleted.
            (withoutIndex - setOf("wanted_version.quality_profile_id", "wanted_version.directory_id")).shouldBeEmpty()
        }
    })
