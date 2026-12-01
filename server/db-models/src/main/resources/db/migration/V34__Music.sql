-- Artists, albums and tracks are metadata: a track belongs to its album, which is the title that access is limited by,
-- and an album has its artist as parent. The original title of albums and tracks is the name of their artist.
CREATE TABLE music_title
(
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    -- What the title is recognized by, from the names in the tags.
    key         TEXT                    NOT NULL UNIQUE,
    -- The path and version of the file that the cover of an album was read from.
    cover       TEXT,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE TABLE music_file
(
    media_link_id VARCHAR(24) PRIMARY KEY NOT NULL,
    -- Of the album, without the folders for its discs.
    folder        TEXT                    NOT NULL,
    album         TEXT                    NOT NULL,
    -- Null when the tags name the artist of the album, otherwise all files of the album decide about it.
    artist        TEXT,
    album_artist  TEXT                    NOT NULL,
    tags          TEXT                    NOT NULL,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

CREATE INDEX idx_music_file_album ON music_file (folder, album, artist, album_artist);

-- Files of music libraries were not supported before, the next scan reads them.
UPDATE media_link
SET lifecycle_state = 'NEW'
WHERE media_kind = 'MUSIC'
  AND descriptor = 'AUDIO'
  AND metadata_id IS NULL;
