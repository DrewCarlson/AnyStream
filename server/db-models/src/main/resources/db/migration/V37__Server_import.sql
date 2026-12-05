-- What was taken over from another media server, so that importing again doesn't bring back what a user has changed since.
CREATE TABLE imported_state
(
    user_id     VARCHAR(24) NOT NULL,
    -- The id the other server has given itself.
    server_id   TEXT        NOT NULL,
    -- WATCHED, POSITION, WATCHLIST, RATING, or PLAYLIST: with the id of a playlist on the other server.
    kind        TEXT        NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    -- When it happened on the other server, 1970 when that isn't known.
    changed_at  TEXT        NOT NULL,
    PRIMARY KEY (user_id, server_id, kind, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
CREATE INDEX imported_state_metadata_id_idx ON imported_state (metadata_id);

CREATE TABLE imported_playlist
(
    user_id   VARCHAR(24) NOT NULL,
    server_id TEXT        NOT NULL,
    -- The id on the other server.
    remote_id TEXT        NOT NULL,
    -- Null once the user has deleted the playlist.
    list_id   VARCHAR(24),
    PRIMARY KEY (user_id, server_id, remote_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (list_id) REFERENCES user_list (id) ON DELETE SET NULL
);
CREATE INDEX imported_playlist_list_id_idx ON imported_playlist (list_id);
