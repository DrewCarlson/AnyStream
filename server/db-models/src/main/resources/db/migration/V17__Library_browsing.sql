CREATE INDEX idx_metadata_type ON metadata (media_type, created_at);
CREATE INDEX idx_media_link_directory ON media_link (directory_id);

-- The type has to be part of these, or SQLite prefers the index above and reads every episode.
DROP INDEX idx_metadata_root;
DROP INDEX idx_metadata_parent;
CREATE INDEX idx_metadata_root ON metadata (root_id, media_type);
CREATE INDEX idx_metadata_parent ON metadata (parent_id, media_type);

-- Positions used to stay with the old title when their file was matched to another one.
UPDATE playback_state
SET metadata_id = media_link.metadata_id
FROM media_link
WHERE media_link.id = playback_state.media_link_id
  AND media_link.metadata_id <> playback_state.metadata_id;

-- Shares its rowids with tag, so that the triggers don't have to search for the id.
CREATE VIRTUAL TABLE searchable_person USING fts5
(
    id UNINDEXED,
    name
);

INSERT INTO searchable_person(rowid, id, name)
SELECT rowid, id, name FROM tag WHERE type = 'PERSON';

CREATE TRIGGER create_searchable_person
    AFTER INSERT
    ON tag
    FOR EACH ROW
    WHEN NEW.type = 'PERSON'
BEGIN
    INSERT INTO searchable_person(rowid, id, name) VALUES (NEW.rowid, NEW.id, NEW.name);
END;

CREATE TRIGGER update_searchable_person
    AFTER UPDATE OF name
    ON tag
    FOR EACH ROW
    WHEN NEW.type = 'PERSON' AND NEW.name <> OLD.name
BEGIN
    UPDATE searchable_person SET name = NEW.name WHERE rowid = NEW.rowid;
END;

CREATE TRIGGER delete_searchable_person
    AFTER DELETE
    ON tag
    FOR EACH ROW
    WHEN OLD.type = 'PERSON'
BEGIN
    DELETE FROM searchable_person WHERE rowid = OLD.rowid;
END;
