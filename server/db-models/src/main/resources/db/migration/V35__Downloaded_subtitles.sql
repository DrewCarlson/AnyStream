-- Subtitles from an online provider. Their files are in the data folder of the server, named by the id.
CREATE TABLE downloaded_subtitle
(
    id                  VARCHAR(24) PRIMARY KEY NOT NULL,
    media_link_id       VARCHAR(24)             NOT NULL,
    provider            TEXT                    NOT NULL,
    provider_file_id    TEXT                    NOT NULL,
    language            TEXT                    NOT NULL,
    title               TEXT,
    is_forced           BOOLEAN                 NOT NULL,
    is_hearing_impaired BOOLEAN                 NOT NULL,
    created_at          TEXT                    NOT NULL,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);
CREATE INDEX idx_downloaded_subtitle_file ON downloaded_subtitle (media_link_id);

-- When subtitles for a new file were looked for without the wish of a user, so that this isn't repeated all the time.
CREATE TABLE subtitle_search
(
    media_link_id VARCHAR(24) NOT NULL,
    language      TEXT        NOT NULL,
    searched_at   TEXT        NOT NULL,
    PRIMARY KEY (media_link_id, language),
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

-- The routes never return the value of a setting that is marked as secret.
INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('subtitles.opensubtitles_key', '', 'string', 'basic', 'subtitles',
     'API key of OpenSubtitles.com', 'Needed to search for subtitles. You get one for free in your account at opensubtitles.com, under "API consumers".',
     '', '{"secret":true}', strftime('%s','now') * 1000),
    ('subtitles.opensubtitles_user', '', 'string', 'basic', 'subtitles',
     'User name at OpenSubtitles.com', 'With an account more subtitles can be downloaded per day. Not the email address.',
     '', NULL, strftime('%s','now') * 1000),
    ('subtitles.opensubtitles_password', '', 'string', 'basic', 'subtitles',
     'Password at OpenSubtitles.com', 'Belongs to the user name.',
     '', '{"secret":true}', strftime('%s','now') * 1000),
    ('subtitles.auto_languages', '', 'string', 'basic', 'subtitles',
     'Languages to download automatically', 'Finds subtitles for videos that were added in the last 7 days and have none in these languages, like "en, de". Leave it empty to turn this off.',
     '', NULL, strftime('%s','now') * 1000);
