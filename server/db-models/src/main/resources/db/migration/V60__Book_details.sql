-- What Open Library tells about a book or audiobook. It only fills the gaps of what the files tell.
CREATE TABLE book_details
(
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The ISBN, title and author that were looked for. After a change the book is looked up again.
    looked_up   TEXT                    NOT NULL,
    -- Null when nothing was found.
    work_id     TEXT,
    description TEXT,
    year        INTEGER,
    -- A JSON list of names.
    genres      TEXT                    NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE TABLE book_author
(
    -- Of Open Library, like OL23919A.
    id         VARCHAR(24) PRIMARY KEY NOT NULL,
    name       TEXT                    NOT NULL,
    biography  TEXT                    NOT NULL,
    -- The number of the stored picture, null when there is none.
    picture_id INTEGER,
    loaded_at  TEXT                    NOT NULL
);

CREATE TABLE book_details_author
(
    metadata_id VARCHAR(24) NOT NULL,
    author_id   VARCHAR(24) NOT NULL,
    -- From 0.
    place       INTEGER     NOT NULL,
    PRIMARY KEY (metadata_id, author_id),
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE,
    FOREIGN KEY (author_id) REFERENCES book_author (id) ON DELETE CASCADE
);

CREATE INDEX idx_book_details_author_author ON book_details_author (author_id);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES ('books.look_up_details', 'false', 'bool', 'basic', 'libraries',
        'Look up books online',
        'Ask Open Library for what the files of books and audiobooks don''t tell. It gets their titles, authors and ISBNs.',
        'false', NULL, strftime('%s','now') * 1000);
