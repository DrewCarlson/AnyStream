-- =============================================================================
-- V3: Make `metadata.id` an opaque public identifier; move the canonical
-- provider-scoped form (`wire:movie:N`) into a new `metadata.remote_id`
-- column. Foreign keys (`metadata.parent_id`, `metadata.root_id`,
-- `media_link.metadata_id`, `media_link.root_metadata_id`,
-- `metadata_field_source.metadata_id`, `metadata_image.metadata_id`) are
-- rewritten to reference the new opaque ids in lockstep.
--
-- Rationale: the public id is what front-end routes and external consumers
-- key on, so it should be stable and provider-agnostic. Refresh idempotency
-- (the original reason `id` was the RemoteId) still works because the
-- writer now does `INSERT … ON CONFLICT(remote_id) DO UPDATE`.
-- =============================================================================

-- 1. Add the new column. Rows in `metadata` today have `id` shaped like
-- `wire:movie:N`; that becomes the new `remote_id`.
ALTER TABLE metadata ADD COLUMN remote_id TEXT;

-- 2. Build a one-to-one mapping table: every existing metadata row gets a
-- fresh 24-char hex id (matching the application's ObjectId.toString()).
-- We carry the old id alongside so every FK rewrite can join through it.
CREATE TEMP TABLE metadata_id_map
(
    old_id TEXT NOT NULL PRIMARY KEY,
    new_id TEXT NOT NULL
);

INSERT INTO metadata_id_map (old_id, new_id)
SELECT id, lower(hex(randomblob(12)))
FROM metadata;

-- 3. Populate the new `remote_id` column from the existing id, then swap
-- the id for the freshly-minted opaque value.
UPDATE metadata
SET remote_id = id,
    id = (SELECT new_id FROM metadata_id_map WHERE old_id = metadata.id);

-- 4. Rewrite parent / root pointers in the same row (self-referential FK).
UPDATE metadata
SET parent_id = (SELECT new_id FROM metadata_id_map WHERE old_id = metadata.parent_id)
WHERE parent_id IS NOT NULL;

UPDATE metadata
SET root_id = (SELECT new_id FROM metadata_id_map WHERE old_id = metadata.root_id)
WHERE root_id IS NOT NULL;

-- 5. Rewrite all external FK references.
UPDATE media_link
SET metadata_id = (SELECT new_id FROM metadata_id_map WHERE old_id = media_link.metadata_id)
WHERE metadata_id IS NOT NULL;

UPDATE media_link
SET root_metadata_id = (SELECT new_id FROM metadata_id_map WHERE old_id = media_link.root_metadata_id)
WHERE root_metadata_id IS NOT NULL;

UPDATE metadata_field_source
SET metadata_id = (SELECT new_id FROM metadata_id_map WHERE old_id = metadata_field_source.metadata_id);

UPDATE metadata_image
SET metadata_id = (SELECT new_id FROM metadata_id_map WHERE old_id = metadata_image.metadata_id);

DROP TABLE metadata_id_map;

-- 6. Lock the new shape in. `remote_id` is the upsert key; uniqueness is
-- required so the writer's ON CONFLICT clause works. Existing rows that
-- predate provider association may have null `remote_id`; SQLite UNIQUE
-- treats nulls as distinct so this is safe.
CREATE UNIQUE INDEX idx_metadata_remote_id ON metadata (remote_id);
