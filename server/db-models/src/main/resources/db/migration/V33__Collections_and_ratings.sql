-- Collections that people make themselves. Those that a provider knows are in metadata_collection.
CREATE TABLE title_collection
(
    id          VARCHAR(24) PRIMARY KEY NOT NULL,
    name        TEXT                    NOT NULL,
    description TEXT,
    -- A smart collection contains what the filter finds in the library, both are null for all others.
    library_id  VARCHAR(24),
    filter      TEXT,
    created_at  TEXT                    NOT NULL,
    FOREIGN KEY (library_id) REFERENCES library (id) ON DELETE CASCADE,
    CHECK ((library_id IS NULL) = (filter IS NULL))
);
CREATE INDEX title_collection_library_id_idx ON title_collection (library_id);

-- Movies and shows. They stay there while their files are missing.
CREATE TABLE title_collection_item
(
    collection_id VARCHAR(24) NOT NULL,
    metadata_id   VARCHAR(24) NOT NULL,
    position      INTEGER     NOT NULL,
    PRIMARY KEY (collection_id, metadata_id),
    FOREIGN KEY (collection_id) REFERENCES title_collection (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
CREATE INDEX title_collection_item_metadata_id_idx ON title_collection_item (metadata_id);

-- What users think of a movie or show.
CREATE TABLE user_rating
(
    user_id     VARCHAR(24) NOT NULL,
    metadata_id VARCHAR(24) NOT NULL,
    rating      INTEGER     NOT NULL CHECK (rating BETWEEN 1 AND 10),
    rated_at    TEXT        NOT NULL,
    PRIMARY KEY (user_id, metadata_id),
    FOREIGN KEY (user_id) REFERENCES user (id) ON DELETE CASCADE,
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);
CREATE INDEX user_rating_metadata_id_idx ON user_rating (metadata_id);
