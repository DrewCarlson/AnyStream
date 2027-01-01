# Library Management

Each AnyStream library holds one kind of media, such as movies or TV shows, and has a list of folders. AnyStream regularly
scans these folders to download metadata (titles, posters, ratings) and analyze the files (codecs, bitrate).

## File and Directory Naming

AnyStream uses the names of your files and folders to recognize your media, so they need to follow the conventions below.

Other names and structures may work, but they aren't officially supported yet and can cause problems in your library.

### Basic Requirements

These requirements apply to every kind of media:

1. Each type of media (TV shows, movies, music, etc.) has its own folder.

        /../media/TV/
        /../media/Movies/
        /../media/Music/
        /../media/Audiobooks/
        /../media/Books/

2. Media files aren't directly in these folders. For example, `../media/TV` and `../media/Movies` only contain folders for
   individual shows and movies.

         /../media/TV/Noir (2001)/
         /../media/Movies/Primer (2004)/
         /../media/Music/Chairlift/

3. Folder and file names include the original release year whenever possible, so AnyStream can match them more
   accurately.

### Movies

Each movie needs its own folder with the same name as the file.

For example:

      /../Movies/The Cabinet of Dr. Caligari (1920)
      /../Movies/The Cabinet of Dr. Caligari (1920)/The Cabinet of Dr. Caligari (1920).mp4

The folder uses the format `<movie title> (<year>)`, and the file has the same name plus its extension.

Tags like `{tmdb-438631}` and `[tmdbid-438631]` in movie names and show folders are ignored.

#### Versions and Editions

Multiple files of the same movie or episode are shown as one title. Choose between them in the menu below the play button,
where they're grouped by edition:

| Name                                             | Shown as                                             |
|--------------------------------------------------|------------------------------------------------------|
| `Alien (1979) - 1080p.mkv`, `Alien (1979) - 4K.mkv` | Two versions, labeled with their quality and size |
| `Alien (1979) {edition-Director's Cut}.mkv`      | The edition "Director's Cut"                         |
| `Alien (1979) Directors Cut 1080p.mkv`           | The same. Other recognized names are Extended, Theatrical, Final, and Ultimate Cut, Special, Collector's, and Anniversary Edition, Unrated, Uncut, Redux, and IMAX |
| `Alien (1979) - Colorized.mkv`                   | A version called "Colorized"                         |

Edition names only count after the year, so "The Final Cut (2004)" is a movie. The tag can contain any name, and also works in
the name of the movie's folder and for episodes.

