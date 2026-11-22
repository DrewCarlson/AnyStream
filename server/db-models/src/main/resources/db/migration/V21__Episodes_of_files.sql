-- The episodes of a file after its first one, which is media_link.metadata_id.
CREATE TABLE media_link_episode
(
    media_link_id VARCHAR(24) NOT NULL,
    metadata_id   VARCHAR(24) NOT NULL,
    position      INTEGER     NOT NULL,
    PRIMARY KEY (media_link_id, metadata_id),
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_media_link_episode_metadata ON media_link_episode (metadata_id);

-- Files like "S01E01-E02", "S01E01 & S01E02" and "S01E01-02-03" were only linked to their first episode.
WITH named_file AS (
    SELECT media_link.id AS id,
           metadata.id AS metadata_id,
           metadata.parent_id AS season_id,
           metadata."index" AS number,
           printf('%02d', metadata."index") AS padded_number,
           lower(replace(file_path, rtrim(file_path, replace(replace(file_path, '/', ''), '\', '')), '')) AS name,
           printf('s%02de', metadata.parent_index) AS season_name,
           printf('%dx', metadata.parent_index) AS short_name
    FROM media_link
    JOIN metadata ON metadata.id = media_link.metadata_id
    WHERE metadata.media_type = 'TV_EPISODE'
      AND media_link.descriptor = 0
), name_end AS (
    -- What follows the first episode.
    SELECT id, season_id, number, season_name AS prefix,
           substr(name, instr(name, season_name || padded_number) + length(season_name || padded_number)) AS text
    FROM named_file
    WHERE instr(name, season_name || padded_number) > 0
    UNION ALL
    SELECT id, season_id, number, short_name,
           substr(name, instr(name, short_name || padded_number) + length(short_name || padded_number))
    FROM named_file
    WHERE instr(name, short_name || padded_number) > 0
), spaced_name AS (
    -- Everything between two episodes becomes a space, except for a "-" without spaces.
    SELECT id, season_id, number, prefix,
           replace(replace(replace(replace(replace(replace(text, '.', ' '), '&', ' '), '+', ' '), ' - ', ' '), '  ', ' '), '  ', ' ') AS text
    FROM name_end
), episode_file AS (
    -- All forms become "-02-03". A number behind a space can be something else.
    SELECT id, season_id, number,
           replace(replace(replace(replace(text, '-' || prefix, '-'), ' ' || prefix, '-'), '-e', '-'), ' e', '-') AS text
    FROM spaced_name
), last_episode AS (
    -- Every number of "-02-03" could be the last one.
    SELECT file.id, file.season_id, file.number, MAX(last."index") AS last_number
    FROM episode_file AS file
    JOIN metadata AS last ON last.parent_id = file.season_id AND last.media_type = 'TV_EPISODE'
        AND last."index" BETWEEN file.number + 1 AND file.number + 9
    WHERE file.text GLOB printf('-%02d[^0-9a-z]*', last."index")
       OR file.text GLOB (
           SELECT group_concat(printf('-%02d', "index"), '')
           FROM (
               SELECT "index" FROM metadata
               WHERE parent_id = file.season_id AND media_type = 'TV_EPISODE'
                 AND "index" BETWEEN file.number + 1 AND last."index"
               ORDER BY "index"
           )
       ) || '[^0-9a-z]*'
    GROUP BY file.id
)
INSERT INTO media_link_episode (media_link_id, metadata_id, position)
SELECT file.id, episode.id, episode."index" - file.number
FROM last_episode AS file
JOIN metadata AS episode ON episode.parent_id = file.season_id AND episode.media_type = 'TV_EPISODE'
    AND episode."index" BETWEEN file.number + 1 AND file.last_number;

DROP VIEW tv_episode_availability;
CREATE VIEW tv_episode_availability AS
WITH episode_file AS (
    SELECT id AS media_link_id, metadata_id FROM media_link WHERE missing_since IS NULL
    UNION ALL
    SELECT media_link_episode.media_link_id, media_link_episode.metadata_id
    FROM media_link_episode
             JOIN media_link ON media_link.id = media_link_episode.media_link_id
    WHERE media_link.missing_since IS NULL
)
SELECT m.id                                          AS episode_id,
       m.parent_id                                   AS season_id,
       m.root_id                                     AS show_id,
       m.title                                       AS title,
       m."index"                                     AS episode_index,
       m.parent_index                                AS season_index,
       ml.id                                         AS media_link_id,
       ml.lifecycle_state                            AS lifecycle_state,
       CASE WHEN ml.id IS NOT NULL THEN 1 ELSE 0 END AS is_available
FROM metadata m
         LEFT JOIN episode_file ON episode_file.metadata_id = m.id
         LEFT JOIN media_link ml ON ml.id = episode_file.media_link_id
WHERE m.media_type = 'TV_EPISODE';
