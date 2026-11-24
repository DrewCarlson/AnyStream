-- What can be skipped in files without named chapters.
CREATE TABLE detected_marker
(
    media_link_id VARCHAR(24) NOT NULL,
    type          TEXT        NOT NULL,
    start_ms      BIGINT      NOT NULL,
    end_ms        BIGINT      NOT NULL,
    PRIMARY KEY (media_link_id, type),
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

-- Which version of a file was analyzed, by which version of the detector, and how an episode sounds.
-- The title is the film or season it was compared as, or NULL until that has happened.
CREATE TABLE marker_scan
(
    media_link_id    VARCHAR(24) PRIMARY KEY NOT NULL,
    file_version     TEXT                    NOT NULL,
    detector_version INTEGER                 NOT NULL,
    title_id         VARCHAR(24),
    fingerprint      BLOB,
    FOREIGN KEY (media_link_id) REFERENCES media_link (id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES ('markers.enabled', 'true', 'bool', 'basic', 'libraries',
        'Find intros and credits', 'Compare the sound of episodes and look at the end of films, so that players can offer to skip parts.',
        'true', NULL, strftime('%s','now') * 1000);
