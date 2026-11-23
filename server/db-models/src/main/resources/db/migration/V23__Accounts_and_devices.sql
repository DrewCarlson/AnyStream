ALTER TABLE user ADD COLUMN disabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE user ADD COLUMN last_login_at TEXT;
-- An administrator chose the permissions, so the groups of the OIDC provider no longer do.
ALTER TABLE user ADD COLUMN permissions_managed BOOLEAN NOT NULL DEFAULT FALSE;
-- Raised by changes that end all sessions, so logins that began before don't create another one.
ALTER TABLE user ADD COLUMN login_version INTEGER NOT NULL DEFAULT 0;

-- Null for invites from before, which never expire.
ALTER TABLE invite_code ADD COLUMN expires_at TEXT;
-- Who isn't an administrator any more could use them to become one again.
DELETE FROM invite_code
WHERE permissions LIKE '%"anystream.models.Permission.Global"%'
  AND created_by_user_id NOT IN (
    SELECT user_id FROM user_permission WHERE value LIKE '%"anystream.models.Permission.Global"%'
);

-- Whether the provider made the user of a linked account an administrator at the last login, null when that isn't known.
ALTER TABLE user_identity ADD COLUMN is_admin BOOLEAN;

CREATE TABLE session_new
(
    id           VARCHAR(96) PRIMARY KEY NOT NULL,
    data         TEXT                    NOT NULL,
    user_id      VARCHAR(24)             NOT NULL,
    -- Names the session in the API, as the id is what a device logs in with.
    public_id    VARCHAR(24)             NOT NULL UNIQUE,
    device_name  TEXT,
    client       TEXT,
    created_at   TEXT                    NOT NULL,
    last_seen_at TEXT,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

INSERT INTO session_new (id, data, user_id, public_id, created_at)
SELECT id,
       data,
       user_id,
       lower(hex(randomblob(12))),
       coalesce(strftime('%Y-%m-%dT%H:%M:%SZ', json_extract(data, '$.sessionStarted'), 'unixepoch'),
                strftime('%Y-%m-%dT%H:%M:%SZ', 'now'))
FROM session
WHERE CASE WHEN json_valid(data) THEN 1 END
  AND user_id IN (SELECT id FROM user);

DROP TABLE session;
ALTER TABLE session_new RENAME TO session;
CREATE INDEX idx_session_user ON session (user_id);
