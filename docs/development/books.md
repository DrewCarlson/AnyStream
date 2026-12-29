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

`PdfPages` draws the pages of PDF files for the apps, in two widths. They are kept in `pdf-pages` in the data folder, up to
1 GB, and `UnusedFiles` deletes them after 30 days without use or when the file is gone. The file itself is only read. A small
file can describe a picture that fills the memory, so `LimitedRenderer` checks the size of pictures, masks and drawing
instructions before they are decoded, and fails instead of leaving something out. JBIG2 pictures are supported. JPEG 2000
isn't, because no decoder in Java has a license that fits, so pages with such pictures can't be drawn.

**MOBI** files are converted by `anystream.books.mobi`, so that readers only have to know EPUB. `BookFormat` is EPUB for them,
because older apps don't know another value, and `BookFile.isConverted` tells them apart:

- `PalmDatabase` has the records and `MobiHeader` what the first one says. `Mobi6` reads the old format, which is one long
  HTML text with links to positions in it, and `Kf8` the new one, which is an EPUB in pieces. The new one is used when a file
  has both.
- `convertMobi` writes the EPUB. `BookReader` treats it like any other, with the same limits and rules.
- A scan only needs the details and the cover, so it makes a small EPUB and deletes it again. `ConvertedBooks` keeps the
  complete one in `converted-books` in the data folder once somebody opens the book, and `UnusedFiles` deletes it 30 days after
  it was last used. Change `CONVERTER_VERSION` when the result changes.
- Every number in a file can be wrong. Something outside of its record means that the file is damaged, and the text, the depth
  of compressed phrases and the size of fonts are limited.

The format comes from the content, not from the extension. RAR archives aren't supported: the library for Java that reads
them has a license that doesn't fit, and it can't read the current version of the format.

`BookLibrary` decides which book a file is, and is the only one that changes the titles. A book is found by a file with the
same path in another format, by its `key` of author, series, number and title, with the year for comics because their
numbers start again, or is the one the file had before when it is its only file. The file with the best format describes
the book, the others fill the gaps.

A file that has its book isn't read again unless it changes. When a new version of the server reads more from the files, raise
`READER_VERSION` in `BookFileDao` or `AudiobookFileDao`: `BookTagsUpdate` then reads the files with a lower `reader_version`
once in the background, one after the other, and goes on where it was after a restart. They stay with their book, and locked
fields stay as they are.

## Tables

- `metadata` has the title, the author as `original_title`, and the number in the series as `index`.
- `book_title` has what only books have.
- `book_link` has what was read from each file.
- `skipped_file` has the numbers of files with unsupported types in each folder, for all kinds of libraries.
- `reading_state` has one row for each user and book. The part of the book is kept when the file is gone, and a file in
  another format then starts at about the same place.

## Details from Open Library

`BookDetailsUpdater` asks `OpenLibrary` for what is missing. It is not a `MetadataProvider`, because those own a title and
all of its fields, while a book belongs to its files.

- `book_details` has the answer, `book_author` and `book_details_author` the authors. `fillBookDetails` puts the answer into
  the gaps each time after the files have described a book, so files always win, and a gap that appears later is filled.
  Locked fields stay as they are.
- `RefreshScheduler` submits books as `MetadataTarget.Book` when `metadata.next_refresh_at` is null or in the past. It is
  null for new books and after the title or author has changed. The `REFRESH_METADATA` stage does the rest.
- `OpenLibrary` sends one request in a second and only `AnyStream` as its name. A search result counts when
  `BookMatching` finds the same title and author, otherwise there is no answer.
- `BookCatalog` asks the metadata service first when `books.use_metadata_service` is on, and `OpenLibrary` when that has no
  answer. It is a setting of its own, because `books.look_up_details` only ever named Open Library.
- The pictures of authors are in the `authors` folder of the data, and are only sent to those who can see one of their books.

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
without scripts. `EpubFrame.hasEvents` is false in those. The reader then takes the focus back from the frame to get the keys,
and swipes don't turn the pages.

The apps show the same addresses in a web view of the system, which also never runs a script and has no access to files.
So `EpubPages` can't look into a chapter, and does everything from outside:

- **Style**: `ReaderStyle.query` is added to the address of a chapter, and the server puts `ReaderStyle.css` and the width
  of the screen into it. Only the names of the themes and a number are accepted. Another style loads the chapter again.
- **Position**: from how far the view is scrolled, also twice a second. A part of a chapter is reached by its anchor in the
  address.
- **Links**: the view asks before it goes to another page. Only addresses of the open book are loaded, always with the
  address that the app builds itself. Other links go to the browser, and only when the user has pressed them.

`epubContent` is the web view of a platform. It is null on desktops and on TVs without one, where another app has to open
the file. `hasOtherReaders` is false when there is none either, which is usual on TVs.

On TVs the web view never has the focus, because it would use the arrow keys for its links. `RemoteLayout` gets the keys and
turns the pages from outside. A turn leaves one line of the page before, so that nothing is lost when a line is cut off.

The apps show PDF files like comics, with `BookFile.hasPages` and the same addresses, plus the width of the screen. The web
client has the viewer of the browser instead.

## Reading Apps

`/opds` is an OPDS 1.2 catalog. It is next to the web client and not below `/api`, because people type the address.

- **Login**: `readingApps` accepts a user name and an API key with basic authentication. It is only used here, and only for
  routes that change nothing, so it doesn't look at whether a key is read only.
- **Feeds**: `OpdsCatalog` finds the books with the access of the user, `OpdsFeed.toXml` writes them. All addresses in them
  are paths from the root of the server.
- **Pages** of comics follow the page streaming extension (OPDS-PSE). They come from `BookReader.readPage`, in their full
  size. Apps load some in advance, so a page that was loaded is not saved as read.
- **Authors** are found by `LibraryTitle.sortArtist`, so different accents or letter cases are one author.
