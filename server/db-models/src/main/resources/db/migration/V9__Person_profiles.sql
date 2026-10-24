ALTER TABLE tag ADD COLUMN profile_image_url TEXT;

CREATE INDEX idx_tag_identity ON tag (type, tmdb_id);
CREATE INDEX idx_metadata_credit_metadata ON metadata_credit (metadata_id);

UPDATE metadata
SET next_refresh_at = 0
WHERE parent_id IS NULL AND remote_id IS NOT NULL
  AND media_type IN ('MOVIE', 'TV_SHOW');
