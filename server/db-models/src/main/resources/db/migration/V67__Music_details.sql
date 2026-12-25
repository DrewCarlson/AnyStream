-- What was found online about an album or artist. It only fills the gaps of what the files tell.
CREATE TABLE music_details
(
    metadata_id    VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The release id, title and artist that were looked for. After a change the title is searched again.
    looked_up      TEXT                    NOT NULL,
    -- Of the release group or artist, null when nothing was found.
    musicbrainz_id TEXT,
    -- Of an album with only one artist.
    artist_id      TEXT,
    description    TEXT,
    year           INTEGER,
    -- A JSON list of names.
    genres         TEXT                    NOT NULL,
    -- Has to be shown with the picture, null when nobody has to be named.
    picture_credit TEXT,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES ('music.look_up_details', 'false', 'bool', 'basic', 'libraries',
        'Look up music online',
        'Gets missing covers, genres and years from AnyStream''s metadata service, which receives the names of your albums and their artists.',
        'false', NULL, strftime('%s','now') * 1000);

-- Whoever turned on books.look_up_details only agreed to ask Open Library.
INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES ('books.use_metadata_service', 'false', 'bool', 'basic', 'libraries',
        'Use AnyStream''s metadata service for books',
        'When books are looked up online, AnyStream''s metadata service is asked before Open Library. It receives the titles, authors and ISBNs of your books and audiobooks.',
        'false', NULL, strftime('%s','now') * 1000);
