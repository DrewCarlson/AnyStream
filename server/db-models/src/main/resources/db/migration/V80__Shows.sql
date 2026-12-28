-- Whether the server looks for it. For episodes, what the rule and the choices of the show say. Written by the server only.
-- Without a value, nothing is searched: rows of episodes can exist already, as restoring a file creates one.
ALTER TABLE wanted_item ADD COLUMN is_monitored BOOLEAN NOT NULL DEFAULT FALSE;
-- For a movie, its version alone decides.
UPDATE wanted_item SET is_monitored = TRUE
WHERE metadata_id IN (SELECT id FROM metadata WHERE media_type = 'MOVIE');

-- Whether sites have another show of the same name, so that a release needs a year, a country or an id.
-- Null until it was checked. NONE, FOUND, or ACCEPTED when a person said that the releases are right.
ALTER TABLE wanted_title ADD COLUMN namesake TEXT;

-- Until when episodes that metadata adds are searched although they're old. Only set when a person also wanted the missing ones,
-- as the metadata of a new show still arrives then.
ALTER TABLE wanted_version ADD COLUMN takes_old_until TEXT;

-- The numbers that sites mostly use, which can differ from those of the library.
CREATE TABLE release_order
(
    -- The show.
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The id that the provider has for the order, null when it doesn't know one.
    order_id    TEXT,
    -- Where each episode is, a JSON list. The id of the episode is null for those that the show doesn't have.
    places      TEXT NOT NULL,
    loaded_at   TEXT NOT NULL,
    FOREIGN KEY (metadata_id) REFERENCES wanted_title (metadata_id) ON DELETE CASCADE
);

-- Seasons that differ from the rule of their show, also for episodes that are added later.
CREATE TABLE monitored_season
(
    -- The show.
    metadata_id   VARCHAR(24) NOT NULL,
    season        INTEGER     NOT NULL,
    -- The order in which the season has this number, empty for the usual one. In another order the choice doesn't count.
    episode_order TEXT        NOT NULL,
    is_monitored  BOOLEAN     NOT NULL,
    chosen_at     TEXT        NOT NULL,
    -- The person who chose it, null for an import.
    user_id       VARCHAR(24),
    PRIMARY KEY (metadata_id, season),
    FOREIGN KEY (metadata_id) REFERENCES wanted_title (metadata_id) ON DELETE CASCADE
);

-- Episodes that differ from the rule of their show. They keep that in every order.
CREATE TABLE monitored_episode
(
    episode_id   VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The show.
    metadata_id  VARCHAR(24) NOT NULL,
    is_monitored BOOLEAN     NOT NULL,
    chosen_at    TEXT        NOT NULL,
    user_id      VARCHAR(24),
    FOREIGN KEY (episode_id) REFERENCES metadata (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES wanted_title (metadata_id) ON DELETE CASCADE
);
CREATE INDEX monitored_episode_metadata_id ON monitored_episode (metadata_id);

-- An update must not start anything.
UPDATE wanted_version SET is_monitored = FALSE
WHERE metadata_id IN (SELECT id FROM metadata WHERE media_type = 'TV_SHOW');
