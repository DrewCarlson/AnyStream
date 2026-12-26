-- The household that a user with a login of their own was added to. Unlike household_id, nobody manages them.
ALTER TABLE user ADD COLUMN joined_household_id VARCHAR(24) REFERENCES user (id) ON DELETE SET NULL;
CREATE INDEX idx_user_joined_household ON user (joined_household_id);
