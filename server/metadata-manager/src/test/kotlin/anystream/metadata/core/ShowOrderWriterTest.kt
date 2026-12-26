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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.FILE_PROVIDER
import anystream.db.MetadataDao
import anystream.db.ShowOrder
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.isFromFile
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.api.EpisodeOrderSource
import anystream.models.api.MediaField
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

private val SHOW_ID = RemoteId.parseOrThrow("wire:tv:1")
private val SOURCES = listOf(EpisodeOrderSource("tvdb", "Thanks", "https://tvdb.test"))

/** A show with the seasons of each order, as lists of the default numbers of their episodes. */
private class OrderProvider : MetadataProvider {
    override val id = ProviderId("wire")
    override val mediaKinds = setOf(MediaKind.TV)
    var default = listOf(1 to listOf("1-1", "1-2", "1-3"), 2 to listOf("2-1", "2-2"))
    var dvd: List<Pair<Int, List<String>>>? = listOf(1 to listOf("1-2", "1-1"), 2 to listOf("1-3", "2-2"), 3 to listOf("2-1"))
    var duringFetch: (suspend () -> Unit)? = null

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = WorkerOutcome.Success(emptyList())

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = WorkerOutcome.Success(arrange(default, order = null))

    override suspend fun fetchInOrder(
        showId: RemoteId,
        order: String,
        isCurrent: Boolean,
    ): WorkerOutcome<ProviderRecord> {
        duringFetch?.also { duringFetch = null }?.invoke()
        return dvd?.let { WorkerOutcome.Success(arrange(it, order)) } ?: fetch(showId)
    }

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()

    private fun arrange(
        seasons: List<Pair<Int, List<String>>>,
        order: String?,
    ) = ProviderRecord.TvShow(
        remoteId = SHOW_ID,
        title = "Show",
        seasons = seasons.map { (season, episodes) ->
            ProviderRecord.TvSeason(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-$season"),
                showRemoteId = SHOW_ID,
                seasonNumber = season,
                title = "${order ?: "Default"} $season",
                episodes = episodes.mapIndexed { index, number ->
                    ProviderRecord.TvEpisode(
                        remoteId = RemoteId.parseOrThrow("wire:tv:1-$number"),
                        showRemoteId = SHOW_ID,
                        seasonNumber = season,
                        episodeNumber = index + 1,
                        title = "Episode of $number",
                    )
                },
            )
        },
        order = order,
        orderSources = if (order == null) emptyList() else SOURCES,
    )
}