If you don't choose one, AnyStream plays the version you're currently watching, then the one you played last, then the one with
the best picture quality. See [Playback State](6-streaming.md#playback-state) for how positions work across versions.

The server can also create [optimized versions](6-streaming.md#optimized-versions) for devices that can't play the original.
They aren't listed here.

### TV Shows

Each show needs a folder with its title. It contains season folders, which contain the episodes.

For example:

      /../TV/Mister Rogers Neighborhood (1968)
      /../TV/Mister Rogers Neighborhood (1968)/Season 01/S01E01 - Change The First Program.mp4
      /../TV/Mister Rogers Neighborhood (1968)/Season 01/S01E02 - King Friday Challenges Change.mp4

Season folders use the format `Season <number>`, and episodes use `S<season number>E<episode number> - <episode name>`. Leading
zeros are optional.

Season folders can have other names, like `Staffel 1`. Episodes can also be directly in the show's folder, without season
folders. Files directly in the library folder aren't matched.

Episodes can also use the format `<show name> - S00E00 - <episode title>`, but they still need to be in a show folder.

AnyStream also recognizes these names:

| Name                                                     | Episode                                             |
|----------------------------------------------------------|-----------------------------------------------------|
| `Show - 1x02.mkv`, `Show S01 E02.mkv`                    | Season 1, episode 2                                 |
| `Show.S01E01E02.mkv`, `Show - S01E01-E02.mkv`            | Episodes 1 and 2 in one file                        |
| `Show - 1x01-02.mkv`                                     | Episodes 1 and 2 in one file                        |
| `Show.S01E01-02-03.mkv`                                  | Episodes 1 to 3 in one file                         |
| `The Daily Show 2024-03-15.mkv`                          | The episode that aired on that day                  |
| `[Group] Show - 05 [1080p].mkv`, `Show Episode 5.mkv`    | The fifth episode of the show, not counting specials |
| `Season 2/05 - Title.mkv`                                | Season 2, episode 5                                 |
| `Specials/S00E01.mkv`, `Season 00/S00E01.mkv`            | The first special                                   |

A file with multiple episodes appears under each of them. Finishing it marks all of them as watched, and the player continues
with the first episode that isn't in the file. A file can contain up to 10 consecutive episodes.

Numbers without a season can be ambiguous. If a show has several seasons, or if an episode aired a day before or after the date
in the name, the file is matched but also listed as a possible mismatch, so you can keep the match or choose another one.
Files in folders like `Extras` or `Trailers` that only have a number aren't matched.

If the files of a show are numbered in another [episode order](#episode-order), like the DVD order, AnyStream usually notices.

If a show's metadata doesn't include an episode yet, its file is listed too. It's matched automatically once a metadata
refresh finds the episode.

To retry files that an older version of AnyStream couldn't match, use "Retry processing" on their page in the activity view of
the web client.

### Extras

Trailers, interviews, and other bonus files are listed on the page of their movie or show, not as separate titles. AnyStream
recognizes them by their folder or by the end of their name:

      /../Movies/Alien (1979)/Alien (1979).mkv
      /../Movies/Alien (1979)/Alien (1979)-trailer.mkv
      /../Movies/Alien (1979)/Interviews/Ridley Scott.mkv
      /../TV/Dark (2017)/Season 01/Extras/Making of.mkv

- **Folders** are named `Trailers`, `Featurettes`, `Behind The Scenes`, `Deleted Scenes`, `Interviews`, `Scenes`,
  `Shorts`, `Extras`, `Bonus`, `Special Features`, `Other`, or `Samples`, and are inside a movie, show, or season
  folder. Folders directly in the library folder aren't special, so a show can be called "Extras".
- **Names** end with `-trailer`, `-featurette`, `-behindthescenes`, `-deleted`, `-interview`, `-scene`, `-short`,
  `-other`, or `-sample`, optionally with a number, like `-trailer2`. The end of an episode's title doesn't count, as in
  `dark-s01e03-the-interview`.

An extra belongs to the video with the same name, or otherwise to the movie or show whose folder it's in. If there are several
movies, it stays unmatched until you choose one with "Fix match". Extras of an episode are listed with its show. Samples aren't
listed. Playing an extra doesn't save a position or change your watched state. Trailers can also play
[before other movies](3-clients-and-mobile.md#cinema-mode).

Files with an episode number, like `Extras/S00E03.mkv`, are episodes. To use another file in such a folder as an episode, choose
the episode with "Fix match". You can do the same for a movie that looks like an extra, like `Animation/Shorts/Bao.mkv`. The file
becomes an extra of the movie you choose if it's a trailer, or if the library has another file of that movie outside the folder.
Your choice is kept when the library is scanned again.

If an older version of AnyStream treated bonus files next to a movie or episode as movies, the next scan corrects them and their
positions. It also reads the names of versions and editions. The length of MKV files is only known for files added or
replaced from now on. Without it, a movie's page doesn't show the position of another version, but the player still continues
there.

### DVDs and Blu-rays

A copy of a DVD or Blu-ray with its original folders is shown as one title, named after the folder around it:

      /../Movies/Dune (2021)/BDMV/PLAYLIST/00800.mpls
      /../Movies/Dune (2021)/BDMV/STREAM/00001.m2ts
      /../Movies/Alien (1979)/VIDEO_TS/VTS_01_0.IFO
      /../Movies/Alien (1979)/VIDEO_TS/VTS_01_1.VOB

`Dune (2021)/Disc 1/BDMV` works too. AnyStream finds the longest movie on the disc and plays only that, with its chapters, audio
tracks, and subtitles. The server always [transcodes the video](6-streaming.md#dvds-and-blu-rays). The following isn't supported:

- **Encrypted discs.** AnyStream doesn't decrypt them. The file's page tells you if a disc is encrypted.
- **ISO files** and other disc images. They're ignored, so extract them to a folder.
- **DVDs with several versions or angles of a movie in the same files.** For Blu-rays, the first angle is played.
- **Several episodes on one disc.** A disc is one movie or episode, so save episodes as separate files.

If an older version of AnyStream treated a disc as many videos, the next scan corrects it.

### Theme Music

Movie and show pages can play music. Add a file named `theme` to the title's folder, or add files to a `theme-music` folder inside
it. AnyStream uses the first one:

      /../TV/Dark (2017)/theme.mp3
      /../Movies/Alien (1979)/theme-music/Main Title.mp3

MP3 files work on every device. FLAC, M4A, AAC, OGG, Opus, and WAV work on devices that support them. Files over 20 MB aren't
played. Theme music is off until you [turn it on](3-clients-and-mobile.md#theme-music).

### Music

Artists, albums, and tracks come from your files' tags: title, artist, album, album artist, track, disc, year, and genre.
AnyStream reads MP3, FLAC, M4A, AAC, Ogg, Opus, WAV, AIFF, WMA, and other common
formats. Missing tags are filled in from the names, so files without tags also work if they're organized in artist and album
folders:

      /../Music/Artist Name
      /../Music/Artist Name/Album Title (2020)
      /../Music/Artist Name/Album Title (2020)/01 - Track Title.flac

- **Multiple discs** belong to one album if their tags have the same album, or if they're in folders like `CD 1` and
  `Disc 2` inside the album's folder.
- **Covers** are images like `cover.jpg`, `folder.jpg`, or `front.png` in the album's folder, or the image embedded in
  its files. The image in the folder is preferred.
- **Compilations** are listed under "Various Artists". An album is a compilation if its tags say so, or if files without an album
  artist in one folder have the same album but different artists. If this is wrong, set the album artist.
- **Changed tags** are detected by the next scan, and the file then moves to its new album or artist. Albums and artists without
  files disappear.
- **Lyrics** come from a file next to the track with the same name, `01 - Track Title.lrc` or `01 - Track Title.txt`, or from the
  track's tags. Synced lyrics are preferred. They're read when you open them, so new files don't require a scan. Timestamps
  in the `SYLT` frame of MP3 files aren't supported.
- **Loudness** comes from the ReplayGain or R128 tags of a file. If there are none, the server analyzes the whole file
  once in the background, one file at a time, and waits while it transcodes a stream. To stop it after the current file,
  turn off **Analyze music loudness** in **Settings > Libraries**. Loudness that's already known is still used.

#### Look Up Music Online

Turn on **Look up music online** in **Settings > Metadata and subtitles** to fill in missing covers, genres, and years
of albums, and the photos and biographies of artists. It's off by default and applies to all music libraries. The
details come from AnyStream's metadata service, which gets them from [MusicBrainz](https://musicbrainz.org), the [Cover
Art Archive](https://coverartarchive.org), and [Wikidata](https://www.wikidata.org). Tags and images from your files
always take priority.

- **Finding an album** works best if its files have a MusicBrainz release ID, which many tagging programs add. Otherwise, the
  title and artist have to match. If nothing or something else was found, choose the right album or artist with
  [Fix match](#fixing-matches).
- **It takes time.** The server looks up five albums per minute, and then their artists. It asks again after six months, or after
  a month if nothing was found. **Refresh metadata** in the menu of an album or artist looks it up right away.
- **If the metadata service is busy**, the server keeps trying until it gets an answer. Titles without a picture or genres are
  checked again the next day.

The metadata service receives an album's title, artist, year, number of tracks, and MusicBrainz release ID.

### Audiobooks

An audiobook is one file with chapters, such as M4B or MP3, or a folder of files. The title, author, narrator, series, year, and
genre come from the tags. Missing tags are filled in from the names:

      /../Audiobooks/Author Name/Book Title (2020)/01 - Chapter Title.mp3
      /../Audiobooks/Author Name/Book Title (2020) {Narrator Name}.m4b
      /../Audiobooks/Author Name/Series Name/2 - Book Title/01 - Chapter Title.mp3

- **Files in one folder** belong to one book if their tags have the same album or no album. Folders like `CD 1` and
  `Part 2` inside the book's folder also belong to it. M4B files with different names are separate books.
- **The order** comes from the disc and track numbers in the tags if every file has a different one, or otherwise from
  the names. In names, 2 comes before 10.
- **Chapters** are read from the files. If there are none, each file is a chapter.
- **The narrator** is read from the `narrator` and `composer` tags. The series is read from `series`, `series-part`, the
  movement, or a grouping like "The Expanse, Book 1".
- **Covers** work the same way as for music. An image in a folder with several books isn't used.
- **The same book in two formats** is listed twice.
- **Missing details** can be [looked up online](#look-up-books-online).

### Books and Comics

Books and comics share one type of library. AnyStream reads EPUB, MOBI, PDF, and CBZ files:

- **EPUB** files contain the title, author, series, year, genres, and description, including those added with Calibre.
- **MOBI** files (`.mobi`, `.azw`, `.azw3`, `.prc`) contain the title, authors, year, genres, description, and cover, so their file
  names don't matter. When you open one, the server converts it to EPUB once. Downloads and reading apps get the original file.
- **Comics** (`.cbz`) use their `ComicInfo.xml` file if they have one.
- **PDF** files rarely contain more than a title and an author. The first page is used as the cover.

Anything the file doesn't contain comes from its name and folders:

      /../Books/Author/Title.epub
      /../Books/Author/Series/02 - Title.epub
      /../Books/Author - Title (1999).pdf
      /../Books/Saga/Saga 003 (2012).cbz
      /../Books/Batman (2011)/Batman 001.cbz
      /../Books/Saga/004 - Title.cbz

If a comic series restarted at number 1, include the year. Otherwise, both runs are combined into one title.

- **Multiple formats** of a book are shown as one if they have the same author, series, and title, or if only their file extension
  differs, like `Title.epub` and `Title.pdf`.
- **CBR** files are only read if they're actually ZIP archives with the wrong extension, which is common. All others are
  listed with the files that need attention. Convert them to CBZ.
- **Other files**, like ZIP archives, are skipped. The page of the folder in **Settings > Overview > Files** in the web
  client shows how many there are and of which types, for every type of library.
- **Copy-protected books** from stores and PDF files with a password can't be read.
- **Changed files** are read again by the next scan. Reading progress is kept if only the title or author changes.

### Look Up Books Online

Turn on **Look up books online** in **Settings > Metadata and subtitles** to fill in missing details of books and
audiobooks. It's off by default and applies to all of these libraries. The details come from [Open
Library](https://openlibrary.org) and include the description, genres, year, and cover. Book pages then also show a
photo and biography of the authors. Details from your files always take priority, and comics aren't looked up.

- **Finding a book** requires its ISBN, or an exact match of its title and author. EPUB files and some audiobooks contain an ISBN.
  Books without an ISBN and an author are skipped. If nothing or something else was found, choose the right book with
  [Fix match](#fixing-matches).
- **It takes time.** The server looks up five books per minute, starting with new ones. It asks again after six months,
  after a month if nothing was found, and when the title or author changes.
- **Refresh metadata** in a book's menu looks it up right away, for users who can manage libraries.
- **If you turn it off**, the server stops looking up books and keeps the details it already found.

Open Library receives a book's ISBN, title, and author. It doesn't receive anything about you or your server except its
IP address.

If you also turn on **Use AnyStream's metadata service for books**, the server asks this service first. It combines Open Library
with [Wikidata](https://www.wikidata.org) and [LibriVox](https://librivox.org) and receives the same details of your books. The
server asks Open Library directly for books that the service doesn't know.

### Subtitle Files

Place subtitle files next to their video and give them the same name. Add a language code to indicate the language:

      /../Movies/Primer (2004)/Primer (2004).mp4
      /../Movies/Primer (2004)/Primer (2004).en.srt
      /../Movies/Primer (2004)/Primer (2004).es.srt

## Adding Folders and Scanning

Open a library in **Settings > Libraries** and choose **Add folder**. AnyStream then scans the folder. The list of
libraries shows the progress, and **Settings > Overview > Activity** has the details. You can open the library as soon
as the first titles are ready. Preview thumbnails and other extras follow in the background, and you can play everything
in the meantime.

**Scan now** in a library looks for changes in all of its folders. To scan a single folder, open it in **Settings > Overview >
Files** in the web client and choose **Scan folder**. You can cancel a scan in **Activity** at any time and scan again later
to add the remaining files. Refreshing the metadata of a title doesn't change the status of its
library.

Users with the permission to manage libraries can add folders, scan, and fix files that need attention. Only administrators
of the server can open the details of a scan or cancel the scan of a single folder.

## Renaming existing movies and TV shows

With permission to manage the collection, open a movie or TV library in **Libraries** and choose **Rename files**.
You can also start from a title, season or episode, or choose **Preview existing files** in **File names**.
Opening a preview, changing a format or scanning a library never schedules a rename.

### Compare names

* **Download format** uses the library's saved import rules, linked titles, episode order and available release and
  stream details. Save changes to the rules first. For **Original Filename**, AnyStream uses a recorded download
  source for this file when available. Otherwise the first successful rename records the previous filename without
  its extension. Later previews reuse that name for the same file, even after undo.
* **Correct titles** is the starting choice without saved download rules. It preserves the layout. It recognizes
  plain titles and names with a year or episode marker. For example, `Alen.1979.1080p-GRP.mkv` becomes
  `Alien.1979.1080p-GRP.mkv`. It can also correct a single episode title delimited by ` - `.
  Check the suggested changes, especially release details, before selecting them.
* **Needs review** explains conflicts and names that couldn't be determined safely. **Edit** changes one name.
  Keep the extension and enter the name only, without a path. An edit selects the change. **Reset** removes the
  edit and deselects it. A manual edit can affect how other software or a future fresh library recognizes the file.
* **Unmatched** offers **Improve match**. Try a suggested search such as `Arrival (2016)` for
  `[fox] Arrival Arrival (2016).mkv`, or enter another title. Only **Search** sends the query.
  Review the result and, for TV, choose the episodes. **Save match** submits the match and leaves the name alone.
  Refresh the preview when matching finishes. **Rename only** lets you edit the name without changing the match.

### Choose and review

Nothing starts selected. Search by title or path, narrow the list to a folder, or use **Select page**.
**Select all matching files** includes ready file names across pages of the current results. Filters keep your
selection. Check **Selected** for changes outside the current filter. Refreshing or changing rules starts a new
preview and clears edits and selections. Previews are private to you and expire after a day, a server restart,
a replacement preview for the same scope, or opening more than eight previews.

Choose folder changes separately. Renaming a folder moves **everything inside**, including files whose names
you left unchecked. A file moves with its uniquely named companions, keeping suffixes such as `.en.forced.srt`,
`.idx`, `.sub`, `.nfo` and `-poster.jpg`. Folder artwork keeps its name. Choose **Create folder** explicitly
for each file to place in a new folder. Select those files together. AnyStream won't merge into an existing
folder, move between disks or rename a library root. Rename an existing parent before creating folders inside it.

**Review changes** lists the exact paths, including companions. Only **Rename** starts moving files.
AnyStream keeps the same library records, matches and watch history. External playlists, links and references
inside files may still use old paths. Check backups before making large changes.

### Progress and undo

The server works through one title per library root at a time. You can close the window, check **History** or
stop after the current group. A scan, playback, download, changed file, occupied destination, shared companion
or unknown folder content can prevent a group from moving. Check the reason, then refresh and select again.
The server uses exclusive moves on supported Linux and macOS filesystems. Systems without the required move
operation can preview only. AnyStream won't replace another file or fall back to copying and deleting.

**Preview undo** reviews the reverse moves for successful groups from the last 30 days. Confirm **Undo changes**
after checking the paths. Files must still be in place and the old names available. Empty folders created by
a rename are left in place. Undo doesn't change metadata or reverse a manual match.

After an interruption, the server tries to return an unfinished group to its original paths before scanning.
If a file has changed or recovery is ambiguous, check the server log and both paths before restarting to retry
recovery. AnyStream protects that root from normal discovery and missing-file cleanup in the meantime.

## Deleted, Moved, and Replaced Files

AnyStream watches your library folders. It also scans them once a day to find changes it couldn't detect, for example on network
drives. To scan more or less often, change **Scan interval** in **Settings > Libraries**.

- **Deleted files** are hidden immediately. If they come back, they reappear with their title and playback positions. Otherwise,
  their entries and positions are removed after 30 days, which you can change with **Keep missing files**. What you've
  watched is always kept.
- **Moved and renamed files** keep their title and playback positions, even in another library folder on the server. AnyStream
  recognizes them by their size and modification time, so this doesn't work if several files share both. An episode with a new
  number, season, or episode range is matched again. If the name of a movie or show folder changes, apart from tags, AnyStream
  looks up the new name. The file keeps its title, including one you chose yourself, unless the search finds a better
  match for the new name. If the old title doesn't fit the new name, or if it only fits partly and the search found another one,
  the file is listed as a possible mismatch. You can play files the whole time. If the metadata provider can't be reached, the
  next scans try again. Episodes you move to another show's folder are matched to that show.
- **Replaced files** with the same name keep their title and playback positions. Their audio and subtitle tracks are read again. A
  better version with a different name is matched like a new file and takes over the positions of the file it replaces.
- **Files replaced by a [download](4-importing-downloads.md#replaced-files)** are kept for 7 days in the folder `.anystream-bin` of the
  library folder. Scans ignore it.

To move a library to another disk, add the new folder and wait until it's scanned before you remove the old one. If you remove the
old folder first, the titles and positions of its files are lost.

If a library folder is missing or empty, nothing is hidden, because its disk is probably disconnected. If a disk that's mounted
inside a library folder is disconnected, its files are hidden until it's connected again, and they aren't removed after 30 days.
Windows servers can't detect this, so turn off the automatic removal there if you use disks like this.

**Settings > Overview > Files** in the web client shows how many files are missing from each library. Select the number
to list the files or remove them right away. Connect all disks first, because files on disks inside a library folder are
removed too.

## Storage

**Settings > Overview > Storage** shows what's using space. It requires the permission to manage libraries. You can see:

- The size of each library, and the free space on each disk. Sizes are from the last scan.
- The largest movies and shows, titles with multiple versions, and titles that haven't been watched for 3 months to 2
  years. Titles added during that time aren't listed. Files with exactly the same size are marked as duplicates.
- Files created by the server: optimized versions, files transcoded for devices, and preview thumbnails. You can delete
  them here without affecting your own files. To delete preview thumbnails, turn them off first, because the server
  would create them again.

Select titles or individual versions to remove them from the library. Their files stay on the disk, and the next scan
adds them again, unless an administrator also chooses to delete the files. This can't be undone:

- Videos are deleted together with subtitles of the same name next to them, and folders that are empty afterward.
  Folders with other content are kept.
- A file with several episodes is deleted with all of them.
- If a video is a symbolic link, only the link is deleted, not the file it leads to. If its folder is the link, the video
  itself is deleted and the link to the folder stays, even if it leads outside the library folder.
- Hard links only free up space once all of them are deleted.
- Files are kept if their disk is disconnected or read-only, if they changed since the last scan or since you opened the
  list, or if a linked folder in any library also leads to them.

If you delete files on the disk yourself, AnyStream detects it. See
[Deleted, Moved, and Replaced Files](#deleted-moved-and-replaced-files).

## Browsing

You can sort movie and TV libraries by title, date added, release date, score, your own rating, and when you last watched a title.
Movies can also be sorted by length, and shows by their newest episode. Filter them by genre, decade, age rating, minimum score,
resolution, HDR, audio language, recently added titles, or by what you've watched, started, or not watched yet. If you filter by
resolution and HDR, a single file has to match both.

Libraries sorted by title with 60 or more titles have letters on the side that jump to the first title with that letter.
`#` stands for digits and symbols. Albums and books have them too.

Each device remembers how each user last sorted and filtered a library. In the web client, these choices are also part
of the address, so you can bookmark or share a filtered library. An address like this overrides your last choice.

Search finds titles by their name or original name, episodes, people, and collections. A person's page lists everything
they've worked on. Search only finds titles with a file on the server.

## Editing Titles

Users who can manage libraries can edit the details of movies, shows, seasons, episodes, books, audiobooks, artists, albums, and
tracks. Open the title and select **Edit details** in its menu. Your changes are kept when the metadata is updated, and all other details still get the latest
values from the metadata provider. "Undo edit" restores a single detail from the provider. If you clear a field, it stays empty.

- **Sort title** is the name used for sorting, for example `Alien 2` for "Aliens".
- **Age rating** also determines who can see the title. See [Limiting Users](#limiting-users).
- If you rename the files, AnyStream still recognizes them by the original title.
- If you change the **Artist** of an album, it moves to that artist, and new files of the album follow it. The tracks can have
  other artists.

Your files aren't changed.

**Change artwork** in the same menu lets you choose another poster or background from the metadata provider or next to the title's
files. In the web client, you can also upload your own image. For albums, artists, audiobooks, and books, you can choose
from the covers of all editions if the server looks up music or [books](#look-up-books-online) online. Images can be JPEG, PNG, or WebP files up to 20 MB, 12,000 pixels per side, and 40 megapixels. "Automatic"
restores the image the title would have without your choice. The web client shows changes immediately. The apps can take
longer, until you restart them after 10 minutes. While you choose an image, your browser or app loads the options that aren't
on the server yet directly from the metadata provider.

### Fixing Matches

If a book, audiobook, album, or artist has the details of something else or none at all, select **Fix match** in its menu. Search
for the right one and choose it. Its details are loaded right away and are used from then on, also if looking up details online is
turned off. **Find automatically** takes your choice back. What you edited yourself stays as it is.

If a show was mistaken for another one, select **Fix match** in the menu of its page. All of its files are then matched with the
show you choose, in every folder and library. The names of the files tell their episodes, also for those you matched one by one
before. Files whose episode the show doesn't have are listed under
[Files That Need Attention](#files-that-need-attention). What everyone has watched moves with the files. Ratings, playlists,
collections, and what's monitored stay with the old show. Your files aren't renamed or moved. To match all files by their names
once more, choose the current match again.

For movies and single episodes, open **Settings > Overview > Files** in the web client and choose **All files**.

### Downloading Files

In the web client, administrators can download the original files. Select **Download file** in the menu of a movie or episode, next to
its versions, or in the file details of music and books. The lists of files in the settings have it, too. A link works for a day and
only while you're signed in, so a download that stopped can be continued until then. Discs that are stored as folders can't be
downloaded.

### Episode Order

Many shows are available in several orders: by air date, as on the DVDs, by story arc, or with one absolute number per episode.
AnyStream uses the default order of the metadata provider, and compares it with the names of your files. If they don't fit, it
looks for a better order:

- The show switches to another order if the episode titles in your file names confirm it, or if it's the only order that has
  all of the numbers. At least three files have to fit better. If several orders are possible, nothing changes, and the files are
  listed under [Files That Need Attention](#files-that-need-attention).
- Files with absolute numbers, like `Show - 0123.mkv`, are matched by the absolute order, but the show keeps its seasons. The
  same applies to files that are all in one season while the show has several.
- All of the show's other files are matched again after a switch, and what you watched moves with them. Files that you matched
  yourself are kept.
- If two folders of a show use different orders, like two editions, each is matched by its own, and the show keeps its order.
- Episodes that an order leaves out are in a season called *Other episodes* behind its last one. Files are only matched to them
  by their titles.

Users who can manage libraries can choose the order of a show themselves with **More > Change episode order** on its page, or go
back to the automatic one. The entry is only there if the show has several orders. A chosen order never
changes on its own. Only the seasons and numbers change: watched states, ratings, playlists, edited details, and artwork stay with
their episodes. Each order has its own seasons, whose edits and artwork are kept while the show has another one. Your files keep their episodes too, unless you choose to match them again because their names use the new order.

[NFO files](#nfo-files) and [connected accounts](3-clients-and-mobile.md#connected-accounts) always use the numbers of the default order.

### Artwork Files

Images next to a title's files replace the ones from the metadata provider, unless you chose another image:

      /../Movies/Primer (2004)/poster.jpg
      /../Movies/Primer (2004)/fanart.jpg
      /../TV/Noir (2001)/poster.jpg
      /../TV/Noir (2001)/clearlogo.png
      /../TV/Noir (2001)/Season 01/poster.jpg

`poster` is the poster and `fanart` is the background. Both can be `.jpg`, `.jpeg`, `.png`, or `.webp` files. `clearlogo.png` or
`logo.png` is the logo of a movie or show, which has to be a `.png` file with a transparent background. The folder
must belong to only one movie, show, or season. AnyStream copies these images when it scans the folder. It removes its
copy if you delete the file or move the movie or show to another folder.

### Logos

Many movies and shows have a logo, which AnyStream shows above the title on their pages and at the top of the home screen.
Logos for titles that are already in your library are downloaded little by little in the background. Choose another logo with **More > Change artwork**.

### Music

Music libraries list albums or artists. You can sort albums by title, artist, date added, and release date, and filter
them by genre or decade. Search finds artists, albums, and tracks.

Albums play as a queue with next, previous, shuffle, and repeat. Music continues while you browse. In the Android and iOS apps, it
also continues in the background, and you can control it from the lock screen, headphones, and cars. On Android phones and TVs,
music and audiobooks keep playing when you close the app. A bar shows what's playing. Starting a video pauses the music, and you can
continue it afterward.

On Android phones and tablets, you can also continue your last music or audiobook without opening the app. Press play on
your headphones, in your car, or in the system's media controls, and it starts where you left off, even after a restart of the
device. This isn't available after you sign out.

The menu (⋮) of an album or track has **Play next** and **Add to queue**. **Up next** in the player lists the upcoming
tracks. Choose a track to skip to it, or use its menu to move or remove it. The queue and your position in the current
track stay on the device when the app or tab ends, and are paused until you continue. A queue can have up to 500
tracks. It's deleted when you sign out or switch profiles.

The bar also shows the track's **lyrics**. If they're synced, the current line is highlighted, and you can choose
another line to jump to it. In the web client, the bar also has the **queue**, where you can choose any track. See
[Music and Audiobooks](6-streaming.md#music-and-audiobooks) for how music sounds.

In the apps, tap the bar to open the player. It lists the next tracks. Tap one to play it right away.

Use the menu of an album, artist, or track to add it to the end of a **music playlist** or a new one. Albums and artists are added
track by track in the order of their pages, and a track can only be in a playlist once. "Playlists" in a music library lists your
music playlists, separately from those with [movies and episodes](#playlists). You can play a playlist in order or shuffled, and
move or remove tracks in their menu. Tracks with missing files are hidden and return to their place when the files are back.
You can also [share playlists](#sharing-playlists).

At the top of a music library, you'll find your **recently played** albums, and your **most played** albums and tracks
from the last 90 days. A track counts once you've listened to half of it, or to 4 minutes of a long one. Skipped tracks
don't count, but repeated ones do. If changed tags move a file to another album, its previous plays are removed.

**Play mix** on an artist's page, and in the menu of an album or track, plays about 50 similar tracks. They're from the
same artist or have the same genres, with a preference for tracks you haven't heard recently. If there aren't enough,
other tracks from your music libraries follow. Every mix is different.

Only you can see what you listen to. Administrators can't see it, and music doesn't appear in your
[history](6-streaming.md#history). It's stored in the database, though, and therefore in its
[backups](7-maintenance.md#backups). To delete all of it, open your [history](6-streaming.md#history) and choose
**Clear listening history** in its menu.

"Continue listening" on the home screen shows the albums you played last. Music has no watched state.

### Audiobooks

Audiobook libraries list books, authors, or series. A book's page lists its chapters, and you can start playing from any
of them. Search finds books by title and author.

Each user and profile has one position per book, so you can continue where you stopped on any device. Books you've
started appear on the home screen in "Continue reading", together with [books and comics](#books-and-comics). A book is
finished when less than a minute is left, or less than 5% of a short book. Use **Mark as finished** on the book's page or
in the menu of its card to do this yourself. **Mark as not started** resets it to the beginning. Neither is available for
the book that's in the player.

The player can skip back or forward by 30 seconds or a chapter, and plays at 0.5 to 3 times the normal speed. It
remembers the speed for each book. The sleep timer pauses after a set time or at the end of the chapter. Like music,
audiobooks keep playing in the background. The lock screen and headphones skip 30 seconds instead of a whole file.

You can [save](3-clients-and-mobile.md#saving-for-offline) audiobooks on your phone or tablet. You can't add them to
playlists, and they don't appear in your history. How long you listen is recorded for your own
[statistics](6-streaming.md#history), except offline. Administrators can't see it. Clearing your history deletes it.

#### Podcasts

**Podcasts** at the top of an audiobook library lists your subscriptions. Each user and profile has their own list.
**Add podcast** requires the address of the podcast's RSS feed, which you can usually find on its website. There's no
podcast search, because it would tell another service what you're looking for. In the web client, you can import or
export an OPML file in the list's menu to exchange podcasts with other apps.

The server checks the feeds every hour, or less often if a feed doesn't respond. Administrators can start the task
"Check for new podcast episodes" at any time in the maintenance settings. New episodes are marked. **Next episodes**
lists episodes you've started, followed by the newest ones. Episodes play like audiobooks, with chapters, a saved
position, and a speed that's remembered for each podcast. The server doesn't store the audio. It passes it on from the
podcast's server.

Feeds must be on the internet, because the server doesn't connect to addresses in its own network. A podcast's page
lists its latest 1,000 episodes. If you unsubscribe, your positions in its episodes are deleted.

Podcasts don't have age ratings. Users with an age limit only see podcasts if titles without a rating are allowed, and users
under 18 never see podcasts marked as explicit.

### Books and Comics

These libraries list books or series. You can sort books by title, author, date added, and release date, and filter them
by genre or decade. Search finds them by title, author, and series. A series lists its books in order, and every book's
page shows the others in its series.

The server remembers each user's and profile's position on all devices. Books you've started appear on the home screen
in "Continue reading" until you reach the last page or the end of the last chapter. You can also use **Mark as read**
and **Mark as unread** on the book's page or in the menu of its card. See [Reading](3-clients-and-mobile.md#reading) for
more about the readers.

### NFO Files

NFO files next to your media describe it, in a format that many media apps read and write:

      /../Movies/Primer (2004)/Primer (2004).nfo
      /../Movies/Primer (2004)/movie.nfo
      /../TV/Noir (2001)/tvshow.nfo
      /../TV/Noir (2001)/Season 01/season.nfo
      /../TV/Noir (2001)/Season 01/Noir (2001) - S01E01.nfo

`movie.nfo` is used if the folder belongs to only one movie, and `tvshow.nfo` and `season.nfo` if they're in the show's
or season's folder. An episode's NFO file can contain several `episodedetails`, one for each episode in the file. For a
DVD or Blu-ray folder, use a `movie.nfo` next to it. NFO files for music, audiobooks, and books aren't read.

The TMDB, IMDb, and TheTVDB IDs in a `uniqueid`, or in a TMDB or IMDb link, determine the movie or show, regardless of
the file names. A file that contains only a link is enough. Without an ID, AnyStream looks up the title and year. For
episodes, the season and episode number in the NFO file take priority over the file name. They always belong to the default
[episode order](#episode-order). A title you chose yourself is
kept. You can't use an NFO file to add titles that neither the metadata provider nor a [plugin](9-plugins.md) knows.

AnyStream uses these details: titles, plot, tagline, dates, age rating, runtime, genres, studios, cast and crew, ratings
from known sites, and a YouTube trailer. Your own [edits](#editing-titles) take priority, followed by the NFO file and
the metadata provider. Anything missing from the file comes from the provider, including the age rating if AnyStream
doesn't recognize the one in the file. Linked images aren't downloaded, so use [artwork files](#artwork-files) for your
own images.

AnyStream reads new and changed NFO files when it scans the folder. If you delete one, the title gets its details from
the provider again. Files larger than 1 MB are ignored, as is anything outside the elements that describe a title, such
as a DTD.

AnyStream can also write NFO files, so other apps can read its metadata. Open the library in **Settings > Libraries**
and turn on **Write NFO files**. It's off by default. The files are written next to your media and updated when the
details change. AnyStream needs write access to the folders, which are often mounted read-only in Docker.

- AnyStream never overwrites a file that another program wrote or that you changed. It reads the file instead, so to
  change details in AnyStream again, delete the file or edit the title.
- AnyStream never writes outside the library's folders, including through symbolic links.
- AnyStream never deletes NFO files, even if you turn this off again.

## Watched State

Each user has their own watched state. A title is marked as watched when you finish it. You can also mark movies,
episodes, seasons, and entire shows as watched or unwatched in their menu or on their page. Marking a show doesn't
change its specials, and they don't count as unwatched. "Mark earlier episodes as watched" in an episode's **More** menu
marks all earlier episodes of the show.

"Continue watching" on the home screen lists movies and episodes you've started and the next episodes of your shows,
with the most recently watched first. You can remove a title without changing what you've watched. A show returns when you
watch another episode. "Undo" brings back the title with its position for a few seconds after you remove it. "Start over" in a
title's menu plays it from the beginning. The player shows the same list [when the credits
start](6-streaming.md#playback-state).

## Changing Multiple Titles

In the web client, choose "Select" in the menu of a title in a movie or TV library to start selecting. Click titles to
add or remove them, or hold Shift to select everything in between. The bar at the bottom lets you mark the selected
titles as watched or unwatched, or add them to your watchlist or a playlist. If you can manage libraries, you can also
add them to a collection or refresh their metadata.

Long libraries load while you scroll. Selecting with Shift and "Select the ... loaded" only include titles that are already
loaded, and the bar shows how many are selected. Pressing Escape, changing the filter, or leaving the library ends the selection.
If some titles can't be changed, the others still are, and a message tells you how many failed.

## Suggestions

The home screen also helps you find something new. All suggestions come from your own library, without using other services:

- **Because you watched ...** lists titles with the same people or genres as something you watched recently.
- **... you haven't seen** lists the highest-rated titles in the genres you watch most.
- **Unfinished shows** lists shows with unwatched episodes that aren't in "Continue watching", for example because you
  removed them or watched their last episode first.

The first two leave out titles you've started or watched. New titles can take up to 15 minutes to appear.

The home screen starts with what you're watching, listening to, and reading, everything added recently, your watchlist,
and the titles you haven't seen. Recently added movies, shows, music, audiobooks, and books each have their own row. In
**Settings > Home screen**, you can show the other rows, and hide or reorder them. The server saves this for each user,
so your home screen looks the same on all your devices.

### Your Own Rows

Choose "Show on home" in the menu of a collection, a playlist, or a movie or TV library to add it to your home screen as
a row. "Remove from home" in the same menu removes it. A library's row shows its newest titles, and a collection's or
playlist's row shows its first 20 titles. For episodes in a playlist, the row shows their shows.

You can add up to 20 rows. New rows appear before the suggestions, after the rows you added earlier.
You can move, hide, and remove them like the others. Only you can see them, and they're on all your devices. A row is
hidden while it has nothing to play, for example because its smart collection is empty or was deleted.

### Play Something Random

"Play a random title" in a library plays something you haven't watched that matches the current filters. For a show, it plays the
next episode.

"Play a random episode" in a show's **More** menu continues with the episodes that follow it. "Shuffle episodes" plays
all episodes in random order. Both skip specials and include episodes you've watched.

## Title Pages

A movie's or episode's page shows the resolution, HDR, and surround sound of the file that will be played, and when it
would end if you started now. A season's page shows the total length of its episodes and how much is left, once the
length of every file is known.

In the apps, a show's page lists the episodes of one season. Select the season's name to choose another one, mark it as
watched, or open its page with **Open season**.

## Watchlist

Select "Add to watchlist" (the bookmark) on a movie's or show's page to save it for later. The home screen lists your
watchlist with the newest additions first, and you can remove a title in its card's menu. **Watchlist** in the web
client's menu, or **Library > Watchlist** in the apps, lists it too, even if you hide the row on the home screen. Each
user has their own watchlist, which works in the web client and the apps. Titles stay on it after you watch them, and
when their files are missing or deleted.

## Playlists

"Add to playlist" in the **More** menu of a movie or episode adds it to the end of a playlist or a new one. On a
season's or show's page, it adds all episodes that have a file. For shows, specials are left out. A title can only be in
a playlist once. You'll find your playlists in the web client's menu, or under **Library** in the apps.

Use a title's menu in a playlist to move it up, down, or to either end, or to remove it. "Play" starts with the first
title you haven't watched, and the player then continues with the next title in the playlist instead of the next
episode. Titles with missing files keep their place and are skipped. If you change a playlist while it's playing, the
player picks up the change near the end of the current title. Music has [its own playlists](#music_1).

### Sharing Playlists

Only you can see your playlists until you choose "Share" in a playlist's menu. You can share both video and music playlists:

- **People in your household** are listed there. Choose "Can view", or "Can edit" to let them add, move, and remove titles too.
- **Other users** are added by username, because only administrators can see who else uses the server. Profiles without
  a login can only share with their household.

The playlist then appears in the other person's playlists with your name. Everyone only sees titles they have access to, and has
their own watched state. Changes appear on all devices immediately. Only you can rename, share, and delete the playlist. "Not
shared" stops sharing it, and others can use "Leave playlist" in its menu to remove it from their list.

## Collections

The "Collections" button in a library lists collections with titles from that library. A movie's or show's page links to its
collections. There are three kinds:

- **Automatic:** movies that belong together according to the metadata provider, from oldest to newest. They appear once
  the library has at least two of the movies, and can't be changed.
- **Your own:** movies and shows in any order, even from different libraries. "Add to collection" in a title's **More**
  menu adds it to an existing or new collection. Use a title's menu in a collection to move or remove it.
- **Smart:** filter a library and choose "Save as collection". It always shows the titles that currently match, in the
  order you chose. "Unwatched", "Started", "Last watched", and "My rating" depend on who's looking at it. You can't
  change the filters afterward.

All users can see collections, but only the titles they have access to. Collections without any accessible titles are
hidden. Creating, changing, and deleting collections requires the permission to manage libraries. Titles stay in a
collection while their files are missing.

"Play all" starts with the first title you haven't watched and continues like a playlist. Shows are played with all of
their episodes except specials. Only the first 500 titles of a collection are played.

## Personal Ratings

Select "Rate" (the star) on the page of a movie, show, book, or audiobook to give it up to five stars. Half stars are possible:
select the left half of a star, or use the left and right buttons of a remote control. The page shows the average rating of all
users and how many have rated the title, but not who gave which rating. Sort a library by "My rating" to find your favorites.

## New Episodes

"Follow new episodes" in a show's **More** menu lets you know about its new episodes. You automatically follow a show
when you watch one of its episodes, mark one as watched, or import it as watched from another server. You can turn this
off with **Follow shows you watch** in **Settings > Playback**, and stop following any show on its page. You also follow
the shows you watched before updating to this version.

The list contains unwatched episodes from the last 30 days that you can play. Open it with **Calendar > New episodes** in
the web client or **Library > Calendar > New episodes** in the apps. A number shows how many episodes have arrived since you last
checked. The Android app also checks the server about every four hours and shows a notification for each show if you
allow it. No other service is involved. On TVs and iPhones, new episodes only appear in the app.

If episodes are missing, you can [request them](4-requests.md).

### Calendar

The calendar shows when movies and episodes come out: everything in your libraries, everything that's monitored, and what
you've requested. Movies have an entry for cinemas, digital, and disc, as far as the dates are known. If only the year is
known, a movie isn't in the calendar. Specials are left out.

Choose **Calendar** in the web client's menu, or **Library > Calendar** in the apps. **Agenda** lists the days with releases from today on, **Week** shows
the posters of seven days, and **Month** has a grid. Select a day in it to see all of its titles. The page opens with the
view you used last on this device. If new episodes have arrived, they're at the top.

Each title tells you whether you can play it. Users who can manage downloads also see what's monitored, downloading, or
missing. With **Filter**, you can limit the calendar to movies or shows, or to your own titles: shows you follow, your
watchlist, and your requests.

### Upcoming Episodes

Below the new episodes, you'll see what's airing in the next 60 days: episodes of the shows you follow that don't have a
file yet, grouped by day. The first and last known episodes of a season are marked. Specials are left out. The dates
come from the show's metadata, so they can change, and a new season appears once it's announced. A show's page tells you
when its next episode airs, even if you don't follow the show.

**In your calendar:** Open **Calendar** in the web client, choose **Calendar link** in the **More** menu, create a link,
and subscribe to it in the calendar app on your phone or computer. The app must be able to reach the server, and decides how often it
checks for changes. Anyone with the link can see your upcoming episodes, but nothing else. "Replace link" and "Remove
link" disable the old link.

## Files That Need Attention

The server can't always tell what a file is, or whether it found the right title. Users with the permission to manage
libraries can find these files in **Settings > Overview > Files** under **Needs attention**. They're listed by show, or
by the folder directly below your library folder, with the most files first. You'll see the show they were matched with,
how many files have which problem, and the seasons they're in. Select a problem at the top to see only the folders with
it.

In the web client, open a folder to see its seasons and files. You can fix all files of the folder or a single season at once:

- **Choose show** or **Choose movie:** Search for the correct title. The episodes still come from the file names. If the show
  counts its seasons differently than your files, open the season and enter the season of the show. For example, season 3
  of "Justice League" is season 1 of "Justice League Unlimited". You can only do this when the files belong to a single
  season. Files without a matching episode stay in the list.
- **Keep matches:** Confirm all matches the server wasn't sure about. It won't change them on its own afterwards.
- **Try again:** Process the files again, for example after you renamed them or fixed the permissions of a folder.

**Retry all** at the top looks up all files with a problem again, for example after an update of the server.

The server tells you how many files change before you confirm, and shows the progress in **Settings > Overview > Activity**.
To choose an episode for a single file, open the file. **Show single files** lists all of them without folders, including
files that aren't ready because their processing was canceled.

If the metadata provider can't be reached, the server tries again after 15 minutes, then less and less often for about a
week. The list shows when the next attempt starts. If you chose the title yourself, the server keeps your choice for the
next attempt.

## Problem Reports

If something is wrong with a title, you can let the people who manage the libraries know. "Report a problem" is in the
**More** menu of every title's page, in the player, and below the error if a video doesn't play. Choose the type of
problem and describe it. Each user can send 20 reports a day.

Users with the permission to manage libraries see all reports in **Settings > Overview > Problem reports**, along with the
number of open reports. You can filter them by status and type. The server adds the user's name, the file path,
the position, the device, and, if the title was still playing, how it was played. Answer a report, and close it once the
problem is solved.

To see your own reports with their status and answers, open **Settings > Help and about**. Reports are kept when their
title or file is removed.

## Limiting Users

Administrators can choose what a user has access to in **Settings > Users**, or when they create an
invite: all or some of the libraries, and titles up to a certain age rating. **All libraries, including new ones** also
gives access to libraries you add later. Turn it off to choose libraries yourself. The age is based on the title's rating
in its country. Titles without a recognized rating are hidden from users with an age limit, unless you turn on **Show
unrated titles**. Music, audiobooks, and books never have a rating, so this applies to all of them.

Changes apply immediately, and stop anything playing that's no longer allowed. Users who can manage libraries or the
server always see everything. Older versions of the apps load artwork without identifying the user, so they only show
artwork of titles that every user can access.

Users can limit their own [household profiles](3-clients-and-mobile.md#household-profiles), for example for children.
The limits of the user who manages a profile also apply to the profile.

Limits for streaming are [separate](6-streaming.md#limit-users).

## Metadata Updates

If an update of AnyStream adds more details, existing titles are refreshed one at a time, starting with the newest. In a
large library, it can take a few hours until all titles have ratings, trailers, and collections.
