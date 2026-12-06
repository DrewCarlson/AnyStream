-- Users who enter a code after their password. Without a row the password is enough.
CREATE TABLE user_two_step
(
    user_id   VARCHAR(24) PRIMARY KEY NOT NULL,
    -- In base32. The server computes the codes itself, so it can't be a hash.
    secret    TEXT                    NOT NULL,
    -- The time step of the last used code. Codes up to it are no longer accepted.
    last_step BIGINT                  NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

-- Each replaces one code when the device is lost, and is deleted when it was used.
CREATE TABLE user_recovery_code
(
    user_id   VARCHAR(24) NOT NULL,
    code_hash TEXT        NOT NULL,
    PRIMARY KEY (user_id, code_hash),
    FOREIGN KEY (user_id) REFERENCES user_two_step (user_id) ON DELETE CASCADE
);
