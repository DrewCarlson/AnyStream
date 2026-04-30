package anystream.metadata.core

import anystream.commands.LibraryCommand
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Sink for scheduled refresh commands. Tests provide a recording stub; in
 * production the application graph wires this to the library coordinator's
 * `submit`.
 *
 * The scheduler is decoupled from `LibraryCoordinator` to keep
 * `metadata-manager` core free of a `library-manager` dependency.
 */
fun interface RefreshCommandSink {
    suspend fun submit(command: LibraryCommand)
}

/**
 * Periodically polls the `metadata` table for rows with
 * `next_refresh_at <= now()` and submits a [LibraryCommand.RefreshMetadata]
 * for each through the configured [RefreshCommandSink]. The conflict policy
 * inside the coordinator handles overlap, so re-issuing on a record that's
 * already mid-refresh just `Coalesces`.
 *
 * Plan §2.5.
 */
@SingleIn(ServerScope::class)
@Inject
class RefreshScheduler(
    private val db: DSLContext,
    private val sink: RefreshCommandSink,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Single tick of the scheduler. Public to allow targeted testing without
     * spinning a coroutine loop.
     */
    suspend fun tick(nowEpochMillis: Long = System.currentTimeMillis(), batchSize: Int = 200): Int {
        val due = db
            .select(METADATA.ID, METADATA.MEDIA_TYPE)
            .from(METADATA)
            .where(METADATA.NEXT_REFRESH_AT.isNotNull)
            .and(METADATA.NEXT_REFRESH_AT.le(nowEpochMillis))
            .limit(batchSize)
            .fetchAsync()
            .await()
        var dispatched = 0
        for (row in due) {
            val id = row.value1() ?: continue
            val type = row.value2() ?: continue
            val target = targetFor(id, type)
            try {
                sink.submit(LibraryCommand.RefreshMetadata(target, RefreshDepth.SELF_ONLY))
                dispatched++
            } catch (t: Throwable) {
                logger.warn("Scheduler submit failed for {}", id, t)
            }
        }
        return dispatched
    }

    /**
     * Run forever, polling at [interval]. Cancellable from the caller's
     * coroutine scope.
     */
    suspend fun run(interval: Duration = DEFAULT_INTERVAL) {
        while (true) {
            try {
                tick()
            } catch (t: Throwable) {
                logger.warn("Scheduler tick failed", t)
            }
            delay(interval)
        }
    }

    private fun targetFor(id: MetadataId, type: MediaType): MetadataTarget = when (type) {
        MediaType.MOVIE -> MetadataTarget.Movie(id)
        MediaType.TV_SHOW -> MetadataTarget.Show(id)
        MediaType.TV_SEASON -> MetadataTarget.Season(id)
        MediaType.TV_EPISODE -> MetadataTarget.Episode(id)
    }

    companion object {
        val DEFAULT_INTERVAL: Duration = 1.minutes
    }
}
