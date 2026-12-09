-- A book is one row of metadata that all of its files are linked to. Its original title are the names of the authors.
CREATE TABLE audiobook_title
(
    metadata_id     VARCHAR(24) PRIMARY KEY NOT NULL,
    -- What the book is recognized by, from its folder and title.
    key             TEXT                    NOT NULL UNIQUE,
    -- JSON lists of names.
    authors         TEXT                    NOT NULL,
    narrators       TEXT                    NOT NULL,
    series          TEXT,
    -- Such as 2 or 2.5.
    series_part     TEXT,
    -- The path and version of the file that the cover was read from.
    cover           TEXT,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE TABLE audiobook_file
(
    media_link_id VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The order of the files in their book, from 0.
    place         INTEGER                 NOT NULL,
    duration_ms   BIGINT                  NOT NULL,
    tags          TEXT                    NOT NULL,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

CREATE TABLE audiobook_state
(
    user_id       VARCHAR(24) NOT NULL,
    metadata_id   VARCHAR(24) NOT NULL,
    -- The file that was played last, null while the book isn't started.
    media_link_id VARCHAR(24),
    -- In that file.
    position      TEXT        NOT NULL,
    -- In percent.
    speed         INTEGER     NOT NULL,
    updated_at    TEXT        NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE SET NULL
);

CREATE INDEX idx_audiobook_state_file ON audiobook_state (media_link_id);

-- New servers start with this library.
INSERT INTO library (id, media_kind, name)
SELECT lower(hex(randomblob(12))), 'AUDIOBOOK', 'Audiobooks'
WHERE EXISTS (SELECT 1 FROM library)
  AND NOT EXISTS (SELECT 1 FROM library WHERE media_kind = 'AUDIOBOOK');

-- Files of these libraries were not supported before, the next scan reads them.
UPDATE media_link
SET lifecycle_state = 'NEW'
WHERE media_kind = 'AUDIOBOOK'
  AND descriptor = 'AUDIO'
  AND metadata_id IS NULL;
