ALTER TABLE metadata ADD COLUMN sort_title TEXT;

-- A locked field keeps what a user entered. The value of the provider is remembered until the field is unlocked.
ALTER TABLE metadata_field_source ADD COLUMN locked BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE metadata_field_source ADD COLUMN provider_value TEXT;

-- Fields have one name for all kinds of titles.
UPDATE metadata_field_source SET field_name = 'release_date' WHERE field_name = 'first_air_date';
UPDATE metadata_field_source SET field_name = 'content_rating' WHERE field_name = 'certification';

-- The picture that a user chose. Without one it is the one next to the files, or the newest of the provider.
ALTER TABLE metadata_image ADD COLUMN selected BOOLEAN NOT NULL DEFAULT FALSE;

-- The file next to the media that has this picture, and when it was read. A provider can have the same one.
ALTER TABLE metadata_image ADD COLUMN local_path TEXT;
ALTER TABLE metadata_image ADD COLUMN local_read_at BIGINT;
CREATE INDEX idx_metadata_image_local_path ON metadata_image (local_path);
