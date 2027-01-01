-- Tells whether a file at the old path is the one that was in the recycle bin. Null if it isn't known.
ALTER TABLE recycled_file ADD COLUMN modified_at BIGINT;
