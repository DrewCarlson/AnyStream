-- Programs that download for the server, like qBittorrent and SABnzbd.
CREATE TABLE download_client
(
    id                     VARCHAR(24) PRIMARY KEY NOT NULL,
    type                   TEXT    NOT NULL,
    -- TORRENT or USENET.
    protocol               TEXT    NOT NULL,
    name                   TEXT    NOT NULL,
    is_enabled             BOOLEAN NOT NULL,
    url                    TEXT    NOT NULL,
    -- Null when it signs in with an API key.
    username               TEXT,
    -- The password or the API key, encrypted.
    secret                 TEXT,
    -- What the server adds gets this category.
    category               TEXT    NOT NULL,
    -- Where the client saves, in its own file system. Null for the folder of the category.
    folder                 TEXT,
    -- Where folders of the client are for the server, a JSON list.
    path_mappings          TEXT    NOT NULL,
    -- For torrents of public sites without a goal of their own.
    ratio_goal             DOUBLE,
    seed_minutes_goal      INTEGER,
    -- Otherwise torrents are stopped when they're complete, and removed once the library has everything.
    seeds                  BOOLEAN NOT NULL,
    -- Whether those of private trackers are seeded in any case.
    seeds_private          BOOLEAN NOT NULL,
    metadata_limit_minutes INTEGER NOT NULL,
    start_limit_minutes    INTEGER NOT NULL,
    stalled_limit_minutes  INTEGER NOT NULL,
    removes_finished       BOOLEAN NOT NULL,
    created_at             TEXT    NOT NULL
);

-- Only one is used for each protocol.
CREATE UNIQUE INDEX download_client_enabled ON download_client (protocol) WHERE is_enabled;

CREATE TABLE quality_profile
(
    id                    VARCHAR(24) PRIMARY KEY NOT NULL,
    name                  TEXT    NOT NULL,
    is_default            BOOLEAN NOT NULL,
    -- A JSON list, the best one first. Each is a set of qualities that are equally good.
    tiers                 TEXT    NOT NULL,
    -- The place in the list from which on a file isn't replaced anymore. Null to never replace files.
    target_tier           INTEGER,
    target_points         INTEGER,
    minimum_points        INTEGER,
    -- original, any or an ISO 639-2/T code.
    audio_language        TEXT    NOT NULL,
    wait_minutes          INTEGER NOT NULL,
    preferred_protocol    TEXT,
    -- How long the other protocol waits for the preferred one.
    protocol_wait_minutes INTEGER NOT NULL,
    -- JSON lists.
    sizes                 TEXT    NOT NULL,
    preferences           TEXT    NOT NULL
);

CREATE UNIQUE INDEX quality_profile_default ON quality_profile (is_default) WHERE is_default;

