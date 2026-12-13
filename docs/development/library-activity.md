# Library activity storage

The Libraries overview, folder status, and Needs attention views use the same activity
API and shared client store. Library change notifications invalidate snapshots;
they do not carry another independently calculated progress model.

A `library_run` records one requested operation. Its ID is allocated alongside
the root queue job, but the summary survives deletion of that job. Scanning a
library submits one directory scan per configured root, using the same scope as
a folder rescan. Library readiness is derived from current file counts across
those roots; there is no separately stored library scan summary. Runs targeting
a nested folder belong to its root folder. The target path identifies the
requested location.

File outcomes are tracked once per run and media link in `library_run_item`.
Discovery registers existing and removed files, and processing registers new and
replaced files. A file that disappears is reported as removed once, its record
stays with `missing_since` set until the hourly `LibraryMaintenance` removes it.
A file counts as added only when it reaches READY for the first time.
Subsequent processing counts as updated; files checked without processing count
as unchanged. Failed or unresolved files count as needing attention. Job retries
and artwork downloads do not increase file totals.

A metadata refresh never changes the lifecycle state of files: titles without a READY
file are hidden.

Discovery has no percentage. After discovery, the UI reports processed files
against discovered files. For scans and identification runs, background artwork
can continue after the file result completes. The run settles only when every
job is terminal, allowing dependencies and cancellation to remain safe.

Storage is current state, not an audit trail:

- One scan summary remains per root folder, shared by startup, library-wide and
  individual folder scans. Other operation types keep one summary per scope. Starting another run replaces the previous settled summary.
  Concurrent active runs remain visible until they settle; an older run finishing
  late cannot replace a newer run. File-targeted commands share their folder's
  operation slot, rather than creating permanent history per file.
- The summary includes file totals, additions, updates, removals, unchanged files,
  issues, duration, outcome, and the latest operation error. Background artwork
  failures remain visible in the summary without delaying file completion.
- Current file lifecycle, latest error, and first-ready timestamp stay on the
  media link. Resolving a file replaces its previous issue; no error history is
  appended. Unmatched files remain available in Needs attention.
- Queue rows and per-file run membership are temporary execution state. They are
  deleted once all tasks have settled. A completed dependency is retained only while
  another active task still needs it, then removed when that task settles.
- Retry diagnostics come from the queue row's latest error. There is no job log
  table or durable per-task success history.
- Removing a library or root folder removes its summaries.

Compaction runs right after the transaction that settles work, not on a timer. It
deletes in steps with a transaction each, so that a large scan doesn't keep others
from writing. Startup reconciles interrupted work and finishes a compaction that
was interrupted, also for records from older versions. There are
no age or count retention settings. Idle storage scales with library scopes and
current files, not scan frequency or library age. Active scans still need
transient rows proportional to their work. SQLite reuses freed pages; compaction
does not force a blocking VACUUM or promise immediate database-file shrinkage.
Job IDs use a persistent sequence so pruning cannot reuse an old ID.

Cancellation marks the run before cancelling its queued tasks. Late children
inherit cancellation. Running workers acknowledge cancellation at completion.
Failed dependencies settle waiting tasks and preserve the current file error,
rather than leaving unclaimable work indefinitely active.

The overview and folder page use the same status card for active and completed
work. Each folder response includes its latest scan, active work, current file
counts, and latest non-scan operation errors. Library totals sum folder counts,
not overlapping operation summaries. There is no separate history list.
