-- What viewers reported. The titles are copies and their ids no references, because a report outlives titles and files.
CREATE TABLE problem_report
(
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id       VARCHAR(24) NOT NULL,
    type          TEXT        NOT NULL,
    message       TEXT        NOT NULL,
    metadata_id   VARCHAR(24) NOT NULL,
    title         TEXT        NOT NULL,
    show_title    TEXT,
    season        INTEGER,
    episode       INTEGER,
    -- Null when the report is about the title.
    media_link_id VARCHAR(24),
    file_path     TEXT,
    position_ms   BIGINT,
    -- How the file was played, null when it wasn't playing.
    method        TEXT,
    -- Why it wasn't the original file, separated by commas.
    reasons       TEXT,
    device        TEXT,
    client        TEXT,
    created_at    TEXT        NOT NULL,
    answer        TEXT,
    -- Null while the report is open.
    closed_at     TEXT,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

CREATE INDEX idx_problem_report_user ON problem_report (user_id, id);
CREATE INDEX idx_problem_report_open ON problem_report (id) WHERE closed_at IS NULL;

-- The shows of which users see new episodes.
CREATE TABLE show_follow
(
    user_id      VARCHAR(24) NOT NULL,
    show_id      VARCHAR(24) NOT NULL,
    -- What the user chose, null when they only watched an episode.
    is_following BOOLEAN,
    -- Milliseconds, episodes from before aren't new.
    since_at     BIGINT      NOT NULL,
    PRIMARY KEY (user_id, show_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (show_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_show_follow_show ON show_follow (show_id);

-- Users without a row follow what they watch and have seen nothing.
CREATE TABLE new_episodes_state
(
    user_id         VARCHAR(24) PRIMARY KEY NOT NULL,
    -- Whether shows are followed because an episode was watched.
    follows_watched BOOLEAN                 NOT NULL,
    -- Milliseconds, the newest episode that the user has seen in the list.
    seen_at         BIGINT                  NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

-- Finds the files that arrived last.
CREATE INDEX idx_media_link_show_ready ON media_link (root_metadata_id, first_ready_at);

-- From now on, or everything of the last weeks would be new.
INSERT INTO show_follow (user_id, show_id, since_at)
SELECT DISTINCT watched_media.user_id, metadata.root_id, strftime('%s', 'now') * 1000
FROM watched_media
         JOIN metadata ON metadata.id = watched_media.metadata_id
         JOIN metadata show ON show.id = metadata.root_id
WHERE metadata.media_type = 'TV_EPISODE';

CREATE TRIGGER watched_media_follow_show
    AFTER INSERT
    ON watched_media
BEGIN
    INSERT INTO show_follow (user_id, show_id, since_at)
    SELECT NEW.user_id, episode.root_id, strftime('%s', 'now') * 1000
    FROM metadata episode
             JOIN metadata show ON show.id = episode.root_id
    WHERE episode.id = NEW.metadata_id
      AND episode.media_type = 'TV_EPISODE'
      AND NOT EXISTS (SELECT 1 FROM show_follow WHERE user_id = NEW.user_id AND show_id = episode.root_id);
END;
