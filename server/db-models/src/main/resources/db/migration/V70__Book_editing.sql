ALTER TABLE book_title ADD COLUMN publisher TEXT;
-- An ISO 639-2/T code.
ALTER TABLE book_title ADD COLUMN language TEXT;
ALTER TABLE book_title ADD COLUMN isbn TEXT;

ALTER TABLE audiobook_title ADD COLUMN publisher TEXT;
ALTER TABLE audiobook_title ADD COLUMN language TEXT;
ALTER TABLE audiobook_title ADD COLUMN isbn TEXT;

UPDATE book_title
SET isbn = (SELECT json_extract(book_link.info, '$.isbn')
            FROM book_link
                     JOIN media_link ON media_link.id = book_link.media_link_id
            WHERE media_link.metadata_id = book_title.metadata_id
              AND json_extract(book_link.info, '$.isbn') IS NOT NULL
            LIMIT 1);

UPDATE audiobook_title
SET isbn = (SELECT json_extract(audiobook_file.tags, '$.isbn')
            FROM audiobook_file
                     JOIN media_link ON media_link.id = audiobook_file.media_link_id
            WHERE media_link.metadata_id = audiobook_title.metadata_id
              AND json_extract(audiobook_file.tags, '$.isbn') IS NOT NULL
            LIMIT 1);

-- Whether a user has chosen what was found. It then isn't looked for again, and its title and authors are used as well.
ALTER TABLE book_details ADD COLUMN is_chosen BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE book_details ADD COLUMN title TEXT;
-- A JSON list of names.
ALTER TABLE book_details ADD COLUMN authors TEXT NOT NULL DEFAULT '[]';

-- To find the ebook and the audiobook of the same work.
CREATE INDEX idx_book_details_work ON book_details (work_id);
