-- The youngest age that a movie or show is rated for, null when it isn't known. The server fills it in when it starts.
ALTER TABLE metadata ADD COLUMN min_age INTEGER;
-- Null for ratings from before, nearly all of them are from the US.
ALTER TABLE metadata ADD COLUMN content_rating_country VARCHAR(2);

-- Users without a row can see everything.
CREATE TABLE user_access
(
    user_id        VARCHAR(24) PRIMARY KEY NOT NULL,
    max_age        INTEGER,
    allows_unrated BOOLEAN                 NOT NULL,
    all_libraries  BOOLEAN                 NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

-- What users without access to all libraries can see.
CREATE TABLE user_library
(
    user_id    VARCHAR(24) NOT NULL,
    library_id VARCHAR(24) NOT NULL,
    PRIMARY KEY (user_id, library_id),
    FOREIGN KEY (user_id) REFERENCES user_access (user_id) ON DELETE CASCADE,
    FOREIGN KEY (library_id) REFERENCES library (id) ON DELETE CASCADE
);

-- The limits of the user who signs up with the invite as JSON, null for none.
ALTER TABLE invite_code ADD COLUMN access TEXT;
