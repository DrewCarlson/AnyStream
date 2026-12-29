-- The titles and files that finished work was about.
CREATE TABLE activity_history_item
(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    history_id   INTEGER NOT NULL REFERENCES activity_history (id) ON DELETE CASCADE,
    title        TEXT    NOT NULL,
    detail       TEXT,
    file_name    TEXT,
    media_kind   TEXT,
    library_name TEXT,
    state        TEXT    NOT NULL,
    problem      TEXT,
    message      TEXT,
    finished_at  BIGINT  NOT NULL
);

CREATE INDEX activity_history_item_history_id ON activity_history_item (history_id);
