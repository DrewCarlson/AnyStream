-- =============================================================================
-- V2: Refactor pipeline (Library & Metadata Architecture, plan §2.4/2.5/2.8/2.10)
--
-- All changes here are ADDITIVE. V1 tables/columns remain untouched so existing
-- application/route code keeps compiling against the legacy shape while the new
-- pipeline (Step 3+) lands incrementally.
--
-- SQLite-only. We lean on partial indexes, generated columns, JSON1, FTS5, and
-- recursive CTEs in views.
--
-- WAL note: PRAGMA journal_mode is connection-scoped and cannot be reliably set
-- inside a Flyway migration; the setting would not survive past this Flyway
-- connection. Production WAL must be enabled by the application bootstrap
-- (server/application/.../ServerGraph.kt where the SQLiteConnectionPoolDataSource
-- is built, alongside the existing `enforceForeignKeys(true)` config). The
-- scope rules for this step forbid touching server/application, so:
-- TODO: enable WAL via app bootstrap (SQLiteConfig.setJournalMode(WAL)) when
-- Step 3 lands. See follow-up note in the migration commit message.
-- =============================================================================


-- ----------------------------------------------------------------------------
-- 1. New tables
-- ----------------------------------------------------------------------------

-- ---- setting (DB-resident configuration, plan §2.10) ----------------------
CREATE TABLE setting
(
    key           TEXT PRIMARY KEY NOT NULL,
    value         TEXT             NOT NULL,
    type          TEXT             NOT NULL CHECK (type IN ('bool', 'int', 'string', 'enum', 'duration', 'json')),
    tier          TEXT             NOT NULL CHECK (tier IN ('basic', 'advanced')),
    category      TEXT             NOT NULL,
    title         TEXT             NOT NULL,
    description   TEXT             NOT NULL,
    default_value TEXT             NOT NULL,
    constraints   TEXT,
    updated_at    BIGINT           NOT NULL
);

-- ---- job (persisted work queue, plan §2.4) --------------------------------
CREATE TABLE job
(
    id               INTEGER PRIMARY KEY, -- ROWID alias; jOOQ forces this to kotlin.Long
    stage            TEXT    NOT NULL CHECK (stage IN
                                              ('DISCOVER', 'IDENTIFY', 'ANALYZE', 'ENRICH',
                                               'REFRESH_METADATA', 'FETCH_IMAGE')),
    target_kind      TEXT    NOT NULL CHECK (target_kind IN
                                              ('LIBRARY', 'DIRECTORY', 'MEDIA_LINK', 'METADATA', 'IMAGE')),
    target_id        TEXT    NOT NULL,
    target_path      TEXT    NOT NULL,
    payload          TEXT,
    state            TEXT    NOT NULL CHECK (state IN
                                              ('PENDING', 'RUNNING', 'FAILED', 'DONE', 'CANCELLED')),
    parent_job_id    INTEGER REFERENCES job (id) ON DELETE SET NULL,
    -- root_job_id groups a scan-style command and every descendant fanned out
    -- under it (e.g. a DISCOVER plus all IDENTIFY/ANALYZE/ENRICH jobs spawned
    -- by it). Set to the job's own id if the job has no parent. Distinct from
    -- parent_job_id, which encodes HOLD-policy ordering and is sparse.
    root_job_id      INTEGER REFERENCES job (id) ON DELETE SET NULL,
    -- Lower priority runs first. Workers `claim()` orders by this column
    -- before next_attempt_at so visible work (primary images, completion of
    -- already-imported items) jumps ahead of bulk new work without changing
    -- pool sizes or stage parallelism.
    priority         INTEGER NOT NULL DEFAULT 100,
    should_cancel    INTEGER NOT NULL DEFAULT 0 CHECK (should_cancel IN (0, 1)),
    attempt_count    INTEGER NOT NULL DEFAULT 0,
    max_attempts     INTEGER NOT NULL DEFAULT 5,
    next_attempt_at  BIGINT  NOT NULL,
    claimed_at       BIGINT,
    claimed_by       TEXT,
    last_error       TEXT,
    created_at       BIGINT  NOT NULL,
    updated_at       BIGINT  NOT NULL,
    completed_at     BIGINT
);

