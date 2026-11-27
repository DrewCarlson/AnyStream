-- What the name of a file and its folders tell, read by scans.
-- The kind of a bonus file like a trailer, which only has a root_metadata_id. Null for movies and episodes.
ALTER TABLE media_link ADD COLUMN extra_type TEXT;
-- The cut of a movie like "Director's Cut", null when the name doesn't tell.
ALTER TABLE media_link ADD COLUMN edition TEXT;
-- What else tells a version apart, like "Open Matte" in "Title (2010) - Open Matte.mkv".
ALTER TABLE media_link ADD COLUMN version_label TEXT;
-- When the user chose the title of the file, whatever its name says. Null when it was found automatically.
ALTER TABLE media_link ADD COLUMN chosen_at BIGINT;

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
       CAST(COUNT(COALESCE(ml.metadata_id, ml.root_metadata_id)) AS INTEGER)    AS matched_count,
       CAST(COUNT(ml.id) - COUNT(COALESCE(ml.metadata_id, ml.root_metadata_id)) AS INTEGER) AS unmatched_count,
       CAST(COUNT(ml.id) AS INTEGER)                                            AS total_count,
       CAST(COALESCE(SUM(ml.size_bytes), 0) AS BIGINT)                          AS total_size_bytes
FROM directory root
         LEFT JOIN library lib ON lib.id = root.library_id
         LEFT JOIN descendants desc ON desc.root_id = root.id
         LEFT JOIN media_link ml ON ml.directory_id = desc.dir_id AND ml.missing_since IS NULL
WHERE root.parent_id IS NULL
GROUP BY root.id, root.library_id, root.file_path, lib.media_kind;
