-- Scans look for the folders in each folder.
CREATE INDEX idx_directory_parent ON directory (parent_id);

-- V81 looked for the name of the descriptor VIDEO, but its number is stored. So movies with a file were remembered as deleted,
-- which counts once their disk is away. Its times have no fraction, those of titles that were really deleted later do.
DELETE FROM deleted_title
WHERE length(deleted_at) = 20
  AND metadata_id IN (SELECT metadata_id FROM media_link
                      WHERE metadata_id IS NOT NULL AND descriptor = 0 AND extra_type IS NULL);