CREATE INDEX idx_job_pickup ON job (state, next_attempt_at)
    WHERE state IN ('PENDING', 'FAILED');
CREATE INDEX idx_job_target ON job (target_kind, target_id, stage);
CREATE INDEX idx_job_path_stage ON job (target_path, stage);
CREATE INDEX idx_job_parent ON job (parent_job_id);
CREATE INDEX idx_job_root ON job (root_job_id);
-- Lets the per-scan running-count check in claim() and the broadcaster's
-- aggregate query walk an index instead of scanning the table.
CREATE INDEX idx_job_root_state ON job (root_job_id, state);
-- Pickup index aligned with the `(priority, next_attempt_at, root_job_id, id)`
-- ORDER BY in claim().
CREATE INDEX idx_job_pickup_priority ON job (priority, next_attempt_at, root_job_id, id)
    WHERE state IN ('PENDING', 'FAILED');

-- ---- job_log (append-only event trail) ------------------------------------
CREATE TABLE job_log
(
    id     INTEGER PRIMARY KEY, -- ROWID alias; jOOQ forces this to kotlin.Long
    job_id INTEGER NOT NULL REFERENCES job (id) ON DELETE CASCADE,
    at     BIGINT  NOT NULL,
    event  TEXT    NOT NULL CHECK (event IN
                                    ('CLAIMED', 'HEARTBEAT', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'RETRY',
                                     'RECOVERED', 'RECOVERED_FAILED')),
    detail TEXT
);

CREATE INDEX idx_job_log_job ON job_log (job_id, at);

-- ---- command_policy (plan §2.4 overlap rules, data-driven) ----------------
CREATE TABLE command_policy
(
    id                INTEGER PRIMARY KEY,
    incoming_command  TEXT    NOT NULL,
    running_stage     TEXT    NOT NULL,
    running_relation  TEXT    NOT NULL CHECK (running_relation IN
                                               ('SAME_TARGET', 'ANCESTOR_TARGET', 'DESCENDANT_TARGET',
                                                'SAME_SCOPE')),
    policy            TEXT    NOT NULL CHECK (policy IN
                                               ('COALESCE', 'REPLACE', 'REJECT', 'HOLD',
                                                'CANCEL_DESCENDANTS_THEN_RUN')),
    priority          INTEGER NOT NULL DEFAULT 100
);

CREATE INDEX idx_command_policy_match
    ON command_policy (incoming_command, running_stage, running_relation);

-- ---- metadata_image (replaces opaque base64-path image cache) -------------
CREATE TABLE metadata_image
(
    id           INTEGER PRIMARY KEY,
    metadata_id  TEXT    NOT NULL REFERENCES metadata (id) ON DELETE CASCADE,
    image_type   TEXT    NOT NULL,
    content_hash TEXT    NOT NULL,
    source       TEXT    NOT NULL,
    source_url   TEXT,
    width        INTEGER,
    height       INTEGER,
    bytes        BIGINT,
    mime_type    TEXT,
    fetched_at   BIGINT  NOT NULL,
    UNIQUE (metadata_id, image_type, content_hash)
);

CREATE INDEX idx_metadata_image_lookup ON metadata_image (metadata_id, image_type);

-- ---- metadata_field_source (per-field provenance, plan §2.6) --------------
CREATE TABLE metadata_field_source
(
    metadata_id TEXT    NOT NULL REFERENCES metadata (id) ON DELETE CASCADE,
    field_name  TEXT    NOT NULL,
    provider_id TEXT    NOT NULL,
    revision    INTEGER NOT NULL,
    updated_at  BIGINT  NOT NULL,
    PRIMARY KEY (metadata_id, field_name)
);


