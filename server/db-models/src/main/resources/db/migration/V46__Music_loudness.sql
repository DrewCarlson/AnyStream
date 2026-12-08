-- How loud a file has to be played, from its tags or else measured.
CREATE TABLE music_loudness
(
    media_link_id    VARCHAR(24) PRIMARY KEY NOT NULL,
    file_version     TEXT                    NOT NULL,
    analyzer_version INTEGER                 NOT NULL,
    -- In dB up to the loudness that all tracks should have, NULL when the file is silent or can't be read.
    track_gain       DOUBLE,
    -- The loudest sample, where 1 is the most that can be stored.
    track_peak       DOUBLE,
    -- Only from the tags, otherwise all files of the album decide about it.
    album_gain       DOUBLE,
    album_peak       DOUBLE,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

CREATE TABLE user_music_preferences
(
    user_id     VARCHAR(24) PRIMARY KEY NOT NULL,
    preferences TEXT                    NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES ('loudness.enabled', 'true', 'bool', 'basic', 'libraries',
        'Measure the loudness of music', 'Find out how loud tracks are, from their ReplayGain tags or else by listening to them, so that players can play all of them equally loud.',
        'true', NULL, strftime('%s','now') * 1000);
