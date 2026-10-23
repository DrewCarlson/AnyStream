-- =============================================================================
-- V5: Persist whether each job was triggered manually (a user action) or
-- automatically (file watcher, scheduler, worker fan-out).
--
-- Drives the "Manual" badge on the activity history audit and lets operators
-- distinguish "I rescanned this folder" from "the watcher picked up a change."
-- The column carries through worker fan-out: child jobs inherit their root's
-- trigger so a manual rescan's IDENTIFY tasks are also "manual."
-- =============================================================================

ALTER TABLE job ADD COLUMN trigger TEXT NOT NULL DEFAULT 'AUTO';

CREATE INDEX idx_job_trigger ON job (trigger, state);