-- ----------------------------------------------------------------------------
-- 2. Additive columns on existing tables
--    SQLite forbids CHECK constraints on ALTER TABLE ADD COLUMN: enum-shaped
--    columns are validated in app code.
-- ----------------------------------------------------------------------------

-- ---- media_link ------------------------------------------------------------
-- V1 already has: metadata_id, root_metadata_id, directory_id, created_at,
-- updated_at, file_path, file_index, hash, descriptor, type, media_kind.
ALTER TABLE media_link ADD COLUMN lifecycle_state       TEXT    NOT NULL DEFAULT 'NEW';
ALTER TABLE media_link ADD COLUMN lifecycle_error       TEXT;
ALTER TABLE media_link ADD COLUMN lifecycle_updated_at  BIGINT  NOT NULL DEFAULT 0;
ALTER TABLE media_link ADD COLUMN last_seen_at          BIGINT;
ALTER TABLE media_link ADD COLUMN size_bytes            BIGINT;

-- ---- metadata --------------------------------------------------------------
-- V1 already has: created_at, updated_at.
ALTER TABLE metadata ADD COLUMN metadata_revision  INTEGER NOT NULL DEFAULT 0;
ALTER TABLE metadata ADD COLUMN last_refreshed_at  BIGINT;
ALTER TABLE metadata ADD COLUMN next_refresh_at    BIGINT;
ALTER TABLE metadata ADD COLUMN provider_id        TEXT;

-- ---- directory -------------------------------------------------------------
-- V1 already has: library_id (NOT NULL), parent_id, file_path.
-- We add denormalised rollups + scan tracking.
ALTER TABLE directory ADD COLUMN descendant_count       INTEGER NOT NULL DEFAULT 0;
ALTER TABLE directory ADD COLUMN descendant_size_bytes  BIGINT  NOT NULL DEFAULT 0;
ALTER TABLE directory ADD COLUMN last_scanned_at        BIGINT;
ALTER TABLE directory ADD COLUMN created_at             BIGINT  NOT NULL DEFAULT 0;


-- ----------------------------------------------------------------------------
-- 3. Indexes for the new pipeline reads
-- ----------------------------------------------------------------------------

CREATE INDEX idx_media_link_pending ON media_link (lifecycle_state)
    WHERE lifecycle_state IN ('NEW', 'SCANNED', 'MATCHED', 'ANALYZED', 'ENRICHED');

CREATE INDEX idx_media_link_root_metadata ON media_link (root_metadata_id, lifecycle_state);

CREATE INDEX idx_metadata_next_refresh ON metadata (next_refresh_at)
    WHERE next_refresh_at IS NOT NULL;


-- ----------------------------------------------------------------------------
-- 4. Views for the front-end (plan §2.8)
-- ----------------------------------------------------------------------------

-- library_root_summary: per root directory rollup of matched/unmatched/total
-- and total size. Roots are directories with parent_id IS NULL.
CREATE VIEW library_root_summary AS
WITH RECURSIVE descendants(root_id, dir_id) AS (
    SELECT d.id AS root_id, d.id AS dir_id
    FROM directory d
    WHERE d.parent_id IS NULL
    UNION ALL
    SELECT desc.root_id, child.id
    FROM directory child
             JOIN descendants desc ON child.parent_id = desc.dir_id
)
SELECT root.library_id                                                          AS library_id,
       root.id                                                                  AS directory_id,
       root.file_path                                                           AS path,
       lib.media_kind                                                           AS media_kind,
       CAST(COALESCE(SUM(CASE WHEN ml.metadata_id IS NOT NULL THEN 1 ELSE 0 END), 0) AS INTEGER) AS matched_count,
       CAST(COALESCE(SUM(CASE WHEN ml.metadata_id IS NULL THEN 1 ELSE 0 END), 0) AS INTEGER)     AS unmatched_count,
       CAST(COALESCE(COUNT(ml.id), 0) AS INTEGER)                                                AS total_count,
       CAST(COALESCE(SUM(ml.size_bytes), 0) AS BIGINT)                                           AS total_size_bytes
