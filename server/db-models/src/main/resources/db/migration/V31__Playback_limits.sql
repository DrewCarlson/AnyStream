-- Users without a row have no limits.
CREATE TABLE user_limits
(
    user_id         VARCHAR(24) PRIMARY KEY NOT NULL,
    max_streams     INTEGER,
    -- In bits per second.
    max_bitrate     INTEGER,
    allows_encoding BOOLEAN                 NOT NULL,
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE
);

INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('streaming.remote_max_mbps', '0', 'int', 'basic', 'streaming',
     'Bandwidth outside the home', 'The most Mbps that each stream may use outside of your home network, 0 for no limit.',
     '0', '{"min":0,"max":1000}', strftime('%s','now') * 1000),
    ('streaming.local_networks', '127.0.0.0/8, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16, ::1, fc00::/7, fe80::/10',
     'string', 'advanced', 'streaming',
     'Home network', 'The addresses and networks that count as at home, separated by commas. Private addresses are the default.',
     '127.0.0.0/8, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 169.254.0.0/16, ::1, fc00::/7, fe80::/10',
     '{"format":"networks"}', strftime('%s','now') * 1000);
