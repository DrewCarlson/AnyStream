CREATE TABLE user_identity
(
    issuer     TEXT        NOT NULL,
    subject    TEXT        NOT NULL,
    user_id    VARCHAR(24) NOT NULL,
    created_at TEXT        NOT NULL,
    PRIMARY KEY (issuer, subject),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

CREATE INDEX idx_user_identity_user ON user_identity (user_id);
