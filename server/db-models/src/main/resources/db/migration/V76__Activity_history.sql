-- Finished work, one entry for everything that was done in a row.
CREATE TABLE activity_history
(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    kind         TEXT    NOT NULL,
    name         TEXT,
    library_name TEXT,
    result       TEXT    NOT NULL,
    done         INTEGER NOT NULL DEFAULT 0,
    added        INTEGER NOT NULL DEFAULT 0,
    updated      INTEGER NOT NULL DEFAULT 0,
    removed      INTEGER NOT NULL DEFAULT 0,
    failed       INTEGER NOT NULL DEFAULT 0,
    started_at   BIGINT  NOT NULL,
    finished_at  BIGINT  NOT NULL
);

-- Files of which previews, intros and credits or the loudness couldn't be prepared.
CREATE TABLE background_failure
(
    kind          TEXT    NOT NULL,
    media_link_id TEXT    NOT NULL REFERENCES media_link (id) ON DELETE CASCADE,
    file_version  TEXT,
    message       TEXT,
    failed_at     BIGINT  NOT NULL,
    PRIMARY KEY (kind, media_link_id)
);

CREATE INDEX background_failure_media_link_id ON background_failure (media_link_id);
