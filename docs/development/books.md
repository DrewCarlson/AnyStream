# Books

Books and comics are both `MediaKind.BOOK`, only their files have a `BookFormat`. The reader is chosen by the format of the
file that is opened, so a book can have several.

## Files

`BookReader` reads the files. They can come from anywhere, so everything that opens one goes through it:

- **Archives** are read by `BookArchive`. Nothing is unpacked to the disk, entries with a path outside of the archive don't
  exist, and the number of entries and the size of each one are limited, whatever the archive says about them.
- **XML** is read by `readXml` without document types, so it can't refer to other files or expand to a huge text.
- **Pictures** are only decoded within the limits of `readPicture`.
- **PDF** files are read by PDFBox on a thread of its own with a timeout. It is written in Java, there is no native library.

The format comes from the content, not from the extension. RAR archives aren't supported: the library for Java that reads
them has a license that doesn't fit, and it can't read the current version of the format.

`BookLibrary` decides which book a file is, and is the only one that changes the titles. A book is found by a file with the
same path in another format, by its `key` of author, series, number and title, with the year for comics because their
numbers start again, or is the one the file had before when it is its only file. The file with the best format describes
the book, the others fill the gaps.

## Tables

- `metadata` has the title, the author as `original_title`, and the number in the series as `index`.
- `book_title` has what only books have.
- `book_link` has what was read from each file.
- `reading_state` has one row for each user and book. The part of the book is kept when the file is gone, and a file in
  another format then starts at about the same place.

## Reading

`POST /api/books/{id}/open` returns the addresses of a book with a token. The token replaces the login, because a frame, an
image and another app can't send one. It only works for that file, for 24 hours, until the server is restarted, and as long
as its user can log in and see the book, with the permissions that the user has at the time of each request.

The files of an EPUB have the origin of the web client, so that it can follow the position and change the style of the text.
They must never run a script. Three things prevent that, keep all of them:

- `sandbox="allow-same-origin"` on the frame, never with `allow-scripts`.
- The `Content-Security-Policy` of `EPUB_POLICY`, which also applies when the address is opened without the frame.
- `EpubFile.readResource` only returns chapters, styles, pictures and fonts.

The web client asks the frame twice a second for its position, as not all browsers tell a page about events in a frame
without scripts.
