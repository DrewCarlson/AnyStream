-- Folders that a user removed from the libraries, so that the configuration doesn't add them again.
CREATE TABLE removed_library_folder
(
    file_path TEXT PRIMARY KEY NOT NULL
);

CREATE INDEX idx_directory_library ON directory (library_id);
CREATE INDEX idx_user_library_library ON user_library (library_id);
CREATE INDEX idx_user_permission_user ON user_permission (user_id);
CREATE INDEX idx_invite_code_user ON invite_code (created_by_user_id);
CREATE INDEX idx_metadata_company_company ON metadata_company (company_id);
