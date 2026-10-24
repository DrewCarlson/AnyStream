DROP TABLE job_log;

CREATE INDEX idx_library_run_scope ON library_run (library_id, directory_id, kind, id);

CREATE TRIGGER library_activity_delete_library AFTER DELETE ON library
BEGIN
    DELETE FROM job WHERE library_id = OLD.id;
    DELETE FROM library_run WHERE library_id = OLD.id;
END;

CREATE TRIGGER library_activity_delete_directory AFTER DELETE ON directory
BEGIN
    DELETE FROM job WHERE directory_id = OLD.id;
    DELETE FROM library_run WHERE directory_id = OLD.id;
END;
