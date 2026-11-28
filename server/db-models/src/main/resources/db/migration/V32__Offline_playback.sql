-- What was played without a connection, so that devices can send it again without adding it to the history twice.
CREATE TABLE offline_playback
(
    user_id       VARCHAR(24) NOT NULL,
    media_link_id VARCHAR(24) NOT NULL,
    -- As the device sent them, its clock can be wrong.
    started_at    TEXT        NOT NULL,
    updated_at    TEXT        NOT NULL,
    -- Null when it was too short for the history. The entry can have been deleted since.
    history_id    INTEGER,
    PRIMARY KEY (user_id, media_link_id, started_at),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

-- When users removed positions, which must not come back with older ones that devices send later.
CREATE TABLE forgotten_position
(
    user_id      VARCHAR(24) NOT NULL,
    metadata_id  VARCHAR(24) NOT NULL,
    forgotten_at TEXT        NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- What devices send later belongs between older entries.
CREATE INDEX idx_playback_history_user_started ON playback_history (user_id, started_at, id);
DROP INDEX idx_playback_history_user;
