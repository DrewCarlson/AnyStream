-- Files that are converted before somebody plays them. The converted files are named by the id and aren't media links,
-- so they never appear as versions in the library.
CREATE TABLE prepared_version
(
    -- Never used again, otherwise a file that is still to be deleted could belong to another title.
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    media_link_id VARCHAR(24) NOT NULL,
    height        INTEGER     NOT NULL,
    -- In bits per second.
    bitrate       INTEGER     NOT NULL,
    state         TEXT        NOT NULL,
    -- The version of the original, only while there is a converted file.
    file_version  TEXT,
    size_bytes    BIGINT,
    problem       TEXT,
    UNIQUE (media_link_id, height, bitrate),
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

CREATE INDEX idx_prepared_version_state ON prepared_version (state, id);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('prepared.start_hour', '0', 'int', 'basic', 'streaming',
     'Prepare versions from', 'The hour from which versions are prepared, in the time of the server. The same start and end mean all day.',
     '0', '{"min":0,"max":23}', strftime('%s','now') * 1000),
    ('prepared.end_hour', '0', 'int', 'basic', 'streaming',
     'Prepare versions until', 'The hour until which versions are prepared, in the time of the server.',
     '0', '{"min":0,"max":23}', strftime('%s','now') * 1000),
    ('prepared.max_gb', '100', 'int', 'basic', 'streaming',
     'Space for prepared versions', 'The most GB that all prepared versions may use together, 0 for no limit.',
     '100', '{"min":0,"max":1000000}', strftime('%s','now') * 1000);
