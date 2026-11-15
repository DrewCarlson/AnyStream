CREATE TABLE watched_media
(
    user_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    watched_at  TEXT        NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
