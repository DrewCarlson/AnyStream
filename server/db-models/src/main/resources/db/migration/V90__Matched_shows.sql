-- Whether only the show of the file was chosen, so that its name still tells the episode.
ALTER TABLE media_link ADD COLUMN is_number_from_name BOOLEAN;
ALTER TABLE recycled_file ADD COLUMN is_number_from_name BOOLEAN;

-- Who has watched the episodes of files that are matched with another show, until they have their new ones.
CREATE TABLE kept_watched
(
    media_link_id VARCHAR(24) NOT NULL,
    position      INTEGER     NOT NULL,
    user_id       VARCHAR(24) NOT NULL,
    watched_at    TEXT        NOT NULL,
    -- How many episodes the file had.
    episode_count INTEGER     NOT NULL,
    PRIMARY KEY (media_link_id, position, user_id),
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

CREATE INDEX idx_kept_watched_user ON kept_watched (user_id);
