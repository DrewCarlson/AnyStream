CREATE TABLE library_run (
    id INTEGER PRIMARY KEY,
    library_id TEXT NOT NULL,
    directory_id TEXT,
    target_path TEXT NOT NULL,
    kind TEXT NOT NULL,
    trigger TEXT NOT NULL,
    started_at BIGINT NOT NULL,
    completed_at BIGINT,
    settled_at BIGINT,
    cancel_requested INTEGER NOT NULL DEFAULT 0,
    state TEXT NOT NULL DEFAULT 'Running',
    summary TEXT
);
CREATE INDEX idx_library_run_history ON library_run(library_id, id DESC);
CREATE INDEX idx_library_run_active ON library_run(state, directory_id);
CREATE TABLE library_run_item (
    run_id INTEGER NOT NULL REFERENCES library_run(id) ON DELETE CASCADE,
    media_link_id TEXT NOT NULL,
    was_ready INTEGER NOT NULL DEFAULT 0,
    outcome TEXT NOT NULL DEFAULT 'PENDING',
    PRIMARY KEY(run_id, media_link_id)
);
ALTER TABLE media_link ADD COLUMN first_ready_at BIGINT;
UPDATE media_link SET first_ready_at = lifecycle_updated_at WHERE lifecycle_state = 'READY';
CREATE TRIGGER media_link_first_ready AFTER UPDATE OF lifecycle_state ON media_link
WHEN NEW.lifecycle_state = 'READY' AND NEW.first_ready_at IS NULL
BEGIN
    UPDATE media_link SET first_ready_at = NEW.lifecycle_updated_at WHERE id = NEW.id;
END;
INSERT INTO library_run(id, library_id, directory_id, target_path, kind, trigger, started_at)
SELECT id, library_id,
       CASE WHEN target_kind = 'LIBRARY' AND payload IS NULL THEN NULL ELSE directory_id END,
       COALESCE((SELECT file_path FROM directory WHERE id = job.directory_id), target_path),
       CASE stage WHEN 'DISCOVER' THEN 'SCAN' WHEN 'IDENTIFY' THEN 'IDENTIFY'
          WHEN 'REFRESH_METADATA' THEN 'REFRESH_METADATA' WHEN 'FETCH_IMAGE' THEN 'REFETCH_IMAGES' ELSE 'OTHER' END,
       trigger, created_at FROM job WHERE id = root_job_id;
INSERT OR IGNORE INTO library_run_item(run_id, media_link_id, was_ready)
SELECT root_job_id, target_id, 0 FROM job
WHERE target_kind = 'MEDIA_LINK' AND root_job_id IN (SELECT id FROM library_run);
DELETE FROM job_log WHERE event IN ('HEARTBEAT', 'CLAIMED', 'SUCCEEDED');

CREATE TABLE job_sequence (id INTEGER PRIMARY KEY CHECK (id = 1), next_id INTEGER NOT NULL);
INSERT INTO job_sequence VALUES (1, COALESCE((SELECT MAX(id) + 1 FROM job), 1));
