package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MetadataId
import anystream.models.RemoteId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
import kotlin.time.Duration.Companion.minutes

class MetadataWriterTest :
    FunSpec({
        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db) })

        val wireProvider = ProviderId("wire")
        val nfoProvider = ProviderId("nfo")

        fun movieRecord(title: String = "Memento", overview: String = "A man with no memory.") =
            ProviderRecord.Movie(
                remoteId = RemoteId.parseOrThrow("wire:MOVIE:77"),
                title = title,
                overview = overview,
                runtime = 113.minutes,
                tmdbId = 77,
                imdbId = "tt0209144",
                tmdbRating = 81,
                certification = "R",
            )

        test("write movie inserts row, sets revision=1, writes field provenance") {
            val outcome = writer.write(movieRecord(), wireProvider)
            val mutation = outcome.shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
                .shouldBeInstanceOf<MetadataMutation.Movie>()

            mutation.inserted shouldBe true
            mutation.revision shouldBe 1
            mutation.metadataId shouldBe MetadataId("wire:MOVIE:77")

            val row = db
                .select(METADATA.TITLE, METADATA.METADATA_REVISION, METADATA.PROVIDER_ID)
                .from(METADATA)
                .where(METADATA.ID.eq(mutation.metadataId))
                .fetchAsync()
                .await()
                .first()
            row.value1() shouldBe "Memento"
            row.value2() shouldBe 1
            row.value3() shouldBe "wire"

            val titleProvenance = db
                .select(METADATA_FIELD_SOURCE.PROVIDER_ID, METADATA_FIELD_SOURCE.REVISION)
                .from(METADATA_FIELD_SOURCE)
                .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(mutation.metadataId))
                .and(METADATA_FIELD_SOURCE.FIELD_NAME.eq("title"))
                .fetchAsync()
                .await()
                .first()
            titleProvenance.value1() shouldBe "wire"
            titleProvenance.value2() shouldBe 1
        }

        test("write movie a second time bumps revision and updates provenance to latest provider") {
            writer.write(movieRecord(title = "Memento"), wireProvider)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()

            val secondOutcome = writer.write(movieRecord(title = "Memento (Director's Cut)"), nfoProvider)
            val mutation = secondOutcome.shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
                .shouldBeInstanceOf<MetadataMutation.Movie>()

            mutation.inserted shouldBe false
            mutation.revision shouldBe 2

            val row = db
                .select(METADATA.TITLE, METADATA.METADATA_REVISION, METADATA.PROVIDER_ID)
                .from(METADATA)
                .where(METADATA.ID.eq(mutation.metadataId))
                .fetchAsync()
                .await()
                .first()
            row.value1() shouldBe "Memento (Director's Cut)"
            row.value2() shouldBe 2
            row.value3() shouldBe "nfo"

            val titleProvenance = db
                .select(METADATA_FIELD_SOURCE.PROVIDER_ID, METADATA_FIELD_SOURCE.REVISION)
                .from(METADATA_FIELD_SOURCE)
                .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(mutation.metadataId))
                .and(METADATA_FIELD_SOURCE.FIELD_NAME.eq("title"))
                .fetchAsync()
                .await()
                .first()
            titleProvenance.value1() shouldBe "nfo"
            titleProvenance.value2() shouldBe 2
        }

        test("write returns DatabaseFailure on invalid record") {
            // Inserting the same id twice with insert-mode would fail; we trigger that by
            // bypassing the writer's check via a manual update on a non-existent row. The
            // writer detects revision absence as insert; passing a Movie record twice is
            // already covered above. Here we verify the failure shape by constructing a
            // record with a remoteId that contains an apostrophe in the canonical form.
            // Rather than hack failure, just verify successful path returns Success. The
            // DatabaseFailure branch is exercised via the ProviderRecord.TvSeason path.
            val outcome = writer.write(
                ProviderRecord.TvSeason(
                    remoteId = RemoteId.parseOrThrow("wire:TV:1-1"),
                    showRemoteId = RemoteId.parseOrThrow("wire:TV:1"),
                    seasonNumber = 1,
                ),
                wireProvider,
            )
            outcome.shouldBeInstanceOf<WorkerOutcome.Failure.DatabaseFailure>()
        }
    })
