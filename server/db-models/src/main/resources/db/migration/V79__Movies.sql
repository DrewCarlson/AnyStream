-- Other programs that movies or sites are taken over from.
CREATE TABLE import_source
(
    id             VARCHAR(24) PRIMARY KEY NOT NULL,
    -- RADARR or PROWLARR.
    program        TEXT NOT NULL,
    name           TEXT NOT NULL,
    -- Without a login. The key isn't stored.
    address        TEXT NOT NULL,
    version        TEXT,
    -- Where its folders are for the server, a JSON list.
    folders        TEXT NOT NULL,
    created_at     TEXT NOT NULL,
    -- Later than imported_at when the last import was interrupted.
    started_at     TEXT,
    imported_at    TEXT,
    -- Null as long as it takes care of its movies.
    handed_over_at TEXT
);
CREATE UNIQUE INDEX import_source_address ON import_source (program, address);

-- What was taken over, so that importing again doesn't bring back what somebody has changed since.
CREATE TABLE import_record
(
    source_id  VARCHAR(24) NOT NULL,
    -- MOVIE, FILE, PROFILE, SITE or BLOCKED_RELEASE.
    kind       TEXT NOT NULL,
    remote_key TEXT NOT NULL,
    -- The version, file, profile, site or blocked release. Not a foreign key, it can be deleted.
    local_id   TEXT,
    -- What it was the last time, as JSON. Null when it couldn't be taken over.
    value      TEXT,
    problem    TEXT,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (source_id, kind, remote_key),
    FOREIGN KEY (source_id) REFERENCES import_source (id) ON DELETE CASCADE
);

-- Each version is monitored on its own. Nothing has used the value of the title until now, so all start without.
ALTER TABLE wanted_title DROP COLUMN is_monitored;
ALTER TABLE wanted_version ADD COLUMN is_monitored BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE wanted_version ADD COLUMN monitored_at TEXT;
-- The program that still takes care of it. Without ON DELETE: forgetting the program must not start downloads.
ALTER TABLE wanted_version ADD COLUMN managed_by VARCHAR(24) REFERENCES import_source (id);
-- Only of those, so that it isn't used to find all the others.
CREATE INDEX wanted_version_managed_by ON wanted_version (managed_by) WHERE managed_by IS NOT NULL;

-- USED, WAITING or SUGGESTED. Only used ones belong to a download.
ALTER TABLE release_search ADD COLUMN purpose TEXT NOT NULL DEFAULT 'USED';
ALTER TABLE release_search ADD COLUMN chosen_by TEXT NOT NULL DEFAULT 'PERSON';
-- When the first good release was found, and when the best one is downloaded.
ALTER TABLE release_search ADD COLUMN found_at TEXT;
ALTER TABLE release_search ADD COLUMN decide_at TEXT;
CREATE INDEX release_search_decide_at ON release_search (purpose, decide_at);
-- Suggestions are kept for many movies, and go with their version.
CREATE INDEX release_search_version_id ON release_search (version_id);

ALTER TABLE acquisition ADD COLUMN chosen_by TEXT NOT NULL DEFAULT 'PERSON';
CREATE INDEX acquisition_chosen_by ON acquisition (chosen_by, created_at);
-- Newest releases or a planned search, so that the history can tell how it was found.
ALTER TABLE acquisition_event ADD COLUMN started_by TEXT;
-- PERSON, FEED or PLANNED.
ALTER TABLE release_provider_request ADD COLUMN purpose TEXT NOT NULL DEFAULT 'PERSON';
-- When its release dates were loaded. Null for movies that weren't updated since.
ALTER TABLE title_search_info ADD COLUMN dates_loaded_at TEXT;

-- What is searched for a version: the movie, later each episode.
CREATE TABLE wanted_item
(
    version_id          VARCHAR(24) NOT NULL,
    metadata_id         VARCHAR(24) NOT NULL,
    available_at        TEXT,
    availability_basis  TEXT        NOT NULL,
    file_state          TEXT        NOT NULL,
    -- A person restored or chose the present file, so it isn't replaced by itself.
    keeps_file          BOOLEAN     NOT NULL,
    -- Why its releases are only suggested although automatic downloads are on.
    suggests_because    TEXT,
    next_search_at      TEXT,
    last_search_at      TEXT,
    -- Search now, until it's done.
    search_requested_at TEXT,
    search_requested_by VARCHAR(24),
    -- JSON: how many releases were seen, and the most common reason against them.
    last_result         TEXT,
    -- A release appeared before the movie is available.
    early_release_at    TEXT,
    -- Failed attempts before that don't count anymore.
    attempts_reset_at   TEXT,
    -- Releases that were downloaded before that may come again.
    releases_reset_at   TEXT,
    -- A suggestion, or releases that wait.
    stored_search_id    VARCHAR(24),
    PRIMARY KEY (version_id, metadata_id),
    FOREIGN KEY (version_id) REFERENCES wanted_version (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE,
    FOREIGN KEY (stored_search_id) REFERENCES release_search (id) ON DELETE SET NULL
);
CREATE INDEX wanted_item_metadata_id ON wanted_item (metadata_id);
CREATE INDEX wanted_item_next_search ON wanted_item (next_search_at);
CREATE INDEX wanted_item_search_requested ON wanted_item (search_requested_at) WHERE search_requested_at IS NOT NULL;
CREATE INDEX wanted_item_stored_search ON wanted_item (stored_search_id);

CREATE TABLE title_release_date
(
    metadata_id VARCHAR(24) NOT NULL,
    -- PREMIERE, CINEMA, DIGITAL, DISC, TV or OTHER.
    type        TEXT        NOT NULL,
    -- Empty when it isn't known.
    country     TEXT        NOT NULL,
    date        TEXT        NOT NULL,
    PRIMARY KEY (metadata_id, type, country),
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- How far the newest releases of a site were read.
CREATE TABLE release_feed
(
    provider_id VARCHAR(24) NOT NULL,
    category    TEXT        NOT NULL,
    -- The last 500, a JSON list.
    known_ids   TEXT        NOT NULL,
    read_at     TEXT        NOT NULL,
    PRIMARY KEY (provider_id, category)
);

-- A single row.
CREATE TABLE automation_state
(
    id         INTEGER PRIMARY KEY CHECK (id = 1),
    mode       TEXT NOT NULL,
    paused_at  TEXT,
    -- When it goes on by itself, null until somebody resumes it.
    resume_at  TEXT,
    paused_by  VARCHAR(24),
    -- After too many failures, until a person continues.
    stopped_at TEXT
);
INSERT INTO automation_state (id, mode) VALUES (1, 'SUGGEST');
