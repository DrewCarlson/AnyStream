-- The accounts at services like Trakt that users send what they watch or listen to.
CREATE TABLE scrobble_account
(
    user_id     VARCHAR(24) NOT NULL,
    service     TEXT        NOT NULL,
    -- What the service calls the user.
    name        TEXT        NOT NULL,
    -- Encrypted with a key that isn't in the database, so nobody can use what is in a backup.
    credentials TEXT        NOT NULL,
    -- True when the user has to connect the account again.
    is_rejected BOOLEAN     NOT NULL,
    -- How many attempts in a row have failed, and why the last one did.
    failures    INTEGER     NOT NULL,
    problem     TEXT,
    retry_at    TEXT,
    PRIMARY KEY (user_id, service),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

-- What still has to be sent.
CREATE TABLE scrobble
(
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id     VARCHAR(24) NOT NULL,
    service     TEXT        NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    -- As JSON, the title can be removed before it is sent.
    title       TEXT        NOT NULL,
    -- When a video was finished, or when a track was started.
    played_at   TEXT        NOT NULL,
    FOREIGN KEY (user_id, service) REFERENCES scrobble_account (user_id, service) ON DELETE CASCADE
);
CREATE INDEX idx_scrobble_account ON scrobble (user_id, service, id);

-- The routes never return the value of a setting that is marked as secret.
INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('scrobbling.lastfm_key', '', 'string', 'basic', 'scrobbling',
     'API key of Last.fm', 'You get it with the shared secret at last.fm/api/account/create. No callback address is needed.',
     '', '{"secret":true}', strftime('%s','now') * 1000),
    ('scrobbling.lastfm_secret', '', 'string', 'basic', 'scrobbling',
     'Shared secret of Last.fm', 'Belongs to the API key.',
     '', '{"secret":true}', strftime('%s','now') * 1000),
    ('scrobbling.trakt_id', '', 'string', 'basic', 'scrobbling',
     'Client ID of Trakt', 'You get it with the client secret at trakt.tv/oauth/applications. Enter "urn:ietf:wg:oauth:2.0:oob" there as the redirect URI.',
     '', '{"secret":true}', strftime('%s','now') * 1000),
    ('scrobbling.trakt_secret', '', 'string', 'basic', 'scrobbling',
     'Client secret of Trakt', 'Belongs to the client ID.',
     '', '{"secret":true}', strftime('%s','now') * 1000);
