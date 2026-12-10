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
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.RemoteId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
import kotlin.time.Duration.Companion.minutes

private class StubProvider(
    override val id: ProviderId = ProviderId("stub"),
    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE),
    private val record: ProviderRecord? = null,
    private val matches: List<ProviderMatch> = emptyList(),
    private val searchFailure: WorkerOutcome.Failure? = null,
) : MetadataProvider {
    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = searchFailure ?: WorkerOutcome.Success(matches)

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        record?.let { WorkerOutcome.Success(it) }
            ?: WorkerOutcome.Failure.ProviderFailure(providerId = id.value)

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = WorkerOutcome.Failure.IoFailure()
}

class CoreMetadataServiceTest :
    FunSpec({
        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })

        test("empty searches and provider failures remain distinct") {
            val query = ProviderQuery(MediaKind.MOVIE, text = "Unknown title")
            CoreMetadataService(ProviderChain(setOf(StubProvider())), writer)
                .search(query) shouldBe WorkerOutcome.Success(emptyList())
            val failure = WorkerOutcome.Failure.ProviderFailure("stub")
            CoreMetadataService(ProviderChain(setOf(StubProvider(searchFailure = failure))), writer)
                .search(query) shouldBe failure
        }

        test("users see the matches of all providers, the server only asks others when nothing is known") {
            fun match(id: String) = ProviderMatch(ProviderId("stub"), RemoteId.parseOrThrow("stub:movie:$id"), MediaKind.MOVIE, id)

            suspend fun search(
                builtIn: StubProvider,
                firstResultOnly: Boolean,
            ) = CoreMetadataService(
                ProviderChain(setOf(builtIn), { listOf(StubProvider(matches = listOf(match("c")))) }),
                writer,
            ).search(ProviderQuery(MediaKind.MOVIE, text = "Title", firstResultOnly = firstResultOnly))

            val knowing = StubProvider(matches = listOf(match("a"), match("b")))
            search(knowing, false) shouldBe WorkerOutcome.Success(listOf(match("a"), match("c"), match("b")))
            search(knowing, true) shouldBe WorkerOutcome.Success(listOf(match("a"), match("b")))
            search(StubProvider(), true) shouldBe WorkerOutcome.Success(listOf(match("c")))

            val failure = WorkerOutcome.Failure.ProviderFailure("stub")
            search(StubProvider(searchFailure = failure), false) shouldBe WorkerOutcome.Success(listOf(match("c")))
            // It could know the title.
            search(StubProvider(searchFailure = failure), true) shouldBe failure
        }

        test("import resolves provider, calls fetch, and persists via writer") {
            val remoteId = RemoteId.parseOrThrow("stub:MOVIE:42")
            val movie = ProviderRecord.Movie(
                remoteId = remoteId,
                title = "Stubbed Movie",
                tmdbId = 42,
                runtime = 90.minutes,
            )
            val provider = StubProvider(record = movie)
            val service = CoreMetadataService(ProviderChain(setOf(provider)), writer)

            val outcome = service.import(remoteId)
            val mutation = outcome
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
                .shouldBeInstanceOf<MetadataMutation.Movie>()
            mutation.revision shouldBe 1
            // metadata.id is opaque; the RemoteId form is in metadata.remote_id.
            mutation.metadataId.value.contains(':') shouldBe false

            val title = db
                .select(METADATA.TITLE)
                .from(METADATA)
                .where(METADATA.ID.eq(mutation.metadataId))
                .fetchAsync()
                .await()
                .first()
                .value1()
            title shouldBe "Stubbed Movie"
        }

        test("import rejects remoteIds for unknown providers") {
            val provider = StubProvider()
            val service = CoreMetadataService(ProviderChain(setOf(provider)), writer)

            val outcome = service.import(RemoteId.parseOrThrow("other:MOVIE:1"))
            outcome.shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }

        test("search returns merged matches under FirstResponderWins for the only configured provider") {
            val match = ProviderMatch(
                providerId = ProviderId("stub"),
                remoteId = RemoteId.parseOrThrow("stub:MOVIE:1"),
                mediaKind = MediaKind.MOVIE,
                title = "x",
            )
            val provider = StubProvider(matches = listOf(match))
            val service = CoreMetadataService(
                ProviderChain(setOf(provider)),
                writer,
            )
            val outcome = service.search(ProviderQuery(MediaKind.MOVIE, text = "x"))
            val results = outcome.shouldBeInstanceOf<WorkerOutcome.Success<List<ProviderMatch>>>().value
            results shouldBe listOf(match)
        }
    })
