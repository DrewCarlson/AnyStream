-- Shows that a user removed from "next up", until they watch something of it again.
CREATE TABLE hidden_next_up
(
    user_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    hidden_at   TEXT        NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_playback_state_user ON playback_state (user_id, metadata_id);
CREATE INDEX idx_metadata_root ON metadata (root_id);
CREATE INDEX idx_metadata_parent ON metadata (parent_id);
CREATE INDEX idx_media_link_metadata ON media_link (metadata_id);
