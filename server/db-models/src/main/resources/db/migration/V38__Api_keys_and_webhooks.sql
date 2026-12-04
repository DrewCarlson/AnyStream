-- What programs of a user sign in with.
CREATE TABLE api_key
(
    id           VARCHAR(24) PRIMARY KEY NOT NULL,
    user_id      VARCHAR(24)             NOT NULL,
    name         TEXT                    NOT NULL,
    -- Only the SHA-256 hash, a key is random and long enough for that.
    key_hash     TEXT                    NOT NULL UNIQUE,
    -- What the user could do when they created it. Later they can have less, but the key never gets more.
    permissions  TEXT                    NOT NULL,
    is_read_only BOOLEAN                 NOT NULL,
    created_at   TEXT                    NOT NULL,
    -- Null when it never expires.
    expires_at   TEXT,
    last_used_at TEXT,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
CREATE INDEX idx_api_key_user ON api_key (user_id);

-- Addresses that are told when something happens.
CREATE TABLE webhook
(
    id           VARCHAR(24) PRIMARY KEY NOT NULL,
    name         TEXT                    NOT NULL,
    url          TEXT                    NOT NULL,
    -- Signs what is sent, so it can't be a hash.
    secret       TEXT                    NOT NULL,
    -- The names of the events as a JSON array.
    events       TEXT                    NOT NULL,
    is_enabled   BOOLEAN                 NOT NULL,
    created_at   TEXT                    NOT NULL,
    -- How many events in a row could not be delivered.
    failures     INTEGER                 NOT NULL DEFAULT 0,
    -- The result of the last attempt, the problem is null when it worked.
    last_sent_at TEXT,
    last_event   TEXT,
    last_problem TEXT
);

-- Finds new files among all others.
CREATE INDEX idx_media_link_first_ready ON media_link (first_ready_at);
