-- What administrators have chosen for the plugins in the folder of the server. One without a row was never enabled.
CREATE TABLE server_plugin
(
    -- From the manifest of the plugin.
    id         TEXT PRIMARY KEY NOT NULL,
    is_enabled BOOLEAN          NOT NULL,
    -- The changed settings as a JSON object of strings, they can contain secrets.
    settings   TEXT             NOT NULL
);
