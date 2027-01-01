CREATE TABLE tv_channel (
    id TEXT PRIMARY KEY NOT NULL,
    owner VARCHAR(24) NOT NULL REFERENCES user(id) ON DELETE CASCADE,
    revision BIGINT NOT NULL,
    definition TEXT NOT NULL,
    -- What follows at base_ms. The airings since then tell the rest.
    rotation TEXT NOT NULL,
    base_ms BIGINT NOT NULL,
    through_ms BIGINT NOT NULL
);

CREATE TABLE tv_airing (
    channel TEXT NOT NULL REFERENCES tv_channel(id) ON DELETE CASCADE,
    start_ms BIGINT NOT NULL,
    end_ms BIGINT NOT NULL CHECK(end_ms > start_ms),
    file_key TEXT,
    item_key TEXT,
    -- What a program was taken from. Fillers, bumpers and breaks have none.
    pool TEXT,
    PRIMARY KEY(channel, start_ms)
);
CREATE INDEX tv_airing_end ON tv_airing(channel, end_ms);

CREATE TABLE tv_profile_channel (
    profile VARCHAR(24) NOT NULL REFERENCES user(id) ON DELETE CASCADE,
    channel TEXT NOT NULL,
    preferences TEXT NOT NULL,
    PRIMARY KEY(profile, channel)
);

-- Channels of other sources aren't in tv_channel, so this can't be a foreign key.
CREATE TRIGGER tv_channel_deleted AFTER DELETE ON tv_channel
BEGIN
    DELETE FROM tv_profile_channel WHERE channel = OLD.id;
END;

CREATE TABLE tv_catalog (
    version INTEGER PRIMARY KEY,
    etag TEXT,
    catalog TEXT NOT NULL
);

CREATE TABLE metadata_keyword (
    metadata_id VARCHAR(24) NOT NULL REFERENCES metadata(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    PRIMARY KEY (metadata_id, name)
);

-- Of its origin, not where it was released. Codes with two capital letters.
CREATE TABLE metadata_country (
    metadata_id VARCHAR(24) NOT NULL REFERENCES metadata(id) ON DELETE CASCADE,
    code VARCHAR(2) NOT NULL,
    PRIMARY KEY (metadata_id, code)
);

-- How often a title came without its countries or the ids of its networks. The provider adds them later, so it's asked
-- again a few times.
CREATE TABLE metadata_retry (
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL REFERENCES metadata(id) ON DELETE CASCADE,
    attempts INTEGER NOT NULL
);

-- What was watched on a channel. It changes neither what is marked as watched nor which file is played next.
ALTER TABLE playback_history ADD COLUMN is_live BOOLEAN NOT NULL DEFAULT FALSE;

-- Earlier imports discarded Wire's keywords and countries. Reuse the normal refresh queue and preserve earlier deadlines. The genres
-- that most keyword templates are about come first. A title waits until its next refresh is later than due_ms.
CREATE TABLE metadata_refill (
    metadata_id VARCHAR(24) PRIMARY KEY NOT NULL REFERENCES metadata(id) ON DELETE CASCADE,
    due_ms BIGINT NOT NULL
);

INSERT INTO metadata_refill (metadata_id, due_ms)
SELECT id, CAST(strftime('%s', 'now') AS INTEGER) * 1000 +
           ROW_NUMBER() OVER (
               ORDER BY EXISTS (SELECT 1 FROM metadata_genre
                                JOIN tag ON tag.id = metadata_genre.genre_id
                                WHERE metadata_genre.metadata_id = metadata.id
                                  AND tag.name IN ('Animation', 'Comedy', 'Crime', 'Documentary')) DESC,
                        created_at DESC, id
           ) * 20000
FROM metadata
WHERE parent_id IS NULL AND remote_id LIKE 'wire:%'
  AND media_type IN ('MOVIE', 'TV_SHOW')
  AND EXISTS (SELECT 1 FROM media_link
              WHERE media_link.metadata_id = metadata.id OR media_link.root_metadata_id = metadata.id);

UPDATE metadata
SET next_refresh_at = metadata_refill.due_ms
FROM metadata_refill
WHERE metadata.id = metadata_refill.metadata_id
  AND (metadata.next_refresh_at IS NULL OR metadata.next_refresh_at > metadata_refill.due_ms);
