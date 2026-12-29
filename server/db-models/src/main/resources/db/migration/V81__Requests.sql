-- What users would like to have. How far it is isn't stored here, that is read from the files and downloads.
CREATE TABLE media_request
(
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id        VARCHAR(24) NOT NULL,
    -- Of the movie or show at the metadata provider.
    remote_id      TEXT        NOT NULL,
    media_kind     TEXT        NOT NULL,
    -- Copies, as the server may not have the title.
    title          TEXT        NOT NULL,
    year           INTEGER,
    poster_url     TEXT,
    -- The youngest age that it's suitable for, null when nobody knows.
    min_age        INTEGER,
    -- The season of a show, null for all episodes and for movies.
    season         INTEGER,
    -- The order in which the season has this number, empty for the usual one. In another order the request lets nothing be downloaded.
    episode_order  TEXT        NOT NULL,
    state          TEXT        NOT NULL,
    -- Whether a person had to decide about it.
    needs_approval BOOLEAN     NOT NULL,
    -- Since when the server may download it by itself, null when it may not.
    granted_at     TEXT,
    -- The one that its movie or episodes have, null as long as they have none. Older than granted_at until that is done.
    applied_at     TEXT,
    -- When a release was chosen for it by hand last.
    chosen_at      TEXT,
    -- What keeps it from going on, for those who approve.
    issue          TEXT,
    -- When its version was stored. Without a version afterwards, somebody has removed it.
    prepared_at    TEXT,
    metadata_id    VARCHAR(24),
    version_id     VARCHAR(24),
    -- What a person has chosen for it, null for the usual ones. It waits for a person when the library is gone.
    library_id     VARCHAR(24),
    profile_id     VARCHAR(24),
    -- Since when nothing is downloaded for it, as its user can't have the title anymore. The grant counts again when they can.
    suspended_at   TEXT,
    -- What a person has turned off since the grant, as JSON. The choices for the show can be replaced by others later.
    refused        TEXT,
    -- How the movie or episodes were before that has changed them, as JSON. They're like that again when it ends.
    changed_items  TEXT,
    created_at     TEXT        NOT NULL,
    -- Null for the server, and when the account is gone.
    decided_by     VARCHAR(24),
    decided_at     TEXT,
    answer         TEXT,
    -- When something of it could be played first.
    ready_at       TEXT,
    -- The last thing to tell the user, and until when they know it.
    news           TEXT,
    news_at        TEXT,
    seen_at        TEXT,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE SET NULL,
    FOREIGN KEY (version_id) REFERENCES wanted_version (id) ON DELETE SET NULL,
    FOREIGN KEY (decided_by) REFERENCES user (id) ON DELETE SET NULL
);

CREATE UNIQUE INDEX media_request_active ON media_request (user_id, remote_id, IFNULL(season, -1))
    WHERE state IN ('OPEN', 'STARTING', 'APPROVED');
CREATE INDEX media_request_user ON media_request (user_id, id);
CREATE INDEX media_request_state ON media_request (state, id);
CREATE INDEX media_request_remote_id ON media_request (remote_id);
CREATE INDEX media_request_metadata_id ON media_request (metadata_id);
CREATE INDEX media_request_version_id ON media_request (version_id);
CREATE INDEX media_request_decided_by ON media_request (decided_by);

-- Since when a request lets the server download it. Null once it has a file.
ALTER TABLE wanted_item ADD COLUMN request_granted_at TEXT;

-- The requests that a person has chosen a release for, a JSON list. Without any of them, no other release takes its place.
ALTER TABLE release_search ADD COLUMN request_ids TEXT;

-- What deleted profiles have requested still counts for the limit of their household.
CREATE TABLE deleted_profile_request
(
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    -- The one that managed the profile.
    user_id    VARCHAR(24) NOT NULL,
    created_at TEXT        NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

CREATE INDEX deleted_profile_request_user ON deleted_profile_request (user_id);

-- Movies and episodes whose files were deleted. It only counts while they have no file, and is never cleared.
CREATE TABLE deleted_title
(
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    deleted_at  TEXT        NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- What can still be known: titles without a file that are remembered as deleted, are in the recycle bin or were played.
WITH known (id) AS (
    SELECT metadata_id FROM wanted_item WHERE file_state = 'GONE'
    UNION
    SELECT title.value FROM recycled_file, json_each(recycled_file.metadata_ids) title
    WHERE parent_id IS NULL AND moved_at IS NOT NULL
    UNION
    SELECT metadata_id FROM playback_history
    UNION
    -- A file can have several episodes, and only the first one is stored with its id.
    SELECT episode.id FROM playback_history
        CROSS JOIN metadata episode ON episode.root_id = playback_history.show_id
    WHERE playback_history.last_episode IS NOT NULL AND episode.media_type = 'TV_EPISODE'
      AND episode.parent_index = playback_history.season
      AND episode."index" BETWEEN playback_history.episode AND playback_history.last_episode
)
INSERT INTO deleted_title (metadata_id, deleted_at)
SELECT id, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')
FROM metadata
WHERE id IN (SELECT id FROM known)
  AND media_type IN ('MOVIE', 'TV_EPISODE')
  AND id NOT IN (SELECT metadata_id FROM media_link
                 WHERE metadata_id IS NOT NULL AND descriptor = 'VIDEO' AND extra_type IS NULL)
  AND id NOT IN (SELECT metadata_id FROM media_link_episode);
