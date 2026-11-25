INSERT OR IGNORE INTO setting (key, value, type, tier, category, title, description, default_value, constraints, updated_at)
VALUES
    ('backups.interval', '"24h"', 'duration', 'basic', 'backups',
     'Automatic backups', 'How often the database is saved, 0 to turn it off.',
     '"24h"', NULL, strftime('%s','now') * 1000),
    ('backups.kept', '7', 'int', 'basic', 'backups',
     'Automatic backups to keep', 'The oldest ones are deleted. Backups that you create yourself are always kept.',
     '7', '{"min":1,"max":100}', strftime('%s','now') * 1000);
