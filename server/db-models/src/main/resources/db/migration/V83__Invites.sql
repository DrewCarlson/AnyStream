ALTER TABLE invite_code ADD COLUMN name TEXT;
-- Null for any number.
ALTER TABLE invite_code ADD COLUMN max_uses INTEGER DEFAULT 1;
-- Also counts accounts that were deleted.
ALTER TABLE invite_code ADD COLUMN use_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE invite_code ADD COLUMN created_at TEXT;
ALTER TABLE invite_code ADD COLUMN ended_at TEXT;

-- Who created an account with it.
CREATE TABLE invite_use
(
    secret  VARCHAR(255) NOT NULL,
    user_id VARCHAR(24)  NOT NULL,
    used_at TEXT         NOT NULL,
    PRIMARY KEY (secret, user_id),
    FOREIGN KEY (secret) REFERENCES invite_code (secret) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
CREATE INDEX idx_invite_use_user ON invite_use (user_id);
