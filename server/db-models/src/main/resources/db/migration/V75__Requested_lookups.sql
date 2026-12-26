-- Books, albums and artists that a user wants to have looked up, until there was an answer. They are looked up again even
-- when that isn't done for the others.
CREATE TABLE requested_lookup
(
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- Some of these were found while a source of the metadata service was busy, and would only be asked for again after months.
UPDATE metadata
SET next_refresh_at = 0
WHERE id IN (SELECT metadata_id FROM music_details WHERE musicbrainz_id IS NOT NULL AND (genres = '[]' OR description IS NULL))
   OR id IN (SELECT metadata_id FROM book_details WHERE work_id IS NOT NULL AND (genres = '[]' OR description IS NULL))
   OR (id IN (SELECT metadata_id FROM music_details WHERE musicbrainz_id IS NOT NULL
              UNION
              SELECT metadata_id FROM book_details WHERE work_id IS NOT NULL)
    AND id NOT IN (SELECT metadata_id FROM metadata_image WHERE image_type = 'POSTER'));

UPDATE setting
SET description = 'Gets missing covers, genres and years of albums, and photos and biographies of artists, from AnyStream''s metadata service, which receives the names of your albums and their artists.'
WHERE key = 'music.look_up_details';
