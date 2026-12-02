-- The order of the rows on the home screen and which are hidden, as JSON. Users without an entry see all of them.
CREATE TABLE user_home_layout
(
    user_id VARCHAR(24) PRIMARY KEY NOT NULL,
    rows    TEXT                    NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
