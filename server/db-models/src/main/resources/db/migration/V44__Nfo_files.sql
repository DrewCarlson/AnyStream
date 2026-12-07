-- What the NFO file next to the media says about a title. It comes before what the provider says.
CREATE TABLE metadata_nfo
(
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    file_path   TEXT                    NOT NULL,
    size_bytes  BIGINT                  NOT NULL,
    modified_at BIGINT                  NOT NULL,
    content     TEXT                    NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
CREATE INDEX idx_metadata_nfo_file_path ON metadata_nfo (file_path);

-- The libraries whose titles are written to NFO files.
CREATE TABLE library_nfo
(
    library_id VARCHAR(24) PRIMARY KEY NOT NULL,
    FOREIGN KEY (library_id) REFERENCES library (id) ON DELETE CASCADE
);
