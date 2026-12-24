-- Users who want to see trailers before a movie. Without a row it starts at once.
CREATE TABLE user_cinema_mode
(
    user_id VARCHAR(24) PRIMARY KEY NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES ('cinema.pre_roll_folder', '', 'string', 'advanced', 'streaming',
        'Folder with videos before a movie',
        'One of them plays right before the movie for users who have turned on cinema mode. Empty for none.',
        '', '{"format":"folder"}', strftime('%s','now') * 1000);