class ShowOrderWriterTest :
    FunSpec({
        val db by bindTestDatabase()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val orderDao by bindForTest({ ShowOrderDao(db) })
        val provider by bindForTest({ OrderProvider() })
        val service by bindForTest({
            CoreMetadataService(ProviderChain(setOf(provider)), MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
        })

        suspend fun import(remoteId: RemoteId = SHOW_ID): MetadataId =
            service
                .import(remoteId)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value.metadataId

        suspend fun episodes(showId: MetadataId): List<Metadata> = metadataDao.findAllByRootIdAndType(showId, MediaType.TV_EPISODE)

        /** Where each episode is, by its default number. */
        suspend fun numbers(showId: MetadataId): Map<String, String> =
            episodes(showId).associate { it.remoteId!!.removePrefix("wire:tv:1-") to "${it.parentIndex}x${it.index}" }

        suspend fun seasons(showId: MetadataId): Map<Int?, Metadata> =
            metadataDao.findAllByParentIdAndType(showId, MediaType.TV_SEASON).associateBy { it.index }

        suspend fun choose(
            showId: MetadataId,
            order: String?,
        ) = orderDao.save(showId, orderDao.find(showId).copy(display = order, isChosen = true))

        test("episodes move to another order and back with their ids, watched states and edits") {
            val show = import()
            orderDao.find(show) shouldBe ShowOrder()
            val before = episodes(show).associate { it.remoteId to it.id }
            val first = before.getValue("wire:tv:1-1-1")
            val moved = before.getValue("wire:tv:1-2-1")
            val user = TestLibrary(db).addUser("ann")
            val watched = WatchedMediaDao(db)
            watched.setWatched(user, listOf(moved), isWatched = true)
            val editor = MetadataEditor(db, MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
            editor.edit(metadataDao.find(first)!!, mapOf(MediaField.TITLE to "Mine")) shouldBe EditResult.Changed

            choose(show, "dvd")
            import() shouldBe show
            numbers(show) shouldBe mapOf("1-2" to "1x1", "1-1" to "1x2", "1-3" to "2x1", "2-2" to "2x2", "2-1" to "3x1")
            episodes(show).associate { it.remoteId to it.id } shouldBe before
            seasons(show).run {
                keys shouldBe setOf(1, 2, 3)
                values.map { it.title } shouldBe listOf("dvd 1", "dvd 2", "dvd 3")
                episodes(show).forEach { it.parentId shouldBe getValue(it.parentIndex).id }
            }
            metadataDao.find(first)?.title shouldBe "Mine"
            watched.findWatchedAt(user, before.values.toList()).keys shouldBe setOf(moved)
            orderDao.find(show).applied shouldBe "dvd"
            orderDao.findSources(show) shouldBe SOURCES

            choose(show, null)
            import()
            numbers(show).forEach { (default, shown) -> shown shouldBe default.replace('-', 'x') }
            episodes(show).associate { it.remoteId to it.id } shouldBe before
            // The third season is empty now.
            seasons(show).keys shouldBe setOf(1, 2)
            metadataDao.find(first)?.title shouldBe "Mine"
            orderDao.find(show).applied.shouldBeNull()
            orderDao.findSources(show).shouldBeEmpty()
        }

        test("each order keeps its own seasons with their edits") {
            val show = import()
            val editor = MetadataEditor(db, MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
            val default = seasons(show)
            editor.edit(default.getValue(2), mapOf(MediaField.TITLE to "Mine")) shouldBe EditResult.Changed
            choose(show, "dvd")
            import()
            val dvd = seasons(show)
            dvd.values.map { it.title } shouldBe listOf("dvd 1", "dvd 2", "dvd 3")
            dvd.values.none { season -> season.id in default.values.map { it.id } } shouldBe true
            editor.edit(dvd.getValue(3), mapOf(MediaField.TITLE to "Last")) shouldBe EditResult.Changed

            choose(show, null)
            import()
            seasons(show).run {
                mapValues { it.value.id } shouldBe default.mapValues { it.value.id }
                values.map { it.title } shouldBe listOf("Default 1", "Mine")
            }
            episodes(show).forEach { it.parentId shouldBe default.getValue(it.parentIndex).id }
            choose(show, "dvd")
            import()
            seasons(show).values.map { it.title } shouldBe listOf("dvd 1", "dvd 2", "Last")
            seasons(show).mapValues { it.value.id } shouldBe dvd.mapValues { it.value.id }
        }

        test("a season with an episode of a file stays when the next order doesn't have it") {
            val show = import()
            choose(show, "dvd")
            import()
            val own = metadataDao.findOrAddEpisodeOfFile(metadataDao.find(show)!!, season = 3, number = 7, title = "Own")
            choose(show, null)
            import()
            seasons(show).getValue(3).id shouldBe own.parentId
            choose(show, "dvd")
            import()
            seasons(show).getValue(3).run {
                id shouldBe own.parentId
                remoteId shouldBe "wire:tv:1-3"
            }
            seasons(show).keys shouldBe setOf(1, 2, 3)
        }

        test("episodes stay where they are while the provider doesn't have the order") {
            val show = import()
            choose(show, "dvd")
            import()
            val before = numbers(show)
            provider.dvd = null
            provider.default = listOf(0 to listOf("0-1"), 1 to listOf("1-1", "1-2", "1-3"), 2 to listOf("2-1", "2-2", "2-3"))
            import()
            // The new one follows the one before it.
            numbers(show) shouldBe before + mapOf("0-1" to "0x1", "2-3" to "2x3")
            seasons(show).run {
                keys shouldBe setOf(0, 1, 2, 3)
                getValue(3).title shouldBe "dvd 3"
                getValue(1).title shouldBe "dvd 1"
                getValue(0).title shouldBe "Default 0"
            }
            orderDao.find(show).applied shouldBe "dvd"
            orderDao.findSources(show) shouldBe SOURCES
        }

        test("a refresh of a season keeps the order too") {
            val show = import()
            choose(show, "dvd")
            import()
            provider.dvd = listOf(1 to listOf("1-2", "1-1"), 2 to listOf("1-3", "2-2"), 3 to listOf("2-1", "2-3"))
            import(RemoteId.parseOrThrow("wire:tv:1-2"))
            numbers(show)["2-3"] shouldBe "3x2"
            seasons(show).getValue(2).title shouldBe "dvd 2"
        }

        test("an order that was never there leaves the default one") {
            val show = import()
            val before = numbers(show)
            provider.dvd = null
            choose(show, "dvd")
            import()
            numbers(show) shouldBe before
            orderDao.find(show).applied.shouldBeNull()
        }

        test("an order that is chosen during a refresh is applied by it") {
            val show = import()
            choose(show, "dvd")
            provider.duringFetch = { choose(show, null) }
            import()
            numbers(show)["2-1"] shouldBe "2x1"
            orderDao.find(show).applied.shouldBeNull()
        }

        test("a season of files gets the episodes that are moved to it") {
            val show = import()
            val own = metadataDao.findOrAddEpisodeOfFile(metadataDao.find(show)!!, season = 3, number = 7, title = "Own")
            choose(show, "dvd")
            import()
            val season = seasons(show).getValue(3)
            season.id shouldBe own.parentId
            season.remoteId shouldBe "wire:tv:1-3"
            metadataDao.findAllByParentIdAndType(season.id, MediaType.TV_EPISODE).shouldHaveSize(2)
            metadataDao
                .find(own.id)
                .shouldNotBeNull()
                .isFromFile shouldBe true
            seasons(show).values.none { it.providerId == FILE_PROVIDER } shouldBe true
        }
    })
