-- Files that are converted for a download, each for one device. They are named by the id and deleted afterwards.
CREATE TABLE download_conversion
(
    -- Never used again, so parts of different files can't be mixed on the device.
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id       VARCHAR(24) NOT NULL,
    -- Made up by the device.
    order_id      TEXT        NOT NULL,
    media_link_id VARCHAR(24) NOT NULL,
    -- The version of the original.
    file_version  TEXT        NOT NULL,
    height        INTEGER     NOT NULL,
    -- In bits per second.
    bitrate       INTEGER     NOT NULL,
    -- Of the converted file, null until there is one.
    size_bytes    BIGINT,
    -- Why it can't be converted.
    problem       TEXT,
    -- When the device asked for it last.
    used_at       TEXT        NOT NULL,
    UNIQUE (user_id, order_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('downloads.max_gb', '50', 'int', 'basic', 'streaming',
     'Space for converted downloads', 'The most GB that files may use while devices haven''t downloaded them yet, 0 for no limit.',
     '50', '{"min":0,"max":1000000}', strftime('%s','now') * 1000);
