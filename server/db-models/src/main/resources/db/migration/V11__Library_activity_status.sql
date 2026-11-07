ALTER TABLE library_run ADD COLUMN cause TEXT NOT NULL DEFAULT 'SYSTEM';
ALTER TABLE library_run ADD COLUMN requested_by TEXT;
ALTER TABLE library_run ADD COLUMN jobs_pending INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN jobs_running INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN jobs_done INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN jobs_failed INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN jobs_cancelled INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN background_failed INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN files_total INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN files_finished INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN added INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN updated INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN unchanged INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN removed INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN issues INTEGER NOT NULL DEFAULT 0;
ALTER TABLE library_run ADD COLUMN last_problem_code TEXT;
ALTER TABLE library_run ADD COLUMN last_problem_message TEXT;

UPDATE library_run
SET cause                = CASE trigger WHEN 'MANUAL' THEN 'USER' ELSE 'SYSTEM' END,
    jobs_pending         = COALESCE(json_extract(summary, '$.pendingCount'), 0),
    jobs_running         = COALESCE(json_extract(summary, '$.runningCount'), 0),
    jobs_done            = COALESCE(json_extract(summary, '$.doneCount'), 0),
    jobs_failed          = COALESCE(json_extract(summary, '$.failedCount'), 0),
    jobs_cancelled       = COALESCE(json_extract(summary, '$.cancelledCount'), 0),
    files_total          = COALESCE(json_extract(summary, '$.filesTotal'), 0),
    files_finished       = COALESCE(json_extract(summary, '$.filesProcessed'), 0),
    added                = COALESCE(json_extract(summary, '$.itemsAdded'), 0),
    updated              = COALESCE(json_extract(summary, '$.itemsUpdated'), 0),
    unchanged            = COALESCE(json_extract(summary, '$.itemsSkipped'), 0),
    removed              = COALESCE(json_extract(summary, '$.itemsRemoved'), 0),
    issues               = COALESCE(json_extract(summary, '$.itemsFailed'), 0),
    last_problem_code    = CASE WHEN json_extract(summary, '$.lastError') IS NULL THEN NULL ELSE 'INTERNAL' END,
    last_problem_message = json_extract(summary, '$.lastError')
WHERE summary IS NOT NULL;

CREATE TABLE library_run_stage
(
    run_id   INTEGER NOT NULL REFERENCES library_run (id) ON DELETE CASCADE,
    stage    TEXT    NOT NULL,
    total    INTEGER NOT NULL DEFAULT 0,
    running  INTEGER NOT NULL DEFAULT 0,
    finished INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (run_id, stage)
);

INSERT INTO library_run_stage (run_id, stage, total, running, finished)
SELECT library_run.id,
       progress.key,
       COALESCE(json_extract(progress.value, '$.total'), 0),
       COALESCE(json_extract(progress.value, '$.running'), 0),
       COALESCE(json_extract(progress.value, '$.done'), 0)
FROM library_run,
     json_each(library_run.summary, '$.perStageProgress') AS progress
WHERE library_run.summary IS NOT NULL;

ALTER TABLE library_run DROP COLUMN summary;
ALTER TABLE library_run DROP COLUMN trigger;

ALTER TABLE library_run_item ADD COLUMN changed INTEGER NOT NULL DEFAULT 0;

CREATE TABLE media_link_problem
(
    id            INTEGER PRIMARY KEY,
    media_link_id VARCHAR(24) NOT NULL REFERENCES media_link (id) ON DELETE CASCADE,
    stage         TEXT        NOT NULL,
    target        TEXT        NOT NULL DEFAULT '',
    code          TEXT        NOT NULL,
    message       TEXT,
    retry_at      BIGINT,
    first_at      BIGINT      NOT NULL,
    last_at       BIGINT      NOT NULL,
    cause         TEXT        NOT NULL,
    run_id        INTEGER,
    UNIQUE (media_link_id, stage, target)
);

CREATE INDEX idx_media_link_problem_code ON media_link_problem (code, media_link_id);

CREATE TABLE media_link_change
(
    media_link_id VARCHAR(24) PRIMARY KEY NOT NULL REFERENCES media_link (id) ON DELETE CASCADE,
    change        TEXT        NOT NULL,
    at            BIGINT      NOT NULL,
    cause         TEXT        NOT NULL,
    user_id       VARCHAR(24),
    run_id        INTEGER,
    title         TEXT
);

INSERT INTO media_link_problem (media_link_id, stage, target, code, message, first_at, last_at, cause)
SELECT id,
       CASE
           WHEN metadata_id IS NULL
               OR lifecycle_error LIKE 'Choose a season and episode%'
               OR lifecycle_error = 'Selected match has the wrong media type' THEN 'IDENTIFY'
           ELSE 'ANALYZE' END,
       '',
       CASE
           WHEN lifecycle_state = 'SCANNED' AND metadata_id IS NULL THEN 'NO_MATCH'
           WHEN lifecycle_error LIKE 'Choose a season and episode%' THEN 'NEEDS_EPISODE'
           WHEN lifecycle_error = 'Selected match has the wrong media type' THEN 'WRONG_MEDIA_TYPE'
           ELSE 'INTERNAL' END,
       lifecycle_error,
       lifecycle_updated_at,
       lifecycle_updated_at,
       'SYSTEM'
FROM media_link
WHERE lifecycle_error IS NOT NULL
  AND lifecycle_state IN ('FAILED', 'SCANNED');

ALTER TABLE media_link DROP COLUMN lifecycle_error;

CREATE INDEX idx_job_root_target ON job (root_job_id, target_id, state);
