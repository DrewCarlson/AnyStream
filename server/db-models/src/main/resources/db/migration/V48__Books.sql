-- Books and comics are metadata: the original title is the name of the author and the index is the number in the series.
CREATE TABLE book_title
(
    metadata_id   VARCHAR(24) PRIMARY KEY NOT NULL,
    -- What the book is recognized by, from its names. Other files of it have the same.
    key           TEXT                    NOT NULL UNIQUE,
    series        TEXT,
    -- As it is written, like 1.5.
    series_number TEXT,
    -- The path and version of the file that the cover was read from.
    cover         TEXT,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_book_title_series ON book_title (series);

CREATE TABLE book_link
(
    media_link_id VARCHAR(24) PRIMARY KEY NOT NULL,
    info          TEXT                    NOT NULL,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

-- Where users continue to read. The part of the book is kept when the file is gone.
CREATE TABLE reading_state
(
    user_id       VARCHAR(24)             NOT NULL,
    metadata_id   VARCHAR(24)             NOT NULL,
    media_link_id VARCHAR(24),
    -- The page or chapter, from 0.
    position      INTEGER                 NOT NULL,
    -- How much of the chapter is read, from 0 to 1.
    part          DOUBLE                  NOT NULL,
    -- How much of the book is read, from 0 to 1.
    progress      DOUBLE                  NOT NULL,
    is_finished   BOOLEAN                 NOT NULL,
    updated_at    TEXT                    NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE SET NULL
);

CREATE INDEX idx_reading_state_updated ON reading_state (user_id, updated_at);

-- New servers get this library with the others.
INSERT INTO library (id, media_kind, name)
SELECT lower(hex(randomblob(12))), 'BOOK', 'Books'
WHERE EXISTS (SELECT 1 FROM library)
  AND NOT EXISTS (SELECT 1 FROM library WHERE media_kind = 'BOOK');
