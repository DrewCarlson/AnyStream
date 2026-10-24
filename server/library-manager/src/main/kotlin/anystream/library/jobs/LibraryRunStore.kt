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
package anystream.library.jobs

import anystream.commands.JobId
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.api.*
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.Record

internal class LibraryRunStore(
    private val db: DSLContext,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun execute(
        sql: String,
        vararg args: Any?,
    ) = db.query(sql, *args).awaitFirst()

    private suspend fun rows(
        sql: String,
        vararg args: Any?,
    ) = db.resultQuery(sql, *args).fetchAsync().await()

    private fun Record.int(key: String): Int = get(key, Int::class.java) ?: 0

    private fun Record.long(key: String): Long? = get(key)?.toString()?.toLong()

    suspend fun register(
        id: JobId,
        row: NewJobRow,
    ) {
        if (row.rootJobId == null) {
            val wholeLibrary = row.targetKind == TargetKind.LIBRARY && row.payload == null
            val folderId = rows(
                """WITH RECURSIVE ancestors(id, parent_id) AS (
                    SELECT id, parent_id FROM directory WHERE id = ?
                    UNION ALL SELECT d.id, d.parent_id FROM directory d JOIN ancestors a ON d.id = a.parent_id
                ) SELECT id FROM ancestors WHERE parent_id IS NULL""",
                row.directoryId.value,
            ).firstOrNull()?.get("id", String::class.java) ?: row.directoryId.value
            val path = if (wholeLibrary) {
                "All folders"
            } else {
                rows("SELECT file_path FROM directory WHERE id = ?", row.directoryId.value)
                    .firstOrNull()
                    ?.get("file_path", String::class.java) ?: row.targetPath
            }
            execute(
                """INSERT INTO library_run(id, library_id, directory_id, target_path, kind, trigger, started_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                id.value,
                row.libraryId.value,
                folderId.takeUnless { wholeLibrary },
                path,
                row.stage.toOperationKind().name,
                row.trigger.name,
                row.nextAttemptAt,
            )
        }
        val root = row.rootJobId ?: id
        if (row.targetKind == TargetKind.MEDIA_LINK) {
            execute(
                """INSERT OR IGNORE INTO library_run_item(run_id, media_link_id, was_ready)
                SELECT ?, id, first_ready_at IS NOT NULL FROM media_link WHERE id = ?""",
                root.value,
                row.targetId,
            )
        }
        execute(
            """UPDATE job SET state = 'CANCELLED', should_cancel = 1, completed_at = ?, updated_at = ?
            WHERE id = ? AND EXISTS (SELECT 1 FROM library_run WHERE id = ? AND cancel_requested = 1)""",
            row.nextAttemptAt,
            row.nextAttemptAt,
            id.value,
            root.value,
        )
        refresh(root.value, row.nextAttemptAt)
        if (row.rootJobId == null) compact()
    }

    suspend fun recordFiles(
        root: JobId,
        before: List<MediaLinkId>,
        current: List<MediaLinkId>,
    ) {
        for (id in current) {
            execute(
                """INSERT OR IGNORE INTO library_run_item(run_id, media_link_id, was_ready)
                SELECT ?, id, first_ready_at IS NOT NULL FROM media_link WHERE id = ?""",
                root.value,
                id.value,
            )
        }
        for (id in before.toSet() - current.toSet()) {
            execute(
                """INSERT INTO library_run_item(run_id, media_link_id, outcome) VALUES (?, ?, 'REMOVED')
                ON CONFLICT(run_id, media_link_id) DO UPDATE SET outcome = 'REMOVED'""",
                root.value,
                id.value,
            )
        }
    }

    suspend fun settleDependencies(now: Long) {
        while (true) {
            val blocked =
                rows(
                    """UPDATE job SET state = 'FAILED', completed_at = ?, updated_at = ?,
                last_error = 'Required metadata processing failed or was cancelled'
                WHERE state = 'PENDING' AND parent_job_id IN (SELECT id FROM job WHERE state IN ('FAILED','CANCELLED'))
                RETURNING id, target_kind, target_id""",
                    now,
                    now,
                )
            if (blocked.isEmpty()) return
            for (job in blocked) {
                if (job.get("target_kind") == "MEDIA_LINK") {
                    execute(
                        """UPDATE media_link SET lifecycle_state = 'FAILED', lifecycle_error = 'Required metadata processing failed or was cancelled',
                        lifecycle_updated_at = ? WHERE id = ?""",
                        now,
                        job.get("target_id"),
                    )
                }
                refreshJob(JobId(job.long("id")!!), now)
            }
        }
    }

    suspend fun refreshJob(
        id: JobId,
        now: Long,
    ) {
        val root = rows("SELECT root_job_id FROM job WHERE id = ?", id.value).firstOrNull()?.long("root_job_id") ?: return
        refresh(root, now)
    }

    suspend fun refresh(
        id: Long,
        now: Long,
    ) {
        val run = rows("SELECT * FROM library_run WHERE id = ?", id).firstOrNull() ?: return
        if (run.long("settled_at") != null) return
        val previous = run.get("summary", String::class.java)?.let { json.decodeFromString<OperationSummaryView>(it) }
        val counts = rows("SELECT stage, state, count(*) AS n FROM job WHERE root_job_id = ? GROUP BY stage, state", id)

        fun count(vararg states: String) = counts.filter { it.get("state") in states }.sumOf { it.int("n") }
        val active = count("PENDING", "RUNNING")
        val kind = OperationKindView.valueOf(run.get("kind", String::class.java))
        val fileRun = kind == OperationKindView.SCAN || kind == OperationKindView.IDENTIFY
        val background = if (fileRun) {
            counts.filter { it.get("stage") == "FETCH_IMAGE" && it.get("state") in listOf("PENDING", "RUNNING") }.sumOf { it.int("n") }
        } else {
            0
        }
        val discoveryComplete = counts.none { it.get("stage") == "DISCOVER" && it.get("state") in listOf("PENDING", "RUNNING") }
        val finished = active == background
        val cancelled = run.int("cancel_requested") == 1 || counts.any { it.get("state") == "CANCELLED" }
        val foregroundFailed = counts
            .filter {
                it.get("state") == "FAILED" && (!fileRun || it.get("stage") != "FETCH_IMAGE")
            }.sumOf { it.int("n") }

        if (run.long("completed_at") == null) {
            execute(
                """UPDATE library_run_item SET outcome = CASE
                WHEN outcome = 'REMOVED' THEN 'REMOVED'
                WHEN EXISTS (SELECT 1 FROM job WHERE root_job_id = ? AND target_kind = 'MEDIA_LINK'
                    AND target_id = media_link_id AND state IN ('PENDING', 'RUNNING')) THEN 'PENDING'
                WHEN NOT EXISTS (SELECT 1 FROM media_link WHERE id = media_link_id) THEN 'REMOVED'
                WHEN (SELECT lifecycle_state FROM media_link WHERE id = media_link_id) = 'READY' THEN
                    CASE WHEN was_ready = 0 THEN 'ADDED'
                         WHEN EXISTS (SELECT 1 FROM job WHERE root_job_id = ? AND target_kind = 'MEDIA_LINK' AND target_id = media_link_id)
                         THEN 'UPDATED' ELSE 'UNCHANGED' END
                WHEN ? = 1 THEN 'CANCELLED'
                WHEN (SELECT lifecycle_state FROM media_link WHERE id = media_link_id) IN ('FAILED', 'SCANNED', 'STALE', 'SKIPPED') THEN 'ISSUE'
                ELSE CASE WHEN ? = 1 THEN 'ISSUE' ELSE 'PENDING' END END WHERE run_id = ?""",
                id,
                id,
                if (cancelled) 1 else 0,
                if (finished) 1 else 0,
                id,
            )
        }
        val outcomes = rows("SELECT outcome, count(*) AS n FROM library_run_item WHERE run_id = ? GROUP BY outcome", id)
            .associate { it.get("outcome", String::class.java) to it.int("n") }
        val frozen = previous?.takeIf { run.long("completed_at") != null }
        val issues = frozen?.itemsFailed ?: (outcomes["ISSUE"] ?: 0)
        val totalFiles = frozen?.filesTotal ?: outcomes.values.sum()
        val processed = frozen?.filesProcessed ?: (totalFiles - (outcomes["PENDING"] ?: 0))
        val state = when {
            !finished -> OperationStateView.Running

            cancelled -> OperationStateView.Cancelled

            issues > 0 || foregroundFailed > 0 -> if (processed > issues ||
                count("DONE") > 0
            ) {
                OperationStateView.Partial
            } else {
                OperationStateView.Failed
            }

            else -> OperationStateView.Completed
        }
        val lastTaskAt = rows(
            "SELECT CAST(MAX(updated_at) AS TEXT) AS at FROM job WHERE root_job_id = ? AND (? = 0 OR stage != 'FETCH_IMAGE')",
            id,
            if (fileRun) 1 else 0,
        ).firstOrNull()?.long("at") ?: now
        val completedAt = run.long("completed_at") ?: lastTaskAt.takeIf { finished }
        val libraryId = LibraryId(run.get("library_id", String::class.java))
        val libraryName = rows("SELECT name FROM library WHERE id = ?", libraryId.value).firstOrNull()?.get("name", String::class.java)
        val error = rows(
            """SELECT last_error FROM job WHERE root_job_id = ? AND state = 'FAILED'
            ORDER BY CASE WHEN stage = 'FETCH_IMAGE' THEN 1 ELSE 0 END, updated_at DESC, id DESC LIMIT 1""",
            id,
        ).firstOrNull()?.get("last_error", String::class.java)
        val summary = OperationSummaryView(
            rootJobId = id,
            kind = kind,
            trigger = TriggerView.valueOf(run.get("trigger", String::class.java)),
            libraryId = libraryId,
            libraryName = libraryName,
            directoryId = run.get("directory_id", String::class.java)?.let(::DirectoryId),
            targetPath = run.get("target_path", String::class.java),
            state = frozen?.state ?: state,
            startedAt = run.long("started_at")!!,
            completedAt = completedAt,
            totalDescendants = counts.sumOf { it.int("n") },
            pendingCount = count("PENDING"),
            runningCount = count("RUNNING"),
            doneCount = count("DONE"),
            failedCount = count("FAILED"),
            cancelledCount = count("CANCELLED"),
            perStageProgress = counts
                .groupBy { it.get("stage", String::class.java) }
                .mapKeys { anystream.models.Stage.valueOf(it.key) }
                .mapValues { (_, group) ->
                    StageProgressView(
                        group.sumOf { it.int("n") },
                        group
                            .filter {
                                it.get("state") !in
                                    listOf("PENDING", "RUNNING")
                            }.sumOf { it.int("n") },
                        group.filter { it.get("state") == "RUNNING" }.sumOf { it.int("n") },
                    )
                },
            dominantStage = null,
            itemsAdded = frozen?.itemsAdded ?: (outcomes["ADDED"] ?: 0),
            itemsFailed = issues,
            itemsSkipped = frozen?.itemsSkipped ?: (outcomes["UNCHANGED"] ?: 0),
            lastError = error ?: frozen?.lastError,
            filesTotal = totalFiles,
            filesProcessed = processed,
            itemsUpdated = frozen?.itemsUpdated ?: (outcomes["UPDATED"] ?: 0),
            itemsRemoved = frozen?.itemsRemoved ?: (outcomes["REMOVED"] ?: 0),
            discoveryComplete = discoveryComplete,
            backgroundTasks = background,
            diagnosticsAvailable = active > 0,
        )
        execute(
            "UPDATE library_run SET summary = ?, state = ?, completed_at = ?, settled_at = ? WHERE id = ?",
            json.encodeToString(summary),
            summary.state.name,
            completedAt,
            now.takeIf { active == 0 },
            id,
        )
        if (active == 0) execute("DELETE FROM library_run_item WHERE run_id = ?", id)
        if (completedAt != null) {
            execute(
                """UPDATE directory SET last_scanned_at = MAX(COALESCE(last_scanned_at, 0), ?) WHERE library_id = ? AND parent_id IS NULL
                AND (? IS NULL OR id = ?) AND ? = 'SCAN'""",
                completedAt,
                libraryId.value,
                summary.directoryId?.value,
                summary.directoryId?.value,
                kind.name,
            )
        }
        if (active == 0) compact()
    }

    suspend fun list(
        libraryId: LibraryId?,
        directoryId: DirectoryId?,
        kind: OperationKind?,
        state: ScanState?,
        limit: Int,
        before: JobId?,
    ): List<OperationSummaryRow> {
        val conditions = mutableListOf("summary IS NOT NULL")
        val args = mutableListOf<Any?>()
        if (libraryId != null) {
            conditions += "library_id = ?"
            args += libraryId.value
        }
        if (directoryId != null) {
            conditions += "(directory_id = ? OR (directory_id IS NULL AND library_id = (SELECT library_id FROM directory WHERE id = ?)))"
            args += directoryId.value
            args += directoryId.value
        }
        if (kind != null) {
            conditions += "kind = ?"
            args += kind.name
        }
        if (state != null) {
            conditions += "state = ?"
            args += state.name
        }
        if (before != null) {
            conditions += "(started_at, id) < (SELECT started_at, id FROM library_run WHERE id = ?)"
            args += before.value
        }
        args += limit
        return rows(
            "SELECT summary FROM library_run WHERE ${conditions.joinToString(" AND ")} ORDER BY started_at DESC, id DESC LIMIT ?",
            *args.toTypedArray(),
        ).map { decode(it.get("summary", String::class.java)) }
    }

    suspend fun active(): List<OperationSummaryRow> =
        rows("SELECT summary FROM library_run WHERE settled_at IS NULL AND summary IS NOT NULL ORDER BY started_at DESC, id DESC")
            .map { decode(it.get("summary", String::class.java)) }

    suspend fun summary(id: JobId): OperationSummaryRow? =
        rows("SELECT summary FROM library_run WHERE id = ?", id.value)
            .firstOrNull()
            ?.get("summary", String::class.java)
            ?.let(::decode)

    private fun decode(value: String): OperationSummaryRow {
        val s = json.decodeFromString<OperationSummaryView>(value)
        return OperationSummaryRow(
            JobId(s.rootJobId),
            OperationKind.valueOf(s.kind.name),
            JobTrigger.valueOf(s.trigger.name),
            s.libraryId,
            s.libraryName,
            s.directoryId,
            s.targetPath,
            ScanState.valueOf(s.state.name),
            s.startedAt,
            s.completedAt,
            s.totalDescendants,
            s.pendingCount,
            s.runningCount,
            s.doneCount,
            s.failedCount,
            s.cancelledCount,
            s.perStageProgress.mapValues {
                StageProgress(it.value.total, it.value.done, it.value.running)
            },
            null,
            s.itemsAdded,
            s.itemsFailed,
            s.itemsSkipped,
            s.lastError,
            s.filesTotal,
            s.filesProcessed,
            s.itemsUpdated,
            s.itemsRemoved,
            s.discoveryComplete,
            s.backgroundTasks,
            s.diagnosticsAvailable,
        )
    }

    suspend fun cancel(
        id: JobId,
        now: Long,
    ): Int {
        execute("UPDATE library_run SET cancel_requested = 1 WHERE id = ? AND settled_at IS NULL", id.value)
        val changed =
            execute(
                """UPDATE job SET should_cancel = 1,
            state = CASE WHEN state = 'PENDING' THEN 'CANCELLED' ELSE state END,
            completed_at = CASE WHEN state = 'PENDING' THEN ? ELSE completed_at END, updated_at = ?
            WHERE root_job_id = ? AND state IN ('PENDING', 'RUNNING')""",
                now,
                now,
                id.value,
            )
        settleDependencies(now)
        refresh(id.value, now)
        return changed
    }

    suspend fun reconcile(now: Long) {
        settleDependencies(now)
        rows("SELECT id FROM library_run WHERE settled_at IS NULL").forEach { refresh(it.long("id")!!, now) }
        compact()
    }

    private suspend fun compact() {
        val settled = rows(
            """SELECT id, summary FROM library_run WHERE settled_at IS NOT NULL
            AND EXISTS (SELECT 1 FROM job WHERE root_job_id = library_run.id)
            AND NOT EXISTS (SELECT 1 FROM job child JOIN job parent ON child.parent_job_id = parent.id
                WHERE parent.root_job_id = library_run.id AND child.state IN ('PENDING','RUNNING'))""",
        )
        for (run in settled) {
            val id = run.long("id")!!
            execute("DELETE FROM job WHERE id IN (SELECT id FROM job WHERE root_job_id = ?)", id)
            execute("DELETE FROM library_run_item WHERE run_id = ?", id)
            val summary = json.decodeFromString<OperationSummaryView>(run.get("summary", String::class.java))
            execute("UPDATE library_run SET summary = ? WHERE id = ?", json.encodeToString(summary.copy(diagnosticsAvailable = false)), id)
        }
        execute(
            """DELETE FROM library_run WHERE settled_at IS NOT NULL
            AND NOT EXISTS (SELECT 1 FROM job WHERE root_job_id = library_run.id)
            AND EXISTS (SELECT 1 FROM library_run newer WHERE newer.library_id = library_run.library_id
                AND newer.directory_id IS library_run.directory_id AND newer.kind = library_run.kind
                AND newer.id > library_run.id)""",
        )
        execute(
            """DELETE FROM library_run WHERE kind = 'SCAN' AND directory_id IS NULL AND settled_at IS NOT NULL
            AND NOT EXISTS (SELECT 1 FROM job WHERE root_job_id = library_run.id)""",
        )
    }
}
