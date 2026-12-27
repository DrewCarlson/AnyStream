-- From here on every entry tells how it was played. Null for older ones, nothing else knows it anymore.
ALTER TABLE playback_history ADD COLUMN ended_at TEXT;
ALTER TABLE playback_history ADD COLUMN device TEXT;
-- The kind of app, such as Android TV or Web.
ALTER TABLE playback_history ADD COLUMN client TEXT;
ALTER TABLE playback_history ADD COLUMN is_remote BOOLEAN;
-- The most demanding one when it changed on the way, with its reasons separated by commas and the height of the picture.
ALTER TABLE playback_history ADD COLUMN method TEXT;
ALTER TABLE playback_history ADD COLUMN reasons TEXT;
ALTER TABLE playback_history ADD COLUMN height INTEGER;
-- A copy, the entry outlives the library.
ALTER TABLE playback_history ADD COLUMN library_id VARCHAR(24);

UPDATE playback_history
SET library_id = (SELECT directory.library_id
                  FROM media_link
                           JOIN directory ON directory.id = media_link.directory_id
                  WHERE media_link.id = playback_history.media_link_id);

ALTER TABLE music_listen ADD COLUMN device TEXT;
ALTER TABLE music_listen ADD COLUMN client TEXT;

-- Only for the user, like music_listen.
CREATE TABLE audiobook_listen
(
    -- Never used again, a player can still add to a listen that was deleted.
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    started_at  TEXT        NOT NULL,
    ended_at    TEXT        NOT NULL,
    -- Without pauses and what was skipped.
    listened_ms BIGINT      NOT NULL,
    device      TEXT,
    client      TEXT,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_audiobook_listen_user ON audiobook_listen (user_id, started_at);
CREATE INDEX idx_audiobook_listen_metadata ON audiobook_listen (metadata_id);

-- False once the user has removed it from the history. The row stays, so that importing again doesn't bring it back.
ALTER TABLE imported_state ADD COLUMN is_in_history BOOLEAN NOT NULL DEFAULT TRUE;
