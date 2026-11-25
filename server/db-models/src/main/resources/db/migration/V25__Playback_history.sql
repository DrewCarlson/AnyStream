-- What users played. The titles are copies and their ids no references, because the history outlives titles and files.
CREATE TABLE playback_history
(
    -- Never used again, a player can still add to an entry that was deleted.
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id       VARCHAR(24) NOT NULL,
    media_link_id VARCHAR(24) NOT NULL,
    -- A movie, or the first episode in the file.
    metadata_id   VARCHAR(24) NOT NULL,
    show_id       VARCHAR(24),
    title         TEXT        NOT NULL,
    show_title    TEXT,
    season        INTEGER,
    episode       INTEGER,
    -- Only for files with several episodes.
    last_episode  INTEGER,
    started_at    TEXT        NOT NULL,
    -- How long it was playing, without pauses and what was skipped.
    watched_ms    BIGINT      NOT NULL,
    is_complete   BOOLEAN     NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

CREATE INDEX idx_playback_history_user ON playback_history (user_id, id);
CREATE INDEX idx_playback_history_file ON playback_history (media_link_id);
CREATE INDEX idx_playback_history_started ON playback_history (started_at);
