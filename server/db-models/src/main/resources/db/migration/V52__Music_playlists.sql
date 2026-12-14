-- Playlists have either movies and episodes or tracks, because different players go through them.
ALTER TABLE user_list ADD COLUMN kind TEXT NOT NULL DEFAULT 'VIDEO';
