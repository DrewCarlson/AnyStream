-- The music for the page of a movie or show, by the folder that it was found next to.
CREATE TABLE theme_music
(
    directory_id VARCHAR(24) PRIMARY KEY NOT NULL,
    file_path    TEXT                    NOT NULL,
    FOREIGN KEY (directory_id) REFERENCES directory (id) ON DELETE CASCADE
);
