-- Each row is an account now, and a site can have several.

-- The way to connect to the site, as the search library calls it.
ALTER TABLE release_provider ADD COLUMN route_id TEXT;
UPDATE release_provider SET route_id = id;

-- What else the user signs in with, as encrypted JSON. The key of an API stays in "secret".
ALTER TABLE release_provider ADD COLUMN credentials TEXT;

-- Where they were entered for, like "https://site.test:443". They have to be entered again when the site has another address. Null for
-- those from before, until the server has started.
ALTER TABLE release_provider ADD COLUMN credentials_origin TEXT;

-- What a person calls it, null for the name of the site.
ALTER TABLE release_provider ADD COLUMN name TEXT;

-- Of the browser that the cookies are from.
ALTER TABLE release_provider ADD COLUMN user_agent TEXT;

-- Whether the account may post thanks, which some sites need before a download.
ALTER TABLE release_provider ADD COLUMN allows_thanks BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE release_provider ADD COLUMN thanks_comment TEXT;

-- What the site needs to find the release again, encrypted. The link is only set for those that were stored before.
ALTER TABLE release_search_result ADD COLUMN reference TEXT;

-- Releases that thanks could have been posted for. Only a person loads them again.
CREATE TABLE release_thanks
(
    provider_id VARCHAR(24) NOT NULL,
    release_key TEXT        NOT NULL,
    tried_at    TEXT        NOT NULL,
    PRIMARY KEY (provider_id, release_key)
);