FROM directory root
         LEFT JOIN library lib ON lib.id = root.library_id
         LEFT JOIN descendants desc ON desc.root_id = root.id
         LEFT JOIN media_link ml ON ml.directory_id = desc.dir_id
WHERE root.parent_id IS NULL
GROUP BY root.id, root.library_id, root.file_path, lib.media_kind;

-- tv_episode_availability: one row per episode metadata record with its
-- primary media_link's lifecycle_state. V1 stores episodes in metadata with
-- media_type = 'TV_EPISODE'.
CREATE VIEW tv_episode_availability AS
SELECT m.id                                          AS episode_id,
       m.parent_id                                   AS season_id,
       m.root_id                                     AS show_id,
       m.title                                       AS title,
       m."index"                                     AS episode_index,
       m.parent_index                                AS season_index,
       ml.id                                         AS media_link_id,
       ml.lifecycle_state                            AS lifecycle_state,
       CASE WHEN ml.id IS NOT NULL THEN 1 ELSE 0 END AS is_available
FROM metadata m
         LEFT JOIN media_link ml ON ml.metadata_id = m.id
WHERE m.media_type = 'TV_EPISODE';

-- recent_additions: latest media_link rows joined to their metadata. V1
-- stores media_link.created_at as TEXT (ISO8601), so DESC ordering on the
-- string is correct for ISO timestamps.
CREATE VIEW recent_additions AS
SELECT ml.id              AS media_link_id,
       ml.created_at      AS added_at,
       ml.file_path       AS file_path,
       ml.media_kind      AS media_kind,
       ml.lifecycle_state AS lifecycle_state,
       m.id               AS metadata_id,
       m.title            AS title,
       m.first_available_at AS first_available_at,
       m.media_type       AS media_type
FROM media_link ml
         LEFT JOIN metadata m ON m.id = ml.metadata_id
ORDER BY ml.created_at DESC;


-- ----------------------------------------------------------------------------
-- 5. FTS5 search (plan §2.8)
--    Note: V1 already provides a `searchable_content` FTS5 table over
--    metadata.title plus triggers. The new tables here are additional, more
--    explicit FTS surfaces keyed by row id (external content tables).
-- ----------------------------------------------------------------------------

CREATE VIRTUAL TABLE metadata_fts USING fts5
(
    title,
    overview,
    content='metadata',
    content_rowid='rowid'
);

-- Sync triggers for metadata_fts. Use distinct names from V1 triggers.
CREATE TRIGGER metadata_fts_ai
    AFTER INSERT
    ON metadata
    FOR EACH ROW
BEGIN
    INSERT INTO metadata_fts(rowid, title, overview) VALUES (NEW.rowid, NEW.title, NEW.overview);
END;

CREATE TRIGGER metadata_fts_ad
    AFTER DELETE
    ON metadata
    FOR EACH ROW
BEGIN
    INSERT INTO metadata_fts(metadata_fts, rowid, title, overview)
    VALUES ('delete', OLD.rowid, OLD.title, OLD.overview);
END;

CREATE TRIGGER metadata_fts_au
    AFTER UPDATE
    ON metadata
    FOR EACH ROW
BEGIN
    INSERT INTO metadata_fts(metadata_fts, rowid, title, overview)
    VALUES ('delete', OLD.rowid, OLD.title, OLD.overview);
    INSERT INTO metadata_fts(rowid, title, overview) VALUES (NEW.rowid, NEW.title, NEW.overview);
END;

CREATE VIRTUAL TABLE media_link_fts USING fts5
(
    file_path,
    content='media_link',
    content_rowid='rowid'
);

CREATE TRIGGER media_link_fts_ai
    AFTER INSERT
    ON media_link
    FOR EACH ROW
BEGIN
    INSERT INTO media_link_fts(rowid, file_path) VALUES (NEW.rowid, NEW.file_path);
END;

CREATE TRIGGER media_link_fts_ad
    AFTER DELETE
    ON media_link
    FOR EACH ROW
