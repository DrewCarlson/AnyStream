package anystream.metadata.core

import anystream.commands.LibraryCommand
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import kotlin.time.Duration
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
import kotlin.time.Clock

class RefreshSchedulerTest : FunSpec({

    val db by bindTestDatabase()

    suspend fun seedMetadata(
        id: String,
        type: MediaType,
        nextRefreshAt: Long?,
    ) {
        val now = Clock.System.now()
        db.insertInto(METADATA)
            .set(METADATA.ID, MetadataId(id))
            .set(METADATA.TITLE, "Title $id")
            .set(METADATA.OVERVIEW, "")
            .set(METADATA.CREATED_AT, now)
            .set(METADATA.UPDATED_AT, now)
            .set(METADATA.MEDIA_KIND, if (type == MediaType.MOVIE) MediaKind.MOVIE else MediaKind.TV)
            .set(METADATA.MEDIA_TYPE, type)
            .set(METADATA.METADATA_REVISION, 1)
            .set(METADATA.NEXT_REFRESH_AT, nextRefreshAt)
            .executeAsync()
            .await()
    }

    class RecordingSink : RefreshCommandSink {
        val commands = mutableListOf<LibraryCommand>()
        override suspend fun submit(command: LibraryCommand) {
            commands += command
        }
    }

    test("tick submits RefreshMetadata commands only for due rows")
        .config(timeout = Duration.parse("10s")) {
            val now = 10_000L
            seedMetadata("wire:MOVIE:due-1", MediaType.MOVIE, nextRefreshAt = 5_000L)
            seedMetadata("wire:MOVIE:due-equal", MediaType.MOVIE, nextRefreshAt = 10_000L)
            seedMetadata("wire:MOVIE:future", MediaType.MOVIE, nextRefreshAt = 20_000L)
            seedMetadata("wire:MOVIE:nullclock", MediaType.MOVIE, nextRefreshAt = null)
            seedMetadata("wire:TV:show-due", MediaType.TV_SHOW, nextRefreshAt = 1L)

            val sink = RecordingSink()
            val scheduler = RefreshScheduler(db, sink)

            val dispatched = scheduler.tick(nowEpochMillis = now)
            dispatched shouldBe 3

            val targets = sink.commands.map {
                it.shouldBeInstanceOf<LibraryCommand.RefreshMetadata>().target
            }
            targets shouldContainExactlyInAnyOrder listOf(
                MetadataTarget.Movie(MetadataId("wire:MOVIE:due-1")),
                MetadataTarget.Movie(MetadataId("wire:MOVIE:due-equal")),
                MetadataTarget.Show(MetadataId("wire:TV:show-due")),
            )
        }

    test("tick is a no-op when nothing is due")
        .config(timeout = Duration.parse("10s")) {
            seedMetadata("wire:MOVIE:future", MediaType.MOVIE, nextRefreshAt = 9_999_999L)
            val sink = RecordingSink()
            val scheduler = RefreshScheduler(db, sink)
            scheduler.tick(nowEpochMillis = 1L) shouldBe 0
            sink.commands shouldHaveSize 0
        }
})
