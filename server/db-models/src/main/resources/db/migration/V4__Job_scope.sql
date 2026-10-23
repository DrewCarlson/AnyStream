-- =============================================================================
-- V4: Pin every job to a (library_id, directory_id) scope.
--
-- Until now, jobs spawned by adding a directory grouped under an opaque
-- "scan" via root_job_id, while one-off jobs (manual refresh, refetch, etc.)
-- sat loose in the all-jobs list with no parent. This change makes the
-- library/folder grouping permanent and consistent across the board.
--
-- Active jobs are transient state. Clearing them here forfeits any in-flight
-- scan when a server upgrades; workers recover what they need from the
-- canonical lifecycle/media_link state on the next scan. Doing so lets us
-- enforce NOT NULL on the new columns from the outset rather than living
-- with nullable bookkeeping.
-- =============================================================================

DELETE FROM job_log;
DELETE FROM job;

ALTER TABLE job ADD COLUMN library_id   TEXT NOT NULL DEFAULT '';
ALTER TABLE job ADD COLUMN directory_id TEXT NOT NULL DEFAULT '';

-- Scope-aware activity rollups walk these indexes instead of the full table.
CREATE INDEX idx_job_library     ON job (library_id, state);
CREATE INDEX idx_job_directory   ON job (directory_id, state);
CREATE INDEX idx_job_dir_stage   ON job (directory_id, stage, state);
