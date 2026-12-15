-- The secret in the address of the calendar with upcoming episodes, for users who have turned it on.
CREATE TABLE calendar_feed
(
    user_id VARCHAR(24) PRIMARY KEY NOT NULL,
    token   TEXT                    NOT NULL UNIQUE,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
