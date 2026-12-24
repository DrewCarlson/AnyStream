-- A feed is read once for everybody who has subscribed to it.
CREATE TABLE podcast
(
    id            VARCHAR(24) PRIMARY KEY NOT NULL,
    url           TEXT                    NOT NULL UNIQUE,
    title         TEXT                    NOT NULL,
    author        TEXT,
    description   TEXT,
    site_url      TEXT,
    image_url     TEXT,
    is_explicit   BOOLEAN                 NOT NULL,
    -- What the server of the feed wants to know, to answer that nothing has changed.
    etag          TEXT,
    last_modified TEXT,
    -- Null until the feed was read, or could not be read, for the first time.
    checked_at    TEXT,
    -- Attempts in a row that didn't work.
    failures      INTEGER                 NOT NULL
);

CREATE TABLE podcast_episode
(
    id            VARCHAR(24) PRIMARY KEY NOT NULL,
    podcast_id    VARCHAR(24)             NOT NULL,
    guid          TEXT                    NOT NULL,
    title         TEXT                    NOT NULL,
    description   TEXT,
    audio_url     TEXT                    NOT NULL,
    mime_type     TEXT                    NOT NULL,
    size_bytes    BIGINT,
    -- As the feed tells it.
    duration_ms   BIGINT,
    published_at  TEXT                    NOT NULL,
    is_explicit   BOOLEAN                 NOT NULL,
    -- A JSON list, null while it isn't known.
    chapters      TEXT,
    -- Where the chapters are when they aren't part of the feed.
    chapters_url  TEXT,
    UNIQUE (podcast_id, guid),
    FOREIGN KEY (podcast_id) REFERENCES podcast (id) ON DELETE CASCADE
);

CREATE INDEX idx_podcast_episode_published ON podcast_episode (podcast_id, published_at);

CREATE TABLE podcast_subscription
(
    user_id       VARCHAR(24) NOT NULL,
    podcast_id    VARCHAR(24) NOT NULL,
    -- In percent.
    speed         INTEGER     NOT NULL,
    subscribed_at TEXT        NOT NULL,
    PRIMARY KEY (user_id, podcast_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (podcast_id) REFERENCES podcast (id) ON DELETE CASCADE
);

CREATE INDEX idx_podcast_subscription_podcast ON podcast_subscription (podcast_id);

CREATE TABLE podcast_episode_state
(
    user_id     VARCHAR(24) NOT NULL,
    episode_id  VARCHAR(24) NOT NULL,
    position_ms BIGINT      NOT NULL,
    is_played   BOOLEAN     NOT NULL,
    updated_at  TEXT        NOT NULL,
    PRIMARY KEY (user_id, episode_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (episode_id) REFERENCES podcast_episode (id) ON DELETE CASCADE
);

CREATE INDEX idx_podcast_episode_state_episode ON podcast_episode_state (episode_id);
