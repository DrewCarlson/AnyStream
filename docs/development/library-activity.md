# Library activity and retention

The Libraries overview, Needs attention, and History views use the same activity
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

Storage policy:

- Current file lifecycle, latest error, and first-ready timestamp stay on the
  media link. Cleanup does not remove them.
- Per-file run membership is temporary and is deleted when the run settles.
- Detailed job rows and error/retry logs are retained for up to seven days.
  Claims, successful completions, and heartbeats do not append log records.
- Completed run summaries are retained for up to 90 days, with at most 100 per
  library. Older runs can lose diagnostics earlier to enforce this cap.
- Active runs and jobs required by active dependencies are never pruned.
- Folder last-scan timestamps remain after run summaries expire.

Maintenance runs at startup and hourly. Deleted SQLite pages are reusable;
cleanup does not force a blocking VACUUM or promise immediate file shrinkage.
Job IDs use a persistent sequence so pruning cannot reuse an ID still referenced
by a run, a notification, or an open browser view.

Cancellation marks the run before cancelling its queued tasks. Late children
inherit cancellation. Running workers acknowledge cancellation at completion.
Failed dependencies settle waiting tasks and preserve the current file error,
rather than leaving unclaimable work indefinitely active.
