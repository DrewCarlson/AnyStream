CREATE TABLE metadata_network
(
    metadata_id    VARCHAR(24) NOT NULL,
    position       INTEGER     NOT NULL,
    name           TEXT        NOT NULL,
    tmdb_id        INTEGER,
    origin_country TEXT,
    PRIMARY KEY (metadata_id, position),
    FOREIGN KEY (metadata_id) REFERENCES metadata (id) ON DELETE CASCADE
);

CREATE INDEX idx_metadata_network_tmdb ON metadata_network (tmdb_id);

INSERT INTO metadata_network (metadata_id, position, name)
SELECT id, 0, trim(network) FROM metadata WHERE trim(network) <> '';
