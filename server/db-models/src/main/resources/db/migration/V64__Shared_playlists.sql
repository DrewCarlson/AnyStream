-- Who else sees a playlist of a user, and whether they may also change its titles.
CREATE TABLE user_list_share
(
    list_id    VARCHAR(24) NOT NULL,
    user_id    VARCHAR(24) NOT NULL,
    can_edit   BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at TEXT        NOT NULL,
    PRIMARY KEY (list_id, user_id),
    FOREIGN KEY (list_id) REFERENCES user_list (id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
CREATE INDEX user_list_share_user_id_idx ON user_list_share (user_id);