BEGIN
    INSERT INTO media_link_fts(media_link_fts, rowid, file_path)
    VALUES ('delete', OLD.rowid, OLD.file_path);
END;

CREATE TRIGGER media_link_fts_au
    AFTER UPDATE
    ON media_link
    FOR EACH ROW
BEGIN
    INSERT INTO media_link_fts(media_link_fts, rowid, file_path)
    VALUES ('delete', OLD.rowid, OLD.file_path);
    INSERT INTO media_link_fts(rowid, file_path) VALUES (NEW.rowid, NEW.file_path);
END;


-- ----------------------------------------------------------------------------
-- 6. Seed: setting defaults (plan §2.10)
--    Every default key from the plan table, INSERT OR IGNORE so re-runs are
--    idempotent. updated_at = unix millis.
-- ----------------------------------------------------------------------------

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    -- Basic tier
    ('libraries.scan_on_add', 'true', 'bool', 'basic', 'libraries',
     'Scan on add', 'Whether AddLibraryRoot immediately enqueues a Discover.',
     'true', NULL, strftime('%s','now') * 1000),
    ('libraries.watch_filesystem', 'true', 'bool', 'basic', 'libraries',
     'Watch filesystem', 'Live watch via WatchService.',
     'true', NULL, strftime('%s','now') * 1000),
    ('libraries.show_unmatched', 'true', 'bool', 'basic', 'libraries',
     'Show unmatched', 'Whether to surface unmatched files on the libraries page.',
     'true', NULL, strftime('%s','now') * 1000),
    ('metadata.preferred_language', '"en"', 'string', 'basic', 'metadata',
     'Preferred language', 'Provider language hint.',
     '"en"', NULL, strftime('%s','now') * 1000),
    ('metadata.preferred_country', '"US"', 'string', 'basic', 'metadata',
     'Preferred country', 'Used for certifications / release dates.',
     '"US"', NULL, strftime('%s','now') * 1000),
    ('metadata.refresh_enabled', 'true', 'bool', 'basic', 'metadata',
     'Metadata refresh enabled', 'Master switch for the adaptive refresh scheduler.',
     'true', NULL, strftime('%s','now') * 1000),
    ('metadata.merge_policy', '"LocalOverridesRemote"', 'enum', 'basic', 'metadata',
     'Merge policy', 'Provider chain merge policy (see §2.6).',
     '"LocalOverridesRemote"',
     '{"members":["LocalOverridesRemote","FirstResponderWins"]}',
     strftime('%s','now') * 1000),
    ('images.refetch_enabled', 'true', 'bool', 'basic', 'images',
     'Image refetch enabled', 'Master switch for periodic image refresh.',
     'true', NULL, strftime('%s','now') * 1000),
    ('ui.recently_added_window', '"30d"', 'duration', 'basic', 'ui',
     'Recently added window', 'What "Recently Added" considers recent.',
     '"30d"', NULL, strftime('%s','now') * 1000),

    -- Advanced tier: workers
    ('workers.discover', '1', 'int', 'advanced', 'performance',
     'Discover workers', 'Concurrent directory walkers.',
     '1', '{"min":1,"max":32}', strftime('%s','now') * 1000),
    ('workers.identify', '4', 'int', 'advanced', 'performance',
     'Identify workers', 'Concurrent provider identify calls.',
     '4', '{"min":1,"max":32}', strftime('%s','now') * 1000),
    ('workers.analyze', '1', 'int', 'advanced', 'performance',
     'Analyze workers', 'Concurrent FFprobe analyzers.',
     '1', '{"min":1,"max":32}', strftime('%s','now') * 1000),
    ('workers.enrich', '1', 'int', 'advanced', 'performance',
     'Enrich workers', 'Concurrent enrichers.',
     '1', '{"min":1,"max":32}', strftime('%s','now') * 1000),
    ('workers.images', '4', 'int', 'advanced', 'performance',
     'Image workers', 'Concurrent image downloads.',
     '4', '{"min":1,"max":64}', strftime('%s','now') * 1000),

    -- Advanced tier: rate limits
    ('rate_limits.wire_rps', '5', 'int', 'advanced', 'performance',
     'Wire RPS', 'Wire requests per second cap.',
     '5', '{"min":1,"max":100}', strftime('%s','now') * 1000),

    -- Advanced tier: refresh cadence
    ('refresh.airing_lead_window', '"24h"', 'duration', 'advanced', 'metadata',
     'Airing lead window', 'How early before next_air_date to refresh.',
     '"24h"', NULL, strftime('%s','now') * 1000),
    ('refresh.airing_trail_window', '"6h"', 'duration', 'advanced', 'metadata',
     'Airing trail window', 'How long after next_air_date to keep refreshing.',
     '"6h"', NULL, strftime('%s','now') * 1000),
    ('refresh.unreleased_far_cadence', '"7d"', 'duration', 'advanced', 'metadata',
     'Unreleased far cadence', 'Refresh cadence > 30 days before release.',
     '"7d"', NULL, strftime('%s','now') * 1000),
    ('refresh.unreleased_near_cadence', '"1d"', 'duration', 'advanced', 'metadata',
     'Unreleased near cadence', 'Inside 30 days.',
     '"1d"', NULL, strftime('%s','now') * 1000),
    ('refresh.unreleased_imminent_cadence', '"1h"', 'duration', 'advanced', 'metadata',
     'Unreleased imminent cadence', 'Inside 24 hours.',
     '"1h"', NULL, strftime('%s','now') * 1000),
    ('refresh.released_recent_cadence', '"7d"', 'duration', 'advanced', 'metadata',
     'Released recent cadence', 'Within 90 days of release.',
     '"7d"', NULL, strftime('%s','now') * 1000),
    ('refresh.released_old_cadence', '"90d"', 'duration', 'advanced', 'metadata',
     'Released old cadence', 'After 90 days.',
     '"90d"', NULL, strftime('%s','now') * 1000),
    ('refresh.ended_cadence', '"90d"', 'duration', 'advanced', 'metadata',
     'Ended cadence', 'Ended / cancelled shows.',
     '"90d"', NULL, strftime('%s','now') * 1000),

    -- Advanced tier: image refetch
    ('images.refetch_active_cadence', '"7d"', 'duration', 'advanced', 'images',
     'Image refetch active', 'Currently-airing show images.',
     '"7d"', NULL, strftime('%s','now') * 1000),
    ('images.refetch_idle_cadence', '"90d"', 'duration', 'advanced', 'images',
     'Image refetch idle', 'Ended / old content.',
     '"90d"', NULL, strftime('%s','now') * 1000),

    -- Advanced tier: watcher / jobs / parsers / chains
    ('watcher.debounce_ms', '2000', 'int', 'advanced', 'libraries',
     'Watcher debounce ms', 'Filesystem watcher debounce.',
     '2000', '{"min":0,"max":60000}', strftime('%s','now') * 1000),
    ('jobs.max_attempts', '5', 'int', 'advanced', 'performance',
     'Job max attempts', 'Per-job retry cap.',
     '5', '{"min":1,"max":20}', strftime('%s','now') * 1000),
    ('jobs.retry_backoff', '"30s,2m,10m,1h"', 'string', 'advanced', 'performance',
     'Retry backoff', 'Backoff schedule per attempt.',
     '"30s,2m,10m,1h"', NULL, strftime('%s','now') * 1000),
    ('jobs.scan_inflight_cap', '16', 'int', 'advanced', 'performance',
     'Per-scan in-flight cap',
     'Max concurrent jobs allowed per scan across all stages. Prevents one large scan from monopolising every worker pool.',
     '16', '{"min":1,"max":256}', strftime('%s','now') * 1000),
    ('parsers.movie', '["plex","scene"]', 'json', 'advanced', 'metadata',
     'Movie parsers', 'Ordered parser pipeline.',
     '["plex","scene"]', NULL, strftime('%s','now') * 1000),
    ('parsers.tv', '["plex","anime-absolute","daily-dated"]', 'json', 'advanced', 'metadata',
     'TV parsers', 'Ordered parser pipeline.',
     '["plex","anime-absolute","daily-dated"]', NULL, strftime('%s','now') * 1000),
    ('provider_chains.movie', '["wire"]', 'json', 'advanced', 'metadata',
     'Movie provider chain', 'Ordered provider chain.',
     '["wire"]', NULL, strftime('%s','now') * 1000),
    ('provider_chains.tv', '["wire"]', 'json', 'advanced', 'metadata',
     'TV provider chain', 'Ordered provider chain.',
     '["wire"]', NULL, strftime('%s','now') * 1000);


