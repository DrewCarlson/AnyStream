-- The arguments of the job that ended with the problem, so that it can be started again as what it was.
ALTER TABLE media_link_problem ADD COLUMN payload TEXT;

-- Which version of the server's rules the tags were read with, files with a lower one are read again.
ALTER TABLE book_link ADD COLUMN reader_version INTEGER NOT NULL DEFAULT 0;
ALTER TABLE audiobook_file ADD COLUMN reader_version INTEGER NOT NULL DEFAULT 0;
