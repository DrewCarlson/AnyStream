-- The tracks that users have listened to, apart from the history that administrators see.
CREATE TABLE music_listen
(
    -- Never used again, a player can still add to a listen that was deleted.
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    started_at  TEXT        NOT NULL,
    -- Without pauses and what was skipped.
    listened_ms BIGINT      NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_music_listen_user ON music_listen (user_id, started_at);
CREATE INDEX idx_music_listen_track ON music_listen (metadata_id);