-- ----------------------------------------------------------------------------
-- 7. Seed: command_policy rows (plan §2.4 conflict table)
-- ----------------------------------------------------------------------------

INSERT INTO command_policy (incoming_command, running_stage, running_relation, policy, priority) VALUES
    -- RescanDirectory(D) vs Discover on same target -> coalesce
    ('RescanDirectory', 'DISCOVER', 'SAME_TARGET',       'COALESCE', 100),
    -- RescanDirectory(D) vs Discover on ancestor -> reject (parent will cover)
    ('RescanDirectory', 'DISCOVER', 'ANCESTOR_TARGET',   'REJECT',   100),
    -- (queued not started case is also covered by SAME_TARGET coalesce above)

    -- Refresh on the same target while another Refresh is live -> coalesce
    -- (multiple workers asking for the same show import share one job).
    ('RefreshMetadata', 'REFRESH_METADATA', 'SAME_TARGET',       'COALESCE', 100),
    -- Refresh(Episode) under Refresh(Show, descendants) -> coalesce into broader
    ('RefreshMetadata', 'REFRESH_METADATA', 'ANCESTOR_TARGET',   'COALESCE', 100),

    -- Rematch on a media link while Identify is running -> replace running identify
    ('RematchMediaLink', 'IDENTIFY', 'SAME_TARGET',  'REPLACE', 100),

    -- Remove(Directory) atop any worker on a descendant -> cancel descendants then run
    ('RemoveLibraryRoot', 'DISCOVER',         'DESCENDANT_TARGET', 'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveLibraryRoot', 'IDENTIFY',         'DESCENDANT_TARGET', 'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveLibraryRoot', 'ANALYZE',          'DESCENDANT_TARGET', 'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveLibraryRoot', 'ENRICH',           'DESCENDANT_TARGET', 'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveLibraryRoot', 'REFRESH_METADATA', 'DESCENDANT_TARGET', 'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveLibraryRoot', 'FETCH_IMAGE',      'DESCENDANT_TARGET', 'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveMediaLink',  'IDENTIFY',          'SAME_TARGET',       'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveMediaLink',  'ANALYZE',           'SAME_TARGET',       'CANCEL_DESCENDANTS_THEN_RUN', 100),
    ('RemoveMediaLink',  'ENRICH',            'SAME_TARGET',       'CANCEL_DESCENDANTS_THEN_RUN', 100),

    -- IdentifyTarget(MediaLink) with parent Directory's Identify running -> coalesce
    ('IdentifyTarget', 'IDENTIFY', 'ANCESTOR_TARGET', 'COALESCE', 100),

    -- ANY incoming command queued under a running Discover ancestor -> hold
    ('RescanDirectory',  'DISCOVER', 'ANCESTOR_TARGET', 'HOLD', 90),
    ('IdentifyTarget',   'DISCOVER', 'ANCESTOR_TARGET', 'HOLD', 90),
    ('RematchMediaLink', 'DISCOVER', 'ANCESTOR_TARGET', 'HOLD', 90),
    ('RefreshMetadata',  'DISCOVER', 'ANCESTOR_TARGET', 'HOLD', 90),
    ('RefetchImages',    'DISCOVER', 'ANCESTOR_TARGET', 'HOLD', 90),
    ('RemoveMediaLink',  'DISCOVER', 'ANCESTOR_TARGET', 'HOLD', 90);