INSERT INTO quality_profile (id, name, is_default, tiers, target_tier, audio_language, wait_minutes, protocol_wait_minutes, sizes, preferences)
VALUES
    ('000000000000000000000001', '1080p', TRUE,
     '[{"qualities":[{"resolution":"P1080","source":"WEB_DL"},{"resolution":"P1080","source":"WEB_RIP"},{"resolution":"P1080","source":"BLURAY"}]},{"qualities":[{"resolution":"P1080","source":"TV"}]},{"qualities":[{"resolution":"P720","source":"WEB_DL"},{"resolution":"P720","source":"WEB_RIP"},{"resolution":"P720","source":"BLURAY"}]},{"qualities":[{"resolution":"P720","source":"TV"}]}]',
     0, 'original', 0, 0,
     '[{"minimum":2,"preferred":8,"maximum":25},{"resolution":"P480","minimum":2,"preferred":8,"maximum":25},{"resolution":"P576","minimum":2,"preferred":8,"maximum":25},{"resolution":"P720","minimum":4,"preferred":20,"maximum":60},{"resolution":"P1080","minimum":6,"preferred":45,"maximum":150},{"resolution":"P1080","isRemux":true,"minimum":80,"preferred":200,"maximum":400},{"resolution":"P2160","minimum":15,"preferred":120,"maximum":400},{"resolution":"P2160","isRemux":true,"minimum":200,"preferred":450,"maximum":1000}]',
     '[{"effect":"AVOID","points":-50,"conditions":[{"type":"hdr","kinds":["DOLBY_VISION"],"isWithoutFallback":true}]}]'),
    ('000000000000000000000002', '4K', FALSE,
     '[{"qualities":[{"resolution":"P2160","source":"WEB_DL"},{"resolution":"P2160","source":"WEB_RIP"},{"resolution":"P2160","source":"BLURAY"}]},{"qualities":[{"resolution":"P2160","source":"TV"}]},{"qualities":[{"resolution":"P1080","source":"WEB_DL"},{"resolution":"P1080","source":"WEB_RIP"},{"resolution":"P1080","source":"BLURAY"}]},{"qualities":[{"resolution":"P1080","source":"TV"}]}]',
     0, 'original', 0, 0,
     '[{"minimum":2,"preferred":8,"maximum":25},{"resolution":"P480","minimum":2,"preferred":8,"maximum":25},{"resolution":"P576","minimum":2,"preferred":8,"maximum":25},{"resolution":"P720","minimum":4,"preferred":20,"maximum":60},{"resolution":"P1080","minimum":6,"preferred":45,"maximum":150},{"resolution":"P1080","isRemux":true,"minimum":80,"preferred":200,"maximum":400},{"resolution":"P2160","minimum":15,"preferred":120,"maximum":400},{"resolution":"P2160","isRemux":true,"minimum":200,"preferred":450,"maximum":1000}]',
     '[{"effect":"AVOID","points":-50,"conditions":[{"type":"hdr","kinds":["DOLBY_VISION"],"isWithoutFallback":true}]}]'),
    ('000000000000000000000003', '720p', FALSE,
     '[{"qualities":[{"resolution":"P720","source":"WEB_DL"},{"resolution":"P720","source":"WEB_RIP"},{"resolution":"P720","source":"BLURAY"}]},{"qualities":[{"resolution":"P720","source":"TV"}]}]',
     0, 'original', 0, 0,
     '[{"minimum":2,"preferred":8,"maximum":25},{"resolution":"P480","minimum":2,"preferred":8,"maximum":25},{"resolution":"P576","minimum":2,"preferred":8,"maximum":25},{"resolution":"P720","minimum":4,"preferred":20,"maximum":60},{"resolution":"P1080","minimum":6,"preferred":45,"maximum":150},{"resolution":"P1080","isRemux":true,"minimum":80,"preferred":200,"maximum":400},{"resolution":"P2160","minimum":15,"preferred":120,"maximum":400},{"resolution":"P2160","isRemux":true,"minimum":200,"preferred":450,"maximum":1000}]',
     '[{"effect":"AVOID","points":-50,"conditions":[{"type":"hdr","kinds":["DOLBY_VISION"],"isWithoutFallback":true}]}]'),
    ('000000000000000000000004', 'Any', FALSE,
     '[{"qualities":[{"resolution":"P2160","source":"BLURAY","modifier":"REMUX"},{"resolution":"P2160","source":"WEB_DL"},{"resolution":"P2160","source":"WEB_RIP"},{"resolution":"P2160","source":"BLURAY"}]},{"qualities":[{"resolution":"P2160","source":"TV"}]},{"qualities":[{"resolution":"P1080","source":"BLURAY","modifier":"REMUX"},{"resolution":"P1080","source":"WEB_DL"},{"resolution":"P1080","source":"WEB_RIP"},{"resolution":"P1080","source":"BLURAY"}]},{"qualities":[{"resolution":"P1080","source":"TV"}]},{"qualities":[{"resolution":"P720","source":"WEB_DL"},{"resolution":"P720","source":"WEB_RIP"},{"resolution":"P720","source":"BLURAY"}]},{"qualities":[{"resolution":"P720","source":"TV"}]},{"qualities":[{"source":"WEB_DL"},{"source":"WEB_RIP"},{"source":"BLURAY"},{"source":"DVD"},{"source":"TV"},{"resolution":"P480","source":"WEB_DL"},{"resolution":"P480","source":"WEB_RIP"},{"resolution":"P480","source":"BLURAY"},{"resolution":"P480","source":"DVD"},{"resolution":"P480","source":"TV"},{"resolution":"P576","source":"WEB_DL"},{"resolution":"P576","source":"WEB_RIP"},{"resolution":"P576","source":"BLURAY"},{"resolution":"P576","source":"DVD"},{"resolution":"P576","source":"TV"}]}]',
     NULL, 'original', 0, 0,
     '[{"minimum":2,"preferred":8,"maximum":25},{"resolution":"P480","minimum":2,"preferred":8,"maximum":25},{"resolution":"P576","minimum":2,"preferred":8,"maximum":25},{"resolution":"P720","minimum":4,"preferred":20,"maximum":60},{"resolution":"P1080","minimum":6,"preferred":45,"maximum":150},{"resolution":"P1080","isRemux":true,"minimum":80,"preferred":200,"maximum":400},{"resolution":"P2160","minimum":15,"preferred":120,"maximum":400},{"resolution":"P2160","isRemux":true,"minimum":200,"preferred":450,"maximum":1000}]',
     '[{"effect":"AVOID","points":-50,"conditions":[{"type":"hdr","kinds":["DOLBY_VISION"],"isWithoutFallback":true}]}]');

