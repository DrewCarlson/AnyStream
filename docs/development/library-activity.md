# Library activity storage

The Libraries overview, Needs attention, and Latest runs views use the same activity
API and shared client store. Library change notifications invalidate snapshots;
they do not carry another independently calculated progress model.

A `library_run` records one requested operation. Its ID is allocated alongside
the root queue job, but the summary survives deletion of that job. Library-wide
runs have no directory scope. Runs targeting a nested folder belong to its root
folder. The target path still identifies the requested location.

File outcomes are tracked once per run and media link in `library_run_item`.
Discovery registers existing and removed files, and processing registers new
files. A file counts as added only when it reaches READY for the first time.
Subsequent processing counts as updated; files checked without processing count
as unchanged. Failed or unresolved files count as needing attention. Job retries
and artwork downloads do not increase file totals.

Discovery has no percentage. After discovery, the UI reports processed files
against discovered files. For scans and identification runs, background artwork
can continue after the file result completes. The run settles only when every
job is terminal, allowing dependencies and cancellation to remain safe.

Storage is current state, not an audit trail:

- One summary remains per library, root folder (or whole-library scope), and
  operation type. Starting another run replaces the previous settled summary.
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
  deleted when all tasks settle. A completed dependency is retained only while
  another active task still needs it, then removed when that task settles.
- Retry diagnostics come from the queue row's latest error. There is no job log
  table or durable per-task success history.
- Removing a library or root folder removes its summaries.

Compaction runs in the transaction that settles work, not on a timer. Startup
reconciles interrupted work and compacts records from older versions. There are
no age or count retention settings. Idle storage scales with library scopes and
current files, not scan frequency or library age. Active scans still need
transient rows proportional to their work. SQLite reuses freed pages; compaction
does not force a blocking VACUUM or promise immediate database-file shrinkage.
Job IDs use a persistent sequence so pruning cannot reuse an old ID.

Cancellation marks the run before cancelling its queued tasks. Late children
inherit cancellation. Running workers acknowledge cancellation at completion.
Failed dependencies settle waiting tasks and preserve the current file error,
rather than leaving unclaimable work indefinitely active.
