-- How the episodes of a show are arranged. A show without a row is in the default order of its provider, like null.
CREATE TABLE show_order
(
    metadata_id   VARCHAR(24) PRIMARY KEY NOT NULL,
    -- The order that the show is meant to have. Every refresh asks the provider for it.
    display_order TEXT,
    -- The one that its seasons and episodes are stored in, which changes with a refresh.
    applied_order TEXT,
    -- The one that the numbers in the names of its files belong to.
    file_order    TEXT,
    -- Whether an administrator chose the order. It never changes by itself then.
    is_chosen     BOOLEAN NOT NULL DEFAULT FALSE,
    -- What has to be shown with the applied order, a JSON list.
    sources       TEXT    NOT NULL DEFAULT '[]',
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
