-- The time of the file on disk in milliseconds, null until a scan sees the file.
ALTER TABLE media_link ADD COLUMN modified_at BIGINT;
-- When a scan noticed that the file is gone, null while it exists.
ALTER TABLE media_link ADD COLUMN missing_since BIGINT;
-- When the file got a name that could be the one of another title, null once that was looked up.
ALTER TABLE media_link ADD COLUMN renamed_at BIGINT;

CREATE INDEX idx_media_link_missing ON media_link (missing_since) WHERE missing_since IS NOT NULL;
-- Finds moved files.
CREATE INDEX idx_media_link_version ON media_link (size_bytes, modified_at);

-- Whether the directory was seen on another disk than its parent, or library folders on another one than the system.
-- Once that isn't the case anymore, the disk is disconnected.
ALTER TABLE directory ADD COLUMN is_mounted BOOLEAN NOT NULL DEFAULT 0;

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('libraries.trash_days', '30', 'int', 'basic', 'libraries',
     'Days to keep missing files', 'Files that disappear from the disk are hidden. Their entries and playback positions are removed after this many days, 0 to keep them until you remove them.',
     '30', '{"min":0,"max":3650}', strftime('%s','now') * 1000),
    ('libraries.scan_interval', '"24h"', 'duration', 'basic', 'libraries',
     'Scan interval', 'How often all folders are scanned for changes that were not noticed, like "12h" or "7d", "0" to turn it off.',
     '"24h"', NULL, strftime('%s','now') * 1000);

DROP VIEW library_root_summary;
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
       CAST(COUNT(ml.metadata_id) AS INTEGER)                                   AS matched_count,
       CAST(COUNT(ml.id) - COUNT(ml.metadata_id) AS INTEGER)                    AS unmatched_count,
       CAST(COUNT(ml.id) AS INTEGER)                                            AS total_count,
       CAST(COALESCE(SUM(ml.size_bytes), 0) AS BIGINT)                          AS total_size_bytes
FROM directory root
         LEFT JOIN library lib ON lib.id = root.library_id
         LEFT JOIN descendants desc ON desc.root_id = root.id
         LEFT JOIN media_link ml ON ml.directory_id = desc.dir_id AND ml.missing_since IS NULL
WHERE root.parent_id IS NULL
GROUP BY root.id, root.library_id, root.file_path, lib.media_kind;

DROP VIEW tv_episode_availability;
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
         LEFT JOIN media_link ml ON ml.metadata_id = m.id AND ml.missing_since IS NULL
WHERE m.media_type = 'TV_EPISODE';

DROP VIEW recent_additions;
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
WHERE ml.missing_since IS NULL
ORDER BY ml.created_at DESC;
