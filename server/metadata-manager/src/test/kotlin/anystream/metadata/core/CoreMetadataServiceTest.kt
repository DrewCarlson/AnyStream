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
) : MetadataProvider {

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        WorkerOutcome.Success(matches)

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> =
        record?.let { WorkerOutcome.Success(it) }
            ?: WorkerOutcome.Failure.ProviderFailure(providerId = id.value)

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> =
        WorkerOutcome.Failure.IoFailure()
}

class CoreMetadataServiceTest :
    FunSpec({
        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db) })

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
            val mutation = outcome.shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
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
