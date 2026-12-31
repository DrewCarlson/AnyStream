-- JSON with what matters for a release. Null for profiles of older versions, which work like before until they're saved.
ALTER TABLE quality_profile ADD COLUMN policy TEXT;

-- Files that were imported before are only replaced by corrections. Null when they're compared as well.
ALTER TABLE quality_profile ADD COLUMN policy_saved_at TEXT;

-- When somebody asked to have older files compared too. The days to look for better ones start again then.
ALTER TABLE quality_profile ADD COLUMN policy_replaced_at TEXT;

-- 0 for freeleech.
ALTER TABLE release_search_result ADD COLUMN download_factor DOUBLE;

-- Which one titles get that don't have their own.
CREATE TABLE policy_assignment
(
    -- MOVIES, SHOWS, ANIME, SECOND_MOVIES or SECOND_SHOWS.
    used_for   TEXT PRIMARY KEY NOT NULL,
    profile_id VARCHAR(24) NOT NULL,
    FOREIGN KEY (profile_id) REFERENCES quality_profile (id)
);

INSERT INTO policy_assignment (used_for, profile_id)
SELECT used.name, quality_profile.id
FROM quality_profile
JOIN (SELECT 'MOVIES' AS name UNION ALL SELECT 'SHOWS' UNION ALL SELECT 'ANIME') AS used
WHERE quality_profile.is_default;

-- What a person says about a title, null for what its metadata says.
ALTER TABLE title_search_info ADD COLUMN is_anime BOOLEAN;

-- The same from the metadata provider, null when it doesn't say it.
ALTER TABLE title_search_info ADD COLUMN provider_is_anime BOOLEAN;

-- Files that the server didn't download are replaced too.
ALTER TABLE wanted_title ADD COLUMN replaces_own_files BOOLEAN NOT NULL DEFAULT FALSE;

-- Since when, null when they aren't. The days to look for better ones start then, as nobody knows how old such a file is.
ALTER TABLE wanted_title ADD COLUMN replaces_own_files_at TEXT;

-- In milliseconds since 1970: when somebody put another file in the place of one that the server had downloaded. It was chosen on
-- purpose, so it stays also when files are replaced that the server didn't download. Null for all others.
ALTER TABLE media_link ADD COLUMN exchanged_at BIGINT;

-- When the last round began. What was imported while it ran can need a release that it had seen already.
ALTER TABLE release_feed ADD COLUMN started_at TEXT;

-- The version of a new title that it was added with. Requests for that one count for both.
ALTER TABLE wanted_version ADD COLUMN follows_id VARCHAR(24) REFERENCES wanted_version (id) ON DELETE SET NULL;
CREATE INDEX wanted_version_follows ON wanted_version (follows_id);

-- The release group that is preferred for a season.
CREATE TABLE season_group
(
    version_id    VARCHAR(24) NOT NULL,
    season        INTEGER     NOT NULL,
    -- The order in which the season has this number, empty for the usual one. Each order has its own groups.
    episode_order TEXT        NOT NULL,
    -- Empty when a person wants the next download to decide.
    release_group TEXT        NOT NULL,
    is_chosen     BOOLEAN     NOT NULL,
    -- The episode it was learned from.
    episode_id    VARCHAR(24),
    -- Since when it's preferred. Files from before stay.
    updated_at    TEXT        NOT NULL,
    PRIMARY KEY (version_id, season, episode_order),
    FOREIGN KEY (version_id) REFERENCES wanted_version (id) ON DELETE CASCADE
);

-- What releases of a group usually have, learned from the releases that the server sees.
CREATE TABLE release_group_stats
(
    -- In lower case.
    group_key     TEXT PRIMARY KEY NOT NULL,
    name          TEXT    NOT NULL,
    release_count INTEGER NOT NULL,
    -- JSON: how often each quality, codec and language was seen.
    seen          TEXT    NOT NULL,
    -- A JSON list with the last delays after an episode aired, in minutes.
    delays        TEXT    NOT NULL,
    last_seen_at  TEXT    NOT NULL
);
CREATE INDEX release_group_stats_count ON release_group_stats (release_count);

-- Until when the server looks for what is missing in a file.
ALTER TABLE wanted_item ADD COLUMN improves_until TEXT;

-- When somebody asked for a file of the preferred release group instead of the present one, which only that group can replace then.
ALTER TABLE wanted_item ADD COLUMN replace_requested_at TEXT;

-- ---------- Casts of anime, with the voice actors of dubs ----------

-- What somebody speaks, an ISO 639-1 code. Null when it isn't known, as for most titles.
ALTER TABLE metadata_credit ADD COLUMN language TEXT;

-- Separated by commas. Those with one in common play the same character.
ALTER TABLE metadata_credit ADD COLUMN character_ids TEXT;

-- Of people at AniList. Many of them don't have a TMDB id.
ALTER TABLE tag ADD COLUMN anilist_id INTEGER;
CREATE INDEX idx_tag_anilist ON tag (anilist_id) WHERE anilist_id IS NOT NULL;

-- Titles whose voice actors are asked for at the metadata provider. They stay until there is an answer.
CREATE TABLE title_cast_request
(
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    -- Not before this time.
    due_at      TEXT                    NOT NULL,
    -- How often it was tried without an answer.
    attempts    INTEGER                 NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
CREATE INDEX title_cast_request_due ON title_cast_request (due_at);

-- Anime in the libraries don't wait for their next refresh, which can take months. They're asked for one after the other.
INSERT INTO title_cast_request (metadata_id, due_at, attempts)
SELECT info.metadata_id, strftime('%Y-%m-%dT%H:%M:%S.000000000Z', 'now'), 0
FROM title_search_info AS info
WHERE EXISTS (SELECT 1
              FROM media_link
              WHERE media_link.metadata_id = info.metadata_id
                 OR media_link.root_metadata_id = info.metadata_id)
  AND EXISTS (SELECT 1
              FROM metadata_genre
              JOIN tag ON tag.id = metadata_genre.genre_id
              WHERE metadata_genre.metadata_id = info.metadata_id
                AND tag.type = 'GENRE'
                AND (lower(tag.name) = 'anime'
                  -- The number of animation, whose name depends on the language.
                  OR (info.original_language IN ('ja', 'jpn') AND (tag.tmdb_id = 16 OR lower(tag.name) = 'animation'))));

-- ---------- End of the casts of anime ----------
