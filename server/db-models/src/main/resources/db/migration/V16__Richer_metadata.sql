ALTER TABLE metadata ADD COLUMN original_title TEXT;
ALTER TABLE metadata ADD COLUMN tagline TEXT;
ALTER TABLE metadata ADD COLUMN trailer_id TEXT;
ALTER TABLE metadata ADD COLUMN show_status TEXT;
ALTER TABLE metadata ADD COLUMN network TEXT;

CREATE TABLE metadata_rating
(
    metadata_id VARCHAR(24) NOT NULL,
    source      TEXT        NOT NULL,
    value       DOUBLE      NOT NULL,
    votes       INTEGER,
    PRIMARY KEY (metadata_id, source),
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

-- Remote ids, so that titles which are added to the library later are found too.
CREATE TABLE metadata_recommendation
(
    metadata_id VARCHAR(24) NOT NULL,
    remote_id   TEXT        NOT NULL,
    position    INTEGER     NOT NULL,
    PRIMARY KEY (metadata_id, remote_id),
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE TABLE metadata_collection
(
    id        VARCHAR(24) PRIMARY KEY NOT NULL,
    remote_id TEXT                    NOT NULL UNIQUE,
    name      TEXT                    NOT NULL
);

CREATE TABLE metadata_collection_item
(
    collection_id VARCHAR(24) NOT NULL,
    remote_id     TEXT        NOT NULL,
    PRIMARY KEY (collection_id, remote_id),
    FOREIGN KEY (collection_id) REFERENCES metadata_collection (id) ON DELETE CASCADE
);

CREATE INDEX idx_metadata_collection_item_remote_id ON metadata_collection_item (remote_id);
CREATE INDEX idx_metadata_genre_metadata ON metadata_genre (metadata_id);
CREATE INDEX idx_metadata_genre_genre ON metadata_genre (genre_id);
CREATE INDEX idx_metadata_company_metadata ON metadata_company (metadata_id);
CREATE INDEX idx_metadata_credit_person ON metadata_credit (person_id);

-- Titles are also found by their original name. Every update of the search table reads all of it,
-- so it is left alone unless a name changed.
DROP TRIGGER create_searchable_content;
CREATE TRIGGER create_searchable_content
    AFTER INSERT
    ON metadata
    FOR EACH ROW
BEGIN
    INSERT INTO searchable_content(id, media_type, content)
    VALUES (NEW.id, NEW.media_type, NEW.title || COALESCE(' ' || NULLIF(NEW.original_title, NEW.title), ''));
END;

DROP TRIGGER update_searchable_content;
CREATE TRIGGER update_searchable_content
    AFTER UPDATE OF title, original_title
    ON metadata
    FOR EACH ROW
    WHEN NEW.title IS NOT OLD.title OR NEW.original_title IS NOT OLD.original_title
BEGIN
    UPDATE searchable_content
    SET content = NEW.title || COALESCE(' ' || NULLIF(NEW.original_title, NEW.title), '')
    WHERE id = NEW.id;
END;

-- Refresh the titles one after the other, 20 seconds apart, starting with the newest.
UPDATE metadata
SET next_refresh_at = CAST(strftime('%s', 'now') AS INTEGER) * 1000 + spread.position * 20000
FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY created_at DESC, id) AS position
      FROM metadata
      WHERE parent_id IS NULL
        AND remote_id IS NOT NULL
        AND media_type IN ('MOVIE', 'TV_SHOW')) AS spread
WHERE metadata.id = spread.id;
