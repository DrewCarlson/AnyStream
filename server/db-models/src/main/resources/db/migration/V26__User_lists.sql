-- What users put together themselves. The list without a name is the watchlist, all others are playlists.
CREATE TABLE user_list
(
    id         VARCHAR(24) PRIMARY KEY NOT NULL,
    user_id    VARCHAR(24)             NOT NULL,
    name       TEXT,
    created_at TEXT                    NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
CREATE INDEX user_list_user_id_idx ON user_list (user_id);
CREATE UNIQUE INDEX user_list_watchlist_idx ON user_list (user_id) WHERE name IS NULL;

-- A title is in a list only once. It stays there while its files are missing.
CREATE TABLE user_list_item
(
    list_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    position    INTEGER     NOT NULL,
    PRIMARY KEY (list_id, metadata_id),
    FOREIGN KEY (list_id) REFERENCES user_list (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
CREATE INDEX user_list_item_metadata_id_idx ON user_list_item (metadata_id);
