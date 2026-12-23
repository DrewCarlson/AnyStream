-- When managed profiles may watch, chosen by the user who manages them.
CREATE TABLE viewing_limit
(
    user_id VARCHAR(24) NOT NULL PRIMARY KEY,
    limits  TEXT        NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

-- Apart from the history, which users can delete.
CREATE TABLE viewing_time
(
    user_id       VARCHAR(24) NOT NULL,
    -- The date in the time zone of the limits.
    day           TEXT        NOT NULL,
    -- With all players together, those that play at the same time count once.
    watched_ms    BIGINT      NOT NULL DEFAULT 0,
    -- Added to the time of this day.
    extra_ms      BIGINT      NOT NULL DEFAULT 0,
    -- Until when watching is allowed outside of the usual hours.
    open_until_at TEXT,
    PRIMARY KEY (user_id, day),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);
