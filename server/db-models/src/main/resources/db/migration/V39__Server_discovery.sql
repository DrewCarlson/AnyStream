INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('discovery.enabled', 'true', 'bool', 'basic', 'network',
     'Announce in the local network', 'Apps in the same network list this server, so that nobody has to type its address.',
     'true', NULL, strftime('%s','now') * 1000),
    ('discovery.name', 'AnyStream', 'string', 'basic', 'network',
     'Name in the local network', 'What the apps call this server. Everyone in the network can see it.',
     'AnyStream', NULL, strftime('%s','now') * 1000);
