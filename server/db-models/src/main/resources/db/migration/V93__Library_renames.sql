-- One row per approved dependency group. A pending row survives an interrupted disk operation.
CREATE TABLE library_rename (
    token TEXT PRIMARY KEY NOT NULL,
    owner TEXT NOT NULL,
    started BIGINT NOT NULL,
    manifest TEXT NOT NULL,
    committed BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX library_rename_history ON library_rename(owner, started);

-- Retain the first stem only for this generation of the media file.
CREATE TABLE original_file_name (
    media_link_id VARCHAR(24) PRIMARY KEY NOT NULL REFERENCES media_link(id) ON DELETE CASCADE,
    stem TEXT NOT NULL,
    file_identity TEXT NOT NULL
);
