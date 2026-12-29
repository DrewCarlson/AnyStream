-- Users who are asked to join the household of another one.
CREATE TABLE household_request
(
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    -- Who asks, and whose household it is.
    owner_id   VARCHAR(24) NOT NULL,
    user_id    VARCHAR(24) NOT NULL,
    -- OPEN, ACCEPTED, DECLINED, WITHDRAWN or ENDED. An open one also ends by its age.
    state      TEXT        NOT NULL,
    created_at TEXT        NOT NULL,
    decided_at TEXT,
    FOREIGN KEY (owner_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
CREATE UNIQUE INDEX household_request_open ON household_request (owner_id, user_id) WHERE state = 'OPEN';
CREATE INDEX household_request_user ON household_request (user_id);

-- Whose requests a user doesn't get. The one who asks isn't told.
CREATE TABLE household_block
(
    user_id         VARCHAR(24) NOT NULL,
    blocked_user_id VARCHAR(24) NOT NULL,
    created_at      TEXT        NOT NULL,
    PRIMARY KEY (user_id, blocked_user_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (blocked_user_id) REFERENCES user (id) ON DELETE CASCADE
);
CREATE INDEX household_block_blocked_user ON household_block (blocked_user_id);

-- Users without a row can be found.
CREATE TABLE user_privacy
(
    user_id      VARCHAR(24) PRIMARY KEY NOT NULL,
    can_be_found BOOLEAN                 NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
