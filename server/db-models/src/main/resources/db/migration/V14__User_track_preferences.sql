CREATE TABLE user_track_preferences
(
    user_id     VARCHAR(24) PRIMARY KEY NOT NULL,
    preferences TEXT                    NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

CREATE TABLE user_title_tracks
(
    user_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    tracks      TEXT        NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
