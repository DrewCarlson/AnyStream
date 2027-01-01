# Library activity storage

The list of libraries in the settings, and the folders and Needs attention in **Overview > Files** use the same activity
API and shared client store. Library change notifications invalidate snapshots;
they do not carry another independently calculated progress model.

A `library_run` records one requested operation. Its ID is allocated alongside
the root queue job, but the summary survives deletion of that job. Scanning a
library submits one directory scan per configured root, using the same scope as
a folder rescan. Library readiness is derived from current file counts across
those roots; there is no separately stored library scan summary. Runs targeting
a nested folder belong to its root folder. The target path identifies the
requested location. Only a scan of the whole root folder sets its `last_scanned_at`,
which tells when the next scheduled scan is due after a restart.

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

Needs attention groups files by the folder directly below their root folder, which is
the show in a TV library (`ProblemGroupQueries`). Files next to these folders are on
their own. A root folder inside of such a folder isn't part of the group.
The query starts from `media_link_problem` and walks up the directories by
primary key, so its cost depends on the number of files with a problem and not on the size
of the library. The sections of a group are its subfolders, or the seasons in the names of
files without one. Actions for a group or section (`ProblemGroupActions`) are a single
request and run. `JobDao.enqueueRun` adds the jobs in batches with a transaction each.
The first job only becomes due after the last batch, as the run could settle before all
jobs are added otherwise. Repeating a request doesn't add jobs twice: trying again only
starts jobs that wait for their next attempt, and choosing a title replaces jobs that
haven't started. Files that are being processed are skipped and counted in the response.
A season can only be chosen when all files belong to one, otherwise episodes with the same
number would be mixed up. Retrying a problem for all files is one request too, with a run for
each root folder. Accepting an uncertain match sets `media_link.chosen_at`, so that later
corrections leave the file alone.

Files without a problem can still not be READY, for example when their run was cancelled. They
are only in the list of single files, which is also shown when there are no groups.

An episode that a stored show doesn't have can be new, or missing because the show was loaded
too early. The show is loaded again before `NEEDS_EPISODE` is raised, but only once an hour
however many files need it. All of them wait for that one refresh and keep their earlier
problem until it is done.

When the numbers of the files differ from those of the provider, episodes are found by the
titles in the file names (`EpisodeOrder`). All files of a show folder are compared at once, as
their neighbours tell how a season is numbered. Results without enough evidence are linked with
`UNCERTAIN_MATCH`. Files that got the wrong episode by their number are corrected, unless their
title was chosen by a user or their NFO file has the number. When the titles contradict the show
that a folder is linked to, trying its files again looks for another show with these titles.

A show that a user chose for a file without the episode is kept in `root_metadata_id` with
`chosen_at`, while `metadata_id` is null. Later attempts only look for the episode in that show.

Often nothing is wrong and the provider only has to load a title first, or doesn't answer for a while.
Such a job gets the time of the next request from `WireWaits`, which remembers it for all files of a
title: at least as long as the provider asked for (`Retry-After`), otherwise 5 seconds that double up
to 5 minutes. The files have the problem `WAITING_FOR_DETAILS` meanwhile, which needs no attention and
doesn't change the result of the run. The job stays in its run for 10 minutes, then the run ends and
`ProviderRetries` starts another one after half of the time that was waited so far, at least 15 minutes
and at most 2 hours. After 12 hours the problem becomes `PROVIDER_UNAVAILABLE` with the daily attempts
below.

A job with another error of the provider makes 3 quick attempts, then its run ends with
`PROVIDER_UNAVAILABLE`. The `retry_at` of the problem holds the time of the next attempt, so it
survives a restart: after 15 minutes, 1 hour, 6 hours, then daily for about a week.
`ProviderRetries` starts what is due every minute. `first_at` is the time of the first failure,
which these pauses depend on. It starts again when the code of the problem changes, or when the
last automatic attempt is over. The `payload` of the job is kept with the problem, so a recheck, a
corrected episode, or a title chosen by a user is started again as what it was, also when a user
tries the file again before. Cancelling a run postpones the attempts of its files by a day.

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
no age or count retention settings for them, only the history below has fixed limits. Idle storage scales with library scopes and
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
not overlapping operation summaries. What was done before is in the history below.

## Activity of the server

`ActivityCenter` combines everything the server works on into one `ActivitySnapshot`: scans, metadata,
preview thumbnails, intros and credits, loudness, optimized versions and other tasks. Clients only draw
it and never combine events themselves. Each kind of work is an `ActivitySource`:

- `RunSource` combines the runs. All scans of a library are `scan:<libraryId>`, all refreshes are
  `metadata`, also the ones of single titles that are due every few minutes. Runs that can only go on
  when the provider answers count as `metadata` too, which then waits until the earliest next attempt.
- `BackgroundSource` has the queues of files that are prepared in the background.
- `ServerTaskSource` has the regular tasks of the server and plugins as `task:<id>`, without those that
  only start runs.

The ID of a task never depends on a job, so its row stays when the next job starts. `SteadyTasks` decides
what is shown: a row appears after 2 seconds and stays for at least 5. Work that continues within 2 seconds
never stopped, otherwise the row says for 5 seconds that it is done. The bar waits instead of going back
when more work is found. Waits of less than 10 seconds look like work, except for pauses and waits
whose end is known to be later. The remaining time is only sent after 5 minutes and 10 files, when the
total has hardly changed. There is at most one snapshot a second, and none while nothing changes. All of it
only uses the time that has passed, so tests can use virtual time.

A cancelled task disappears without being done, unless `ActivitySource.cancel` returns `PART` as it goes on with
other work. The source reports `canCancel = false` while the last jobs of cancelled runs stop, and `true` again for
new ones. When several files in a row fail in a queue of the background, the reason is probably not the files. What
is left then waits for the next attempt after 15 minutes, with the reason `SCHEDULE`. A download that lacks space
waits until there is enough, also while the space is checked again.

`GET /api/activity/now` returns the snapshot. Connections to `/api/ws/notifications` with `?activity=1` get
it right after `session.ready` and with each change as `activity.changed`. It always has the whole state, so
a slow client skips the ones in between. Older apps don't ask for it, as they can't read it, and still get
the notifications for each run and preview. `historyAt` is another time after each change of the history, so that
clients know when to load it again. It is null until something was added since the server was started.

Administrators see all of it. With `ManageCollection` only scans, metadata and the number of files that need
attention are included, and the routes for these files and for cancelling and retrying these tasks are allowed.
The history with `historyAt`, the pause and the files that couldn't be prepared are for administrators.

`BackgroundPause` holds back work that isn't urgent, until a given time or until somebody resumes it. Scans
and metadata continue, as does everything that a user waits for.

`activity_history` has an entry for each finished batch: everything a task did until nothing was left for 5
seconds, or for a day when it takes longer. Work that starts by itself is only added when it did something or
failed. For a scan, that includes files that were found for the first time and have no match yet, but not the same
files in the next scan. The numbers of a task that fails include what it did before. Automatic work continues the last
entry when that ended a short time ago, 10 minutes for scans and files and a day for metadata. Entries are kept for
30 days, and 200 at most. A batch that is interrupted by the end of the server isn't added.
