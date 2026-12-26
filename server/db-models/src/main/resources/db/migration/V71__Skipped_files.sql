-- How many files of each unsupported type the last scan found directly in a folder.
CREATE TABLE skipped_file
(
    directory_id VARCHAR(24) NOT NULL,
    extension    TEXT        NOT NULL,
    file_count   INTEGER     NOT NULL,
    PRIMARY KEY (directory_id, extension),
    FOREIGN KEY (directory_id) REFERENCES directory (id) ON DELETE CASCADE
);