-- Movies and shows that the server downloads by itself.
CREATE TABLE wanted_title
(
    metadata_id     VARCHAR(24) PRIMARY KEY NOT NULL,
    is_monitored    BOOLEAN NOT NULL,
    -- From when on a movie is searched.
    availability    TEXT,
    -- Which episodes of a show are searched, and since when.
    rule            TEXT,
    rule_set_at     TEXT,
    -- How releases of the show count its episodes, and the episode order that was confirmed for them.
    numbering       TEXT,
    confirmed_order TEXT,
    added_by        VARCHAR(24),
    added_at        TEXT    NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- What is wanted of a title, which can be several times in different qualities.
CREATE TABLE wanted_version
(
    id                 VARCHAR(24) PRIMARY KEY NOT NULL,
    metadata_id        VARCHAR(24) NOT NULL,
    library_id         VARCHAR(24) NOT NULL,
    -- Null for the usual folder of the library.
    directory_id       VARCHAR(24),
    -- The folder of the title below it, null until the pattern has named one.
    folder             TEXT,
    quality_profile_id VARCHAR(24) NOT NULL,
    -- Tells versions apart, null for the only one.
    label              TEXT,
    created_at         TEXT        NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES wanted_title (metadata_id) ON DELETE CASCADE,
    FOREIGN KEY (library_id) REFERENCES library (id) ON DELETE CASCADE,
    FOREIGN KEY (directory_id) REFERENCES directory (id) ON DELETE SET NULL,
    FOREIGN KEY (quality_profile_id) REFERENCES quality_profile (id)
);

CREATE INDEX wanted_version_metadata_id ON wanted_version (metadata_id);
CREATE INDEX wanted_version_library_id ON wanted_version (library_id);

-- How new files are named. Nothing is imported into a library without a row.
CREATE TABLE library_import
(
    library_id              VARCHAR(24) PRIMARY KEY NOT NULL,
    -- Where new titles go.
    directory_id            VARCHAR(24),
    title_folder_pattern    TEXT NOT NULL,
    -- Of movies and usual episodes.
    file_pattern            TEXT NOT NULL,
    -- The others are only for shows, and null for the usual ones.
    season_folder_pattern   TEXT,
    specials_folder_pattern TEXT,
    daily_file_pattern      TEXT,
    anime_file_pattern      TEXT,
    colon_style             TEXT NOT NULL,
    episode_style           TEXT NOT NULL,
    FOREIGN KEY (library_id) REFERENCES library (id) ON DELETE CASCADE,
    FOREIGN KEY (directory_id) REFERENCES directory (id) ON DELETE SET NULL
);

-- Whether files can be linked from the download folder, for each disk of a library and each client.
CREATE TABLE library_import_check
(
    client_id    VARCHAR(24) NOT NULL,
    directory_id VARCHAR(24) NOT NULL,
    transfer     TEXT        NOT NULL,
    problem      TEXT,
    checked_at   TEXT        NOT NULL,
    PRIMARY KEY (client_id, directory_id),
    FOREIGN KEY (client_id) REFERENCES download_client (id) ON DELETE CASCADE,
    FOREIGN KEY (directory_id) REFERENCES directory (id) ON DELETE CASCADE
);

-- Everything that the server sent to a client. Without a title, it only appears in the queue and is never imported,
-- renamed or removed by itself.
CREATE TABLE acquisition
(
    id                   VARCHAR(24) PRIMARY KEY NOT NULL,
    client_id            VARCHAR(24),
    protocol             TEXT    NOT NULL,
    -- The id in the client, null until it has answered.
    client_key           TEXT,
    info_hash            TEXT,
    -- Whether somebody else added it to the client, it's never changed there then.
    is_borrowed          BOOLEAN NOT NULL,
    is_private           BOOLEAN,
    -- Not foreign keys: the history stays without them. The title is the movie or the show, its episodes are items.
    version_id           VARCHAR(24),
    library_id           VARCHAR(24),
    metadata_id          VARCHAR(24),
    title                TEXT,
    state                TEXT    NOT NULL,
    client_state         TEXT,
    -- What has to be removed from the client, until it's done.
    client_removal       TEXT,
    reason               TEXT,
    -- Belongs to the reason, like the name of a file.
    reason_detail        TEXT,
    waiting_reason       TEXT,
    -- Since when it waits for that.
    waiting_at           TEXT,
    -- Whether its files were in the client's folder before the server started it. Null until it's started.
    had_files            BOOLEAN,
    -- Whether another release may be downloaded instead, while this one stays in the client.
    is_superseded        BOOLEAN NOT NULL,
    send_count           INTEGER NOT NULL,
    started_by           TEXT    NOT NULL,
    user_id              VARCHAR(24),
    -- Whether present files stay.
    keeps_others         BOOLEAN NOT NULL,
    -- The files that a person saw when choosing it, a JSON list. Later ones aren't replaced without comparing them.
    present_files        TEXT,
    -- How the numbers of its episodes were understood, which can change for the show while it loads.
    episode_order        TEXT,
    release_title        TEXT    NOT NULL,
    -- What was read from its name as JSON, null when nothing was.
    release              TEXT,
    -- The search that it was chosen from, whose other results are tried when it fails.
    search_id            VARCHAR(24),
    -- The one that failed or has no sources, and that this one is tried instead of.
    previous_id          VARCHAR(24),
    -- Since when no other release is tried anymore, although the title still needs one.
    gave_up_at           TEXT,
    provider_id          VARCHAR(24),
    provider_name        TEXT,
    -- The id of the release at the provider.
    release_key          TEXT,
    details_url          TEXT,
    published_at         TEXT,
    tier                 INTEGER,
    points               INTEGER,
    -- Where the client saved it, in the file system of the client.
    folder               TEXT,
    size_bytes           BIGINT,
    left_bytes           BIGINT,
    progress_at          TEXT,
    idle_seconds         BIGINT  NOT NULL,
    ratio_goal           DOUBLE,
    seed_minutes_goal    INTEGER,
    needs_both_goals     BOOLEAN NOT NULL,
    -- What the site asks for.
    minimum_ratio        DOUBLE,
    minimum_seed_minutes INTEGER,
    -- What a person chose for this one. Null for what is set for the client.
    seeds                BOOLEAN,
    -- Whether the server stopped it, since it isn't seeded.
    is_stopped           BOOLEAN NOT NULL,
    -- Why it's still in the client although it isn't seeded.
    kept_reason          TEXT,
    created_at           TEXT    NOT NULL,
    completed_at         TEXT,
    imported_at          TEXT,
    finished_at          TEXT,
    FOREIGN KEY (client_id) REFERENCES download_client (id) ON DELETE SET NULL
);

CREATE INDEX acquisition_state ON acquisition (state);
CREATE INDEX acquisition_info_hash ON acquisition (info_hash);
CREATE INDEX acquisition_client_key ON acquisition (client_id, client_key);
CREATE INDEX acquisition_metadata_id ON acquisition (metadata_id);
CREATE INDEX acquisition_search_id ON acquisition (search_id);
-- Only one can take the place of another, also when the server stops in between.
CREATE UNIQUE INDEX acquisition_previous_id ON acquisition (previous_id);

-- What to send to the client, encrypted. Files can be large, so they aren't part of the rows that are read all the time.
CREATE TABLE acquisition_source
(
    acquisition_id VARCHAR(24) PRIMARY KEY NOT NULL,
    source         TEXT NOT NULL,
    FOREIGN KEY (acquisition_id) REFERENCES acquisition (id) ON DELETE CASCADE
);

-- The movie or the episodes that it's for.
CREATE TABLE acquisition_item
(
    acquisition_id VARCHAR(24) NOT NULL,
    metadata_id    VARCHAR(24) NOT NULL,
    state          TEXT        NOT NULL,
    PRIMARY KEY (acquisition_id, metadata_id),
    FOREIGN KEY (acquisition_id) REFERENCES acquisition (id) ON DELETE CASCADE
);

CREATE INDEX acquisition_item_metadata_id ON acquisition_item (metadata_id);

-- Every file of an import and how far it is, so that it can go on after a restart.
CREATE TABLE acquisition_file
(
    acquisition_id VARCHAR(24) NOT NULL,
    file_index     INTEGER     NOT NULL,
    -- VIDEO, SUBTITLE or OTHER.
    kind           TEXT        NOT NULL,
    -- In the folder of the download, like the client names it.
    source_path    TEXT        NOT NULL,
    size_bytes     BIGINT      NOT NULL,
    -- A JSON list, several for a file with more than one episode.
    metadata_ids   TEXT        NOT NULL,
    -- Whether a person chose the titles.
    is_assigned    BOOLEAN     NOT NULL,
    target_path    TEXT,
    temporary_path TEXT,
    transfer       TEXT,
    step           TEXT        NOT NULL,
    media_link_id  VARCHAR(24),
    problem        TEXT,
    problem_detail TEXT,
    PRIMARY KEY (acquisition_id, file_index),
    FOREIGN KEY (acquisition_id) REFERENCES acquisition (id) ON DELETE CASCADE
);

CREATE INDEX acquisition_file_target_path ON acquisition_file (target_path);

-- What was done, kept for good.
CREATE TABLE acquisition_event
(
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    happened_at      TEXT NOT NULL,
    kind             TEXT NOT NULL,
    acquisition_id   VARCHAR(24),
    protocol         TEXT,
    library_id       VARCHAR(24),
    -- The movie or the first episode, null for a whole show.
    metadata_id      VARCHAR(24),
    root_metadata_id VARCHAR(24),
    title            TEXT,
    -- How many movies or episodes it's about.
    item_count       INTEGER,
    release_title    TEXT,
    info_hash        TEXT,
    provider_name    TEXT,
    -- Like 1080p WEB-DL.
    quality          TEXT,
    points           INTEGER,
    reason           TEXT,
    reason_detail    TEXT,
    -- The replaced file, as long as it can be restored.
    recycled_id      VARCHAR(24),
    user_id          VARCHAR(24)
);

CREATE INDEX acquisition_event_title ON acquisition_event (root_metadata_id, happened_at);

-- What can't be measured in a file.
CREATE TABLE media_link_release
(
    media_link_id  VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The wanted version that the file belongs to. It's only replaced with one.
    version_id     VARCHAR(24),
    acquisition_id VARCHAR(24),
    release_title  TEXT,
    origin         TEXT NOT NULL,
    -- What was read from the name of the release as JSON.
    release        TEXT,
    tier           INTEGER,
    points         INTEGER,
    imported_at    TEXT,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

CREATE INDEX media_link_release_version_id ON media_link_release (version_id);

-- Replaced files that can still be restored.
CREATE TABLE recycled_file
(
    id               VARCHAR(24) PRIMARY KEY NOT NULL,
    library_id       VARCHAR(24) NOT NULL,
    -- The video that a subtitle belongs to.
    parent_id        VARCHAR(24),
    path             TEXT        NOT NULL,
    original_path    TEXT        NOT NULL,
    -- Its record, which stays when another file takes its path.
    media_link_id    VARCHAR(24),
    root_metadata_id VARCHAR(24),
    -- A JSON list.
    metadata_ids     TEXT        NOT NULL,
    title            TEXT        NOT NULL,
    size_bytes       BIGINT      NOT NULL,
    -- What was known about its release as JSON.
    release          TEXT,
    -- When a person chose its title.
    chosen_at        BIGINT,
    planned_at       TEXT        NOT NULL,
    -- Null until the file was moved.
    moved_at         TEXT,
    delete_at        TEXT
);

-- The files that a download replaces, a new one can take the place of several.
CREATE TABLE acquisition_replaced_file
(
    acquisition_id VARCHAR(24) NOT NULL,
    media_link_id  VARCHAR(24) NOT NULL,
    -- The new file that takes its place.
    file_index     INTEGER     NOT NULL,
    recycled_id    VARCHAR(24),
    is_done        BOOLEAN     NOT NULL,
    PRIMARY KEY (acquisition_id, media_link_id),
    FOREIGN KEY (acquisition_id) REFERENCES acquisition (id) ON DELETE CASCADE
);

-- Releases that aren't downloaded again.
CREATE TABLE blocked_release
(
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    -- Null when it's blocked for all titles, like one with a program instead of a video.
    metadata_id   VARCHAR(24),
    -- That of the download, null when it's blocked for all titles.
    library_id    VARCHAR(24),
    protocol      TEXT NOT NULL,
    info_hash     TEXT,
    release_title TEXT NOT NULL,
    -- Together with the title, they tell releases without a hash apart.
    provider_id   VARCHAR(24),
    release_key   TEXT,
    size_bytes    BIGINT,
    published_at  TEXT,
    reason        TEXT NOT NULL,
    reason_detail TEXT,
    blocked_at    TEXT NOT NULL,
    -- Null when it's blocked for good.
    expires_at    TEXT,
    user_id       VARCHAR(24)
);

CREATE INDEX blocked_release_info_hash ON blocked_release (info_hash);
CREATE INDEX blocked_release_title ON blocked_release (release_title);

-- Settings of the sites that are searched. Those without a row have never been turned on.
CREATE TABLE release_provider
(
    id                     VARCHAR(24) PRIMARY KEY NOT NULL,
    is_enabled             BOOLEAN NOT NULL,
    -- Null for the usual address.
    address                TEXT,
    -- The key of the user, encrypted.
    secret                 TEXT,
    -- The lowest wins between releases that are equally good.
    priority               INTEGER NOT NULL,
    minimum_seeders        INTEGER NOT NULL,
    ratio_goal             DOUBLE,
    seed_minutes_goal      INTEGER,
    needs_both_goals       BOOLEAN NOT NULL,
    -- For whole seasons.
    pack_ratio_goal        DOUBLE,
    pack_seed_minutes_goal INTEGER,
    pack_needs_both_goals  BOOLEAN NOT NULL,
    -- What MULTI stands for there, a JSON list of ISO 639-2/T codes.
    multi_languages        TEXT    NOT NULL,
    -- In 24 hours, null without a limit.
    search_limit           INTEGER,
    download_limit         INTEGER
);

-- How the last requests went, so that a restart doesn't ask a site again too early.
CREATE TABLE release_provider_status
(
    provider_id   VARCHAR(24) PRIMARY KEY NOT NULL,
    -- Null when the last request worked.
    problem       TEXT,
    failed_at     TEXT,
    -- Since when nothing has worked.
    failing_at    TEXT,
    succeeded_at  TEXT,
    -- How long it waits after an error, as the place in the list of waiting times.
    failure_level INTEGER NOT NULL,
    -- Nothing is asked before that.
    retry_at      TEXT
);

-- The requests of the last 24 hours, for their limits.
CREATE TABLE release_provider_request
(
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    provider_id  VARCHAR(24) NOT NULL,
    -- Otherwise a search.
    is_download  BOOLEAN     NOT NULL,
    requested_at TEXT        NOT NULL
);

CREATE INDEX release_provider_request_time ON release_provider_request (provider_id, requested_at);

-- The search that a download was chosen from. Exists as long as another result can take its place.
CREATE TABLE release_search
(
    id           VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The movie or the show.
    metadata_id  VARCHAR(24) NOT NULL,
    library_id   VARCHAR(24) NOT NULL,
    version_id   VARCHAR(24) NOT NULL,
    -- The movie or the episodes that were searched, a JSON list.
    item_ids     TEXT        NOT NULL,
    keeps_others BOOLEAN     NOT NULL,
    -- What the person chose, null for what is set for the client.
    seeds        BOOLEAN,
    user_id      VARCHAR(24),
    searched_at  TEXT        NOT NULL,
    FOREIGN KEY (version_id) REFERENCES wanted_version (id) ON DELETE CASCADE
);

-- Its accepted results that haven't been tried, the best one first.
CREATE TABLE release_search_result
(
    search_id            VARCHAR(24) NOT NULL,
    position             INTEGER     NOT NULL,
    provider_id          VARCHAR(24) NOT NULL,
    protocol             TEXT        NOT NULL,
    release_key          TEXT        NOT NULL,
    release_title        TEXT        NOT NULL,
    -- What the provider needs to load it, encrypted.
    link                 TEXT,
    info_hash            TEXT,
    details_url          TEXT,
    size_bytes           BIGINT,
    published_at         TEXT,
    seeders              INTEGER,
    minimum_ratio        DOUBLE,
    minimum_seed_minutes INTEGER,
    -- What the provider says that it is.
    imdb_id              TEXT,
    tmdb_id              INTEGER,
    tvdb_id              INTEGER,
    PRIMARY KEY (search_id, position),
    FOREIGN KEY (search_id) REFERENCES release_search (id) ON DELETE CASCADE
);

-- Other names of a movie or show, which releases can have.
CREATE TABLE title_alias
(
    metadata_id VARCHAR(24) NOT NULL,
    title       TEXT        NOT NULL,
    -- Like the metadata provider gives it.
    language    TEXT,
    PRIMARY KEY (metadata_id, title),
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- What else is needed to search a movie or show.
CREATE TABLE title_search_info
(
    metadata_id       VARCHAR(24) PRIMARY KEY NOT NULL,
    imdb_id           TEXT,
    tvdb_id           INTEGER,
    -- Like the metadata provider gives it.
    original_language TEXT,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
