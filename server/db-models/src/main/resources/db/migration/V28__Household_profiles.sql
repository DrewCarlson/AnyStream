-- The user who manages the profile, null for users who sign in by themselves.
ALTER TABLE user ADD COLUMN household_id VARCHAR(24) REFERENCES user (id) ON DELETE CASCADE;
ALTER TABLE user ADD COLUMN pin_hash TEXT;
ALTER TABLE user ADD COLUMN avatar_color TEXT;
CREATE INDEX idx_user_household ON user (household_id);
