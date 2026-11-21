INSERT INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('streaming.max_video_encodings', '0', 'int', 'advanced', 'performance',
     'Videos converted at once', 'How many streams may convert video at the same time, 0 for no limit.',
     '0', '{"min":0,"max":100}', strftime('%s','now') * 1000),
    ('previews.enabled', 'true', 'bool', 'basic', 'libraries',
     'Pictures for seeking', 'Create small pictures of every video, which players show while seeking.',
     'true', NULL, strftime('%s','now') * 1000);
