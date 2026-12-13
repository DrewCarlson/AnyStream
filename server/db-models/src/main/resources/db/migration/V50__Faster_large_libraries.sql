-- SQLite only uses a partial index when the query contains its condition as it is, see SqliteJobDao.claim().
DROP INDEX idx_job_pickup;
DROP INDEX idx_job_pickup_priority;
CREATE INDEX idx_job_claim ON job (stage, priority, next_attempt_at, root_job_id, id) WHERE state = 'PENDING';

CREATE INDEX idx_stream_encoding_media_link ON stream_encoding (media_link_id);

-- Deleting a title or a file looks for its rows in all of these.
CREATE INDEX idx_playback_state_media_link ON playback_state (media_link_id);
CREATE INDEX idx_offline_playback_media_link ON offline_playback (media_link_id);
CREATE INDEX idx_download_conversion_media_link ON download_conversion (media_link_id);
CREATE INDEX idx_reading_state_media_link ON reading_state (media_link_id);
CREATE INDEX idx_playback_state_metadata ON playback_state (metadata_id);
CREATE INDEX idx_watched_media_metadata ON watched_media (metadata_id);
CREATE INDEX idx_hidden_next_up_metadata ON hidden_next_up (metadata_id);
CREATE INDEX idx_user_title_tracks_metadata ON user_title_tracks (metadata_id);
CREATE INDEX idx_forgotten_position_metadata ON forgotten_position (metadata_id);
CREATE INDEX idx_audiobook_state_metadata ON audiobook_state (metadata_id);
CREATE INDEX idx_reading_state_metadata ON reading_state (metadata_id);

-- Nothing searches in these.
DROP TRIGGER metadata_fts_ai;
DROP TRIGGER metadata_fts_ad;
DROP TRIGGER metadata_fts_au;
DROP TABLE metadata_fts;
DROP TRIGGER media_link_fts_ai;
DROP TRIGGER media_link_fts_ad;
DROP TRIGGER media_link_fts_au;
DROP TABLE media_link_fts;

-- Shares its rowids with metadata, so that the triggers don't have to search for the id.
DROP TRIGGER create_searchable_content;
DROP TRIGGER update_searchable_content;
DROP TRIGGER delete_searchable_content;
DROP TRIGGER delete_metadata;
DROP TABLE searchable_content;
CREATE VIRTUAL TABLE searchable_content USING fts5
(
    id UNINDEXED,
    content,
    media_type
);

INSERT INTO searchable_content(rowid, id, media_type, content)
SELECT rowid, id, media_type, title || COALESCE(' ' || NULLIF(original_title, title), '') FROM metadata;

CREATE TRIGGER create_searchable_content
    AFTER INSERT
    ON metadata
    FOR EACH ROW
BEGIN
    INSERT INTO searchable_content(rowid, id, media_type, content)
    VALUES (NEW.rowid, NEW.id, NEW.media_type, NEW.title || COALESCE(' ' || NULLIF(NEW.original_title, NEW.title), ''));
END;

CREATE TRIGGER update_searchable_content
    AFTER UPDATE OF title, original_title
    ON metadata
    FOR EACH ROW
    WHEN NEW.title IS NOT OLD.title OR NEW.original_title IS NOT OLD.original_title
BEGIN
    UPDATE searchable_content
    SET content = NEW.title || COALESCE(' ' || NULLIF(NEW.original_title, NEW.title), '')
    WHERE rowid = NEW.rowid;
END;

CREATE TRIGGER delete_searchable_content
    AFTER DELETE
    ON metadata
    FOR EACH ROW
BEGIN
    DELETE FROM searchable_content WHERE rowid = OLD.rowid;
END;

CREATE TRIGGER delete_metadata
    AFTER DELETE
    ON metadata
    FOR EACH ROW
BEGIN
    DELETE FROM metadata WHERE root_id = OLD.id OR parent_id = OLD.id;
END;
