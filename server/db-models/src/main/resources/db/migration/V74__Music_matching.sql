-- Whether a user has chosen what was found. It then isn't looked for again, and the title and artist of an album are used as well.
ALTER TABLE music_details ADD COLUMN is_chosen BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE music_details ADD COLUMN title TEXT;
ALTER TABLE music_details ADD COLUMN artist TEXT;
