# Library Management

AnyStream libraries represent a single kind of media (Movies, TV, etc.) and contain a list of content directories
which are regularly scanned to download metadata (title, posters, ratings, etc.) and analyze media file contents
(audio/video codecs, bitrate, etc.).

## File and Directory Naming

To understand the file and directory structure of your media files, they must follow specific naming conventions
and folder structures.

Without following these requirements, your library may still be understood by AnyStream but alternative
naming/structures are not officially supported yet and may result in subtle issues viewing your library.

### Basic Requirements

There are two common requirements for proper scanning of your media library that apply to every kind of content:

1. Each type of content (TV Shows, Movies, Music, etc.) are in their own directory.

        /../media/TV/
        /../media/Movies/
        /../media/Music/
        /../media/Audiobooks/
        /../media/Books/

2. Media files are not located directly within the content directory, i.e. `../videos/TV` and `../videos/Movies` only
   contain other directories for specific shows and movies.

         /../media/TV/Noir (2001)/
         /../media/Movies/Primer (2004)/
         /../media/Music/Chairlift/

3. Content folders and files should include the original release year whenever possible to improve accuracy when
   automatically matching metadata.

### Movies

Movie files must be contained within a folder that shares the file's name.

For example, AnyStream expects to find movies structured like:

      /../Movies/The Cabinet of Dr. Caligari (1920)
      /../Movies/The Cabinet of Dr. Caligari (1920)/The Cabinet of Dr. Caligari (1920).mp4

Note the first line is the folder with the `<movie title> (<year>)` format, and the second line is the movie file with
a matching name and the video file extension.

Tags like `{tmdb-438631}` and `[tmdbid-438631]` in the names of movies and folders of shows are ignored.

#### Versions and Editions

Several files of a movie or episode are listed as one title. A menu below the play button chooses between them, grouped
by their edition:

| Name                                             | Shown as                                             |
|--------------------------------------------------|------------------------------------------------------|
| `Alien (1979) - 1080p.mkv`, `Alien (1979) - 4K.mkv` | Two versions, told apart by their quality and size |
| `Alien (1979) {edition-Director's Cut}.mkv`      | The edition "Director's Cut"                         |
| `Alien (1979) Directors Cut 1080p.mkv`           | The same, other known names are Extended, Theatrical, Final and Ultimate Cut, Special, Collector's and Anniversary Edition, Unrated, Uncut, Redux and IMAX |
| `Alien (1979) - Colorized.mkv`                   | A version called "Colorized"                         |

Names of editions only count behind the year, so "The Final Cut (2004)" is a movie. The tag can have any name and also
works in the name of the movie's folder and for episodes.

Without a choice, the version that you are watching is played, then the one that you played last, then the one with the
best picture. See [Playback State](6-streaming.md#playback-state) for where another version continues.

The server can also [convert versions in advance](6-streaming.md#prepare-versions) for devices that can't play the original.
They aren't listed here.

### TV Shows

TV Shows must have a directory with the show's title containing season folders which in turn contain individual episode
video files.

For example, AnyStream expects to find tv shows structured like:

      /../TV/Mister Rogers Neighborhood (1968)
      /../TV/Mister Rogers Neighborhood (1968)/Season 01/S01E01 - Change The First Program.mp4
      /../TV/Mister Rogers Neighborhood (1968)/Season 01/S01E02 - King Friday Challenges Change.mp4

Note each season has a folder with the `Season <number>` format where the number optionally contains a leading zero.

Each episode is contained within its respective season folder using the
`S<season number>E<episode number> - <episode name>` format where the season and episode numbers contain optional
leading zeros.

Season folders can have other names, like `Staffel 1`. A folder that directly contains the episodes of a show also works
without season folders, but files that are directly in the library folder are not matched.

Episode files may optionally use the `<show name> - S00E00 - <episode title>` format but the directory structure must
still contain a parent show folder.

These names are understood too:

| Name                                                     | Episode                                             |
|----------------------------------------------------------|-----------------------------------------------------|
| `Show - 1x02.mkv`, `Show S01 E02.mkv`                    | Season 1, episode 2                                 |
| `Show.S01E01E02.mkv`, `Show - S01E01-E02.mkv`            | Episodes 1 and 2 in one file                        |
| `Show - 1x01-02.mkv`                                     | Episodes 1 and 2 in one file                        |
| `Show.S01E01-02-03.mkv`                                  | Episodes 1 to 3 in one file                         |
| `The Daily Show 2024-03-15.mkv`                          | The one that aired on that day                      |
| `[Group] Show - 05 [1080p].mkv`, `Show Episode 5.mkv`    | The fifth of the whole show, without its specials   |
| `Season 2/05 - Title.mkv`                                | Season 2, episode 5                                 |
| `Specials/S00E01.mkv`, `Season 00/S00E01.mkv`            | The first special                                   |

A file with several episodes appears for each of them. Finishing it marks all of them as watched, and the player
continues with the first episode that isn't in the file. A file can have up to 10 episodes, which follow each other.

Numbers without a season can mean different episodes. When a show has several seasons, or when an episode aired a day
before or after the date in the name, the file is matched but also listed as a match that may be wrong, so that you can
keep it or choose another one. Files in folders like `Extras` or `Trailers` that only have a number are not matched.

When the metadata of a show doesn't have an episode yet, its file is listed as well. It is matched by itself once a refresh
of the show finds the episode.

Files that an older version of AnyStream could not match are tried again with "Retry processing" on their page in the
activity of the web client.

### Extras

Trailers, interviews and other bonus files are listed on the page of their movie or show, and are no titles of their
own. They are recognized by their folder or by the end of their name:

      /../Movies/Alien (1979)/Alien (1979).mkv
      /../Movies/Alien (1979)/Alien (1979)-trailer.mkv
      /../Movies/Alien (1979)/Interviews/Ridley Scott.mkv
      /../TV/Dark (2017)/Season 01/Extras/Making of.mkv

- **Folders** are called `Trailers`, `Featurettes`, `Behind The Scenes`, `Deleted Scenes`, `Interviews`, `Scenes`,
  `Shorts`, `Extras`, `Bonus`, `Special Features`, `Other` or `Samples`. They are inside of the folder of a movie, show
  or season. Folders directly in the library folder are not special, a show can be called "Extras".
- **Names** end with `-trailer`, `-featurette`, `-behindthescenes`, `-deleted`, `-interview`, `-scene`, `-short`,
  `-other` or `-sample`, also with a number like `-trailer2`. The end of an episode's title doesn't count, as in
  `dark-s01e03-the-interview`.

An extra belongs to the video with the same name, or else to the movie or show in the folder around it. When there are
several movies it stays without a title until you choose one with "Fix match". Extras of an episode are listed with its
show. Samples are kept out of the list. Playing an extra leaves no position and changes nothing about what you have
watched. Trailers can also play [before other movies](3-clients-and-mobile.md#cinema-mode).

Files with the number of an episode, like `Extras/S00E03.mkv`, are episodes. To use another file in such a folder as an
episode, choose the episode with "Fix match". The same works for a movie that looks like an extra, like
`Animation/Shorts/Bao.mkv`: choose the movie. It becomes an extra instead when it is a trailer, or when the library has
another file of that movie outside of the folder. Your choice stays when the library is scanned again.

Bonus files next to a movie or episode that an older version of AnyStream took for movies are corrected by the next scan,
together with their positions. The names of versions and editions are read then too. The length of MKV files is only known
for those that are added or replaced from now on. Without it, the page of a movie doesn't show the position of
another version, although the player continues there.

### DVDs and Blu-rays

A copy of a DVD or Blu-ray with its original folders is one title, called like the folder around it:

      /../Movies/Dune (2021)/BDMV/PLAYLIST/00800.mpls
      /../Movies/Dune (2021)/BDMV/STREAM/00001.m2ts
      /../Movies/Alien (1979)/VIDEO_TS/VTS_01_0.IFO
      /../Movies/Alien (1979)/VIDEO_TS/VTS_01_1.VOB

`Dune (2021)/Disc 1/BDMV` works as well. AnyStream finds the longest film on the disc and plays only that, with its
chapters, audio tracks and subtitles. The server always [converts the video](6-streaming.md#dvds-and-blu-rays). These are
not supported:

- **Encrypted discs.** The page of the file says so, and nothing is decrypted.
- **ISO images** and other images of discs. They are ignored, unpack them into a folder.
- **DVDs with several versions or angles of a film in the same files.** Of Blu-rays, the first angle is played.
- **Several episodes on one disc.** A disc is one movie or episode, save episodes as files of their own.

Discs that an older version of AnyStream took for many videos are corrected by the next scan.

### Theme Music

The page of a movie or show can play music. Put a file called `theme` into its folder, or any files into a folder called
`theme-music` there, of which the first one is used:

      /../TV/Dark (2017)/theme.mp3
      /../Movies/Alien (1979)/theme-music/Main Title.mp3

Every device plays MP3 files. FLAC, M4A, AAC, OGG, Opus and WAV work on those that know them. Files over 20 MB are not
played. The music is off until you [turn it on](3-clients-and-mobile.md#theme-music).

### Music

Artists, albums and tracks come from the tags of your files: title, artist, album, album artist, track, disc, year and
genre. Nothing is looked up on the internet. MP3, FLAC, M4A, AAC, Ogg, Opus, WAV, AIFF, WMA and other common formats are
read. Whatever the tags don't tell comes from the names, so files without tags work too when they are organized with an
artist directory containing album subdirectories:

      /../Music/Artist Name
      /../Music/Artist Name/Album Title (2020)
      /../Music/Artist Name/Album Title (2020)/01 - Track Title.flac

- **Several discs** belong to one album when their tags have the same album, or when they are in folders like `CD 1` and
  `Disc 2` inside of the folder of the album.
- **Covers** are images like `cover.jpg`, `folder.jpg` or `front.png` in the folder of the album, or the picture inside of
  its files. The image in the folder is preferred.
- **Compilations** are listed under "Various Artists". An album is one when its tags say so, or when files without an
  album artist in one folder have the same album but different artists. Set the album artist when that is wrong.
- **Changed tags** are noticed by the next scan, and a file then moves to its new album or artist. Albums and artists
  without files disappear.
- **Lyrics** come from a file next to the track with the same name, `01 - Track Title.lrc` or `01 - Track Title.txt`, or
  from the tags of the track. Those with a time for every line are preferred. They are read when somebody opens them, so
  new files don't need a scan. Times in the `SYLT` frame of MP3 files are not supported. Nothing is looked up on the
  internet.
- **Loudness** comes from the ReplayGain or R128 tags of a file. Without them the server listens to the whole file once in
  the background, one file after the other, and waits while it transcodes video for a player. Turn off **Measure the
  loudness of music** in **Settings > Maintenance > All server settings** to stop it after the current file, what was already found is still used.

### Audiobooks

A book is one file with chapters, such as M4B or MP3, or a folder with its files. Title, author, narrator, series, year
and genre come from the tags. Whatever the tags don't tell comes from the names:

      /../Audiobooks/Author Name/Book Title (2020)/01 - Chapter Title.mp3
      /../Audiobooks/Author Name/Book Title (2020) {Narrator Name}.m4b
      /../Audiobooks/Author Name/Series Name/2 - Book Title/01 - Chapter Title.mp3

- **Files in one folder** belong to one book when their tags have the same album, or no album. Folders like `CD 1` and
  `Part 2` inside of the folder of the book belong to it. M4B files with different names are books of their own.
- **The order** comes from the disc and track numbers of the tags when all files have different ones, or else from the
  names. In the names, 2 comes before 10.
- **Chapters** are read from inside of the files. When there are none, every file is a chapter.
- **The narrator** is read from the tags `narrator` and `composer`, the series from `series`, `series-part`, the movement
  or a grouping like "The Expanse, Book 1".
- **Covers** are found like those of music. An image in a folder with several books is not used.
- **The same book in two formats** is listed twice.
- **What is still missing** is [looked up online](#details-of-books-from-the-internet).

### Books and Comics

Both are in one kind of library. AnyStream reads EPUB, PDF and CBZ files:

- **EPUB** files tell their title, author, series, year, genres and description, also those from Calibre.
- **Comics** (`.cbz`) are read with their `ComicInfo.xml` when they have one.
- **PDF** files rarely have more than a title and an author. The cover is a picture of the first page.

Whatever a file doesn't tell comes from its name and folders:

      /../Books/Author/Title.epub
      /../Books/Author/Series/02 - Title.epub
      /../Books/Author - Title (1999).pdf
      /../Books/Saga/Saga 003 (2012).cbz
      /../Books/Batman (2011)/Batman 001.cbz
      /../Books/Saga/004 - Title.cbz

Comics that start again with number 1 need the year, or both runs become one title.

- **Several formats** of one book are shown as one, when they have the same author, series and title, or when only the
  extension of their files differs, like `Title.epub` and `Title.pdf`.
- **CBR** files are only read when they are ZIP archives with a wrong extension, which is common. Convert others, which
  are listed with the files that need attention, to CBZ.
- **Protected books** from shops can't be read, and PDF files with a password neither.
- **Changed files** are read again by the next scan. What users have read stays when only the title or author changes.

### Details of Books from the Internet

Turn on **Look up books online** in **Settings > Maintenance > All server settings** to get what the files of books and
audiobooks don't tell from [Open Library](https://openlibrary.org): the description, genres, the year and a cover. The page of a book also has a picture and biography of its authors. Files always win, and
comics are not looked up.

- **Finding a book** needs its ISBN, or a title and author that fit exactly. EPUB files and some audiobooks have an ISBN,
  a book without one and without an author is left alone. A wrong title or author has to be corrected in the file.
- **It takes a while**: five books are looked up in a minute, new ones first. They are asked for again after half a year,
  or a month when nothing was found, and when their title or author changes.
- **Refresh details** in the menu of a book, in the browser and for those who manage the libraries, does it at once.
- **Turned off** again, nobody is asked, and what was found stays.

Open Library gets the ISBN, title and author of a book, and nothing about you or your server but its address.

### Subtitle Files

Subtitle files should be placed alongside their corresponding video file using the same base filename.
Use language codes to indicate the subtitle language:

      /../Movies/Primer (2004)/Primer (2004).mp4
      /../Movies/Primer (2004)/Primer (2004).en.srt
      /../Movies/Primer (2004)/Primer (2004).es.srt

## Deleted, Moved and Replaced Files

AnyStream watches the library folders and also scans them once a day, for changes that couldn't be noticed, for example
on network drives. Change **Scan interval** in
**Settings > Maintenance > All server settings** to do that more or less often.

- **Deleted files** are hidden at once. When they come back they are shown again, with their title and playback
  positions. Otherwise their entries and positions are removed after 30 days, which can be changed with **Days to keep
  missing files**. What you have watched is always kept.
- **Moved and renamed files** keep their title and playback positions, also in another library folder of the server. They
  are recognized by their size and modification time, so nothing is recognized when several files share both. An episode
  that gets another number, season or range of episodes is matched again. When the name of a movie or of the folder of
  a show changes, apart from tags, the new name is looked up. The file keeps its title, also one that you chose,
  unless the search finds one that fits the new name better. The match is listed as one that may be wrong when the old
  title doesn't fit the new name, or only partly while the search found another one. Files can be played all the time.
  When the metadata provider can't be reached, the next scans try again. Episodes that you move into the folder of
  another show get the show of the files there.
- **Replaced files** with the same name keep their title and playback positions. Their audio and subtitle tracks are read
  again. A better version with another name is matched like a new file, and gets the positions of the file it replaces.

To move a library to another disk, add the new folder and wait until it is scanned before you remove the old one. Titles
and positions of the files in the old folder are lost when it is removed first.

Nothing is hidden when a library folder is missing or empty, because its disk is probably disconnected. When a disk inside
of a library folder is disconnected, its files are hidden until it is connected again, and are not removed after 30
days. Servers on Windows can't tell that, turn the removal off there when you use such disks.

**Settings > Libraries** shows the number of missing files of each library. Select it to list the files and to remove them
earlier. Connect all disks before, files of a disk inside of a library folder are removed too.

## Storage

**Settings > Libraries > Storage** in the web client and **Profile > Server > Storage** in the apps show what takes space, for
users with the permission to manage libraries:

- The size of each library, and the free space of each disk with its folders. Sizes are those of the last scan.
- The largest movies and shows, those with several versions, and those that nobody has watched for 3 months to 2 years. A
  title that was added since then isn't listed. Files with exactly the same size are marked as duplicates.
- What the server made itself: prepared versions, converted downloads and pictures for seeking. You can delete them there,
  your own files stay. Pictures are made again unless you turn them off, so that has to be done first.

Select titles or single versions to remove them from the library. Their files stay on the disk and the next scan adds them
again, unless an administrator also chooses **Delete the files from the disk**. This can't be undone:

- The videos are deleted, with the subtitles next to them that have the same name, and folders that are empty after that.
  Folders with anything else in them stay.
- A file with several episodes is deleted with all of them.
- Links to files are deleted instead of the files, and hard links only free the space once all of them are gone.
- Files stay if their disk is disconnected or read-only, if they changed since the last scan or since you opened the list,
  or if a linked folder leads to them from another place in any library.

If you delete files on the disk yourself, AnyStream notices it, see [above](#deleted-moved-and-replaced-files).

## Browsing

Movie and TV libraries can be sorted by title, date added, release date, score, your own rating and when you last watched
them, movies also by length and shows by their newest episode. Filters limit them to a genre, a decade, an age rating, a
lowest score, a resolution, HDR, an audio language, what was added lately, or to what you have watched, started or not
watched yet. With a resolution and HDR one file has to have both.

Libraries with 60 titles or more that are sorted by title have letters at their side, which lead to the first title that
starts with them. `#` stands for digits and signs. Albums and books have them too.

Every device remembers for each user how a library was sorted and filtered last. In the web client these choices are also part
of the address, so a filtered library can be bookmarked and shared. Such an address is used instead of the last choice.

The search finds titles by their name or original name, episodes, people and collections. The page of a person lists
everything they took part in. Only titles with a file on the server are found.

## Editing Titles

Users who manage libraries can correct the details of movies, shows, seasons and episodes in the web client: open the
title and select **More > Edit details**. What you enter stays when the metadata is updated, all other details
still get the newest values of the metadata provider. "Undo edit" gives a single detail back to the provider. An empty field
stays empty.

- **Sort title** is the name that a title is sorted by, for example `Alien 2` for "Aliens".
- **Age rating** also decides who can see the title, see [Limiting Users](#limiting-users).
- Files are still recognized by the original title when you rename them.

**More > Change artwork** shows the pictures that the metadata provider has for the title, to choose another poster or
background, and accepts your own pictures. They can be JPEG, PNG or WebP files with up to 20 MB, 12000 pixels on
each side and 40 megapixels. "Automatic" goes back to the picture that the title has without your choice. The web client shows a
change at once, the apps show it a little later, at the latest when they are started again after 10 minutes. The browser loads
the pictures that aren't on the server yet from the metadata provider.

### Artwork Files

A picture next to the files of a title is used instead of the one of the metadata provider, unless you chose another one:

      /../Movies/Primer (2004)/poster.jpg
      /../Movies/Primer (2004)/fanart.jpg
      /../TV/Noir (2001)/poster.jpg
      /../TV/Noir (2001)/Season 01/poster.jpg

`poster` is the poster and `fanart` the background, as `.jpg`, `.jpeg`, `.png` or `.webp`. The folder must belong to one
movie, show or season only. AnyStream copies these pictures when it scans the folder, and forgets them when the file is
deleted or the movie or show is moved to another folder.

### Music

Music libraries list their albums or artists. Albums can be sorted by title, artist, date added and release date, and
limited to a genre or a decade. The search finds artists, albums and tracks.

An album plays as a queue with next, previous, shuffle and repeat. The music goes on while you browse, and in the apps for
Android and iOS also in the background and with the buttons of the lock screen, headphones and cars. A bar shows what is
playing. Starting a video pauses the music, which can be continued afterwards.

The menu (⋮) of an album or a track has **Play next** and **Add to queue**. **Up next** in the player lists what is still
to come: choose a track to go there, and its menu to move or remove it. The queue stays on this device when you close the
app or the tab, with the position in the current track, and waits paused until you continue. At most 500 tracks are kept.
It is deleted when you sign out or change the profile.

The bar also shows the **lyrics** of the track. When they have times, the current line is highlighted, and choosing
another one continues there. In the browser it also has the **queue**, where any track
can be chosen. How music sounds is explained under [Music](6-streaming.md#music-and-audiobooks).

In the apps, press the bar to open the player. It lists the tracks that come next, press one to play it at once.

The menu of an album, artist or track adds it to a **music playlist**, or to a new one, at the end. Albums and artists are
added track by track in the order of their pages, and a track is in a playlist only once. "Playlists" in a music library
lists your music playlists, apart from those with [movies and episodes](#playlists). A playlist can be played in order or
shuffled, and the menu of a track moves or removes it. Tracks whose files are missing are hidden and come back to their place.
You can [share them](#sharing-playlists).

A music library starts with the albums that you **played recently**, and the albums and tracks that you **played most** in
the last 90 days. A track counts once you have heard half of it, or 4 minutes of a long one. Skipping doesn't count, a
repeated track does. When changed tags move a file to another album, what you have heard of it before is forgotten.

**Play mix** on the page of an artist, and in the menu of an album or track, plays about 50 tracks that fit to it: by the
same artist or with the same genres, and rather those that you haven't heard lately. With few matching tracks, others
from your music libraries follow. Every mix is different.

Nobody else can see what you listen to, not even administrators, and music isn't in the [history](6-streaming.md#history).
It is stored in the database though, and so in its [backups](7-maintenance.md#backups). **Clear listening history** under
**Settings > Playback** or **Profile > Playback** forgets all of it.

Music isn't listed under "Continue watching" and has no watched state.

### Audiobooks

Audiobook libraries list their books, authors or series. The page of a book has its chapters, which can be played
directly. The search finds books by their title and authors.

Every user, and every profile, has a position in each book that counts for all of its files, so you continue on any
device where you stopped. Books that you have started are in the same "Continue watching" list as everything else. A book
is finished when less than a minute is left, or less than 5 % of a short one. **Mark as finished** on the
page of the book changes that, and in the browser **Mark as not started** in its menu starts it from the beginning.

The player goes 30 seconds back or forward, to the next or previous chapter, and plays from 0.5 to 3 times as fast. The
speed is remembered for each book. The sleep timer pauses after some time or at the end of the chapter. Listening goes on
in the background like music, and the lock screen and headphones skip 30 seconds instead of a whole file.

Audiobooks can be [downloaded](3-clients-and-mobile.md#downloads) in the apps. They can't be added to playlists, and don't show up in
the history.

#### Podcasts

**Podcasts** at the top of an audiobook library lists what you have subscribed to. Every user, and every profile, has a
list of their own. **Add podcast** needs the address of the RSS feed, which most podcasts have on their website. There is
no search, as that would tell another service what you look for. In the browser the menu of the list imports and exports
an OPML file, to exchange the podcasts with other apps.

The server reads the feeds every hour, and those that don't answer less often. Administrators can start the task "Check
for new podcast episodes" at any time in the maintenance settings. New episodes are marked, and **Next episodes** has what
you have started and then the newest. Episodes play like audiobooks, with their chapters, a position and a speed that is
remembered for each podcast. The audio isn't stored, it comes from the server of the podcast through yours.

Feeds have to be in the internet, the server doesn't connect to addresses in its own network. The page of a podcast has
the newest 1000 episodes. When you unsubscribe, your positions in its episodes are forgotten.

Podcasts have no age rating. Users with an age limit only see them when titles without a rating are allowed, and never
those that are marked as explicit when they are younger than 18.

### Books and Comics

These libraries list their books or series. Books can be sorted by title, author, date added and release date, and limited
to a genre or a decade. The search finds them by title, author and series. A series has its books in the order of their
numbers, and every book shows the others of its series.

The server remembers for every user and profile where they stopped, on all devices. Books that were begun are on the home
screen under "Continue reading" until their last page, or the end of the last chapter. **Mark as read** and
**Mark as unread** change that. See [Reading](3-clients-and-mobile.md#reading) for the readers.

### NFO Files

NFO files next to the media describe it, in the format of Kodi that Jellyfin, Emby and others write too:

      /../Movies/Primer (2004)/Primer (2004).nfo
      /../Movies/Primer (2004)/movie.nfo
      /../TV/Noir (2001)/tvshow.nfo
      /../TV/Noir (2001)/Season 01/season.nfo
      /../TV/Noir (2001)/Season 01/Noir (2001) - S01E01.nfo

A `movie.nfo` counts when the folder belongs to one movie only, and `tvshow.nfo` and `season.nfo` in the folder of the
show or season. The NFO file of an episode can have several `episodedetails`, one for each episode in the file. A DVD or
Blu-ray folder is described by the `movie.nfo` next to it. NFO files of music, audiobooks and books are not read.

The ids of TMDB, IMDb and TheTVDB in a `uniqueid`, or in a link to TMDB or IMDb, decide which movie or show it is,
whatever the files are called. A file that only has a link is enough for that. Without an id, the title and year are looked
up. For episodes, the season and episode number in their NFO file come before the ones in the name of the file. A title
that you chose yourself stays. Titles that neither the metadata provider nor a [plugin](9-plugins.md) knows can't be added
with an NFO file.

These details are used: titles, plot, tagline, dates, age rating, runtime, genres, studios, cast and crew, ratings of
known sites and a trailer on YouTube. What you [edited](#editing-titles) comes first, then the NFO file, then the metadata
provider. Whatever the file leaves out comes from the provider, and so does the age rating when AnyStream doesn't know
the age for the one in the file. Pictures that it links to are not loaded, use [artwork files](#artwork-files) for your own.

AnyStream reads new and changed NFO files when it scans the folder. When one is deleted, the title gets the details of the
provider back. Files larger than 1 MB are ignored, and so is everything outside of the elements that describe a title, like
a DTD.

AnyStream can also write these files, so that other programs can read its details. Turn on "Write NFO files" when you edit a
library in the settings of the web client, it is off by default. The files are written next to the media, and again when
details change. This needs folders that AnyStream may write to, they are often mounted read-only for Docker.

- A file that another program wrote, or that you changed, is never overwritten. It is read instead, so to change details
  in AnyStream again, delete the file or edit the title.
- Nothing is written outside of the folders of the library, also not through symbolic links.
- Files are never deleted, also not when you turn this off again.

## Watched State

Every user has their own watched state. A title is marked as watched when you finish it, and movies, episodes, seasons
and whole shows can be marked as watched or unwatched in their menu or on their page. Marking a show leaves its specials
alone, they don't count as unwatched either. "Mark all before this as watched" in the **More** menu of an episode does it for
every earlier episode of the show.

The home screen lists what you started and the following episodes of your shows under "Continue watching", what you
watched last comes first. A title can be removed from it without changing what you have watched, a show returns once you
watch something of it again. "Undo" brings it back with its position, for some seconds after you removed it. "Start over" in the
menu of a title plays it from the beginning. The player shows the same list [when the credits start](6-streaming.md#playback-state).

## Changing Several Titles

In the web client, "Select" in the menu of a title in a movie or TV library starts a selection. A click then adds or
removes a title, and with Shift everything from the title before. The bar at the bottom marks the selected titles as
watched or unwatched, or adds them to your watchlist or a playlist. With the permission to manage libraries it also adds
them to a collection or refreshes their metadata.

Long libraries are loaded while you scroll. A selection with Shift and "Select the ... loaded" leave out what isn't
loaded yet, the bar shows how many titles are selected. Escape, another filter or leaving the library ends the selection.
If something can't be changed, the others still are, and a message tells how many weren't.

## Suggestions

The home screen also helps to choose something new. Everything comes from your own library, no other service is asked:

- **Because you watched ...** has titles with the same people or genres as something that you watched lately.
- **... you haven't seen** has the best rated titles of the genres that you watch most.
- **Unfinished shows** has shows with unwatched episodes that you don't continue at the moment, for example because you
  removed them from "Continue watching" or watched their last episode first.

The first two leave out what you have started or watched. New titles can take 15 minutes to appear in these rows.

**Settings > Home screen** hides rows or changes their order. This is stored on the server for every user, so all your
devices show the same. Older versions of the apps keep the usual order.

### Your Own Rows

Choose "Show on home" in the menu of a collection, a playlist, or a library of movies or shows to add it as a row to your
home screen. "Remove from home" in the same menu takes it away again. A library shows what was added to it last, a
collection or playlist its first 20 titles. For the episodes of a playlist the row has their shows.

You can have up to 20 rows of your own. New ones come after "Continue watching", the watchlist and the rows that you added
before, and can be moved, hidden and removed like the others. Only you see them, on all your devices. A row is left out
while nothing in it can be played, for example when its smart collection is empty or was deleted.

### Something Random

"Play a random title" in a library plays something that you haven't watched and that matches the current filters. Of a show
it plays the next episode.

The **More** menu of a show has "Play a random episode", which goes on with the episode after it, and "Shuffle episodes",
which goes on with other random episodes until all were played. Both leave out specials and include what you have watched.

## Title Pages

The page of a movie or episode shows the resolution, HDR and surround sound of the file that is played, and when it would end if
you started now. A season shows how long all of its episodes take and how much of that is left, once the length of every
file is known.

## Watchlist

"Add to watchlist" (the bookmark) on the page of a movie or show remembers it for later. The home screen lists these titles with the
last added first, and the menu of a card removes it again. Every user has their own watchlist, which works in the
web client and the apps. Titles stay on it when they were watched, and also when their files are missing or deleted.

## Playlists

"Add to playlist" in the **More** menu of a movie or episode puts it at the end of one of your playlists, or of a new one. On the
page of a season or show it adds all episodes that have a file, for shows without their specials. A title is in a
playlist only once. The web client lists the playlists in its menu, the apps list them under "Profile".

The menu of a title in a playlist moves it up, down or to an end, or removes it. "Play" continues with the first title
that you haven't watched, and the player then goes on with the next title of the playlist instead of the next episode.
Titles whose files are missing keep their place and are skipped. When you change a playlist while it is playing, the
player notices it near the end of the current title. Music has [playlists of its own](#music_1).

### Sharing Playlists

Nobody else sees your playlists, until you choose "Share" in the menu of one. This works for videos and music:

- **People in your household** are listed there. Choose "Can view", or "Can edit" to let them add, move and remove titles too.
- **Other users** are added by their username, as only administrators see who else uses the server. Profiles without a login
  can't do this, but share with their household.

The playlist then appears among the playlists of the others, with your name. Everybody only sees the titles that they have
access to, and has their own watched state. Changes show up on all devices at once. Only you can rename, share and delete
it. "Not shared" takes the playlist back, and with "Leave playlist" in its menu others remove it from their lists.

## Collections

A library has a "Collections" button that lists collections with titles of this library. The page of a movie or show links
to those that it is in. There are three kinds:

- **Automatic:** movies that belong together according to the metadata provider, from the oldest to the newest. They
  appear once the library has at least two of them, and can't be changed.
- **Your own:** movies and shows in any order, also from several libraries. "Add to collection" in the **More** menu of a title
  adds it to one of them or to a new one. The menu of a title in a collection moves or removes it.
- **Smart:** filter a library and choose "Save as collection". It always shows the titles that match now, in the chosen
  order. "Unwatched", "Started", "Last watched" and "My rating" refer to the person who looks at it. The
  filters can't be changed afterwards.

Everybody sees all collections, but only the titles that they may see, and no collection of which they may see nothing.
Creating, changing and deleting them needs the permission to manage libraries. Titles stay in a collection while their
files are missing.

"Play all" starts with the first title that you haven't watched and goes on like a playlist. Shows are played with all of
their episodes except specials. Only the first 500 titles of a collection are played.

## Personal Ratings

"Rate" (the star) on the page of a movie or show gives it 1 to 10 stars, which are shown next to the public ratings. Every user has
their own ratings, nobody else sees them. Sort a library by "My rating" to find your favorites.

## New Episodes

"Follow new episodes" in the **More** menu of a show tells you about its new episodes. Shows are followed by themselves when you watch one of
their episodes, mark one as watched, or import it as watched from another server. You can turn that off on the list of
new episodes, and stop following any show on its page. Shows that you had watched before the update to this version are
followed, too.

The list has the episodes of the last 30 days that you haven't watched and whose files can be played. It is behind
the bell at the top of the web client and under **Profile > New episodes** in the apps, with the number of those that
arrived since you looked at it. The Android app also asks the server about every four hours and shows a notification
for each show, if you allow it. Nothing is sent to anybody else for that. TVs and iPhones show new episodes only inside
the app.

### Upcoming Episodes

Below the new episodes is what airs in the next 60 days: the episodes of the shows you follow that have no file yet, by
day. The first and the last known episode of a season are marked. Specials are left out. The dates come from the metadata
of the show, so they can change, and a new season appears once it is announced. The page of a show tells when its next
episode airs, also when you don't follow it.

**In your calendar:** choose "Create a link" at the end of the page in the web client, copy the link, and subscribe to it
in the calendar app of your phone or computer. The app needs to reach the server, and decides itself how often it looks
for changes. Everyone who has the link can see your upcoming episodes, but nothing else. "Replace link" and "Remove link"
make the old one useless.

## Problem Reports

When something is wrong with a title, everybody can tell those who manage the libraries: "Report a problem" is on the
page of every title, in the player, and below the error when a video doesn't play. On the page of a title it is in the
**More** menu. Choose what kind of problem it is and describe it. A user can send 20 reports a day.

Everyone with the permission to manage the libraries sees all reports under "Problem reports" in the menu of the web client,
with the number of open ones. They can be filtered by state and kind. The server adds the name of the user, the path of
the file, the position, the device, and how the file was played if it still was at that moment. Answer a report, and
close it once the problem is solved.

You find your own reports with their state and answer in the menu with your name in the web client, or under **Profile >
Problem reports** in the apps. Reports stay when their title or file is removed.

## Limiting Users

Administrators choose what a user can see in the web client under **Settings > Users**, or before they create
an invite: some of the libraries, and titles up to an age. The age comes from the rating of a title in its country.
Titles without a known rating are hidden from users with an age limit, unless you allow them with **Show titles
without a known rating**. Music, audiobooks and books never have one, so all of them are hidden without that.

A change applies at once and ends what is playing if it is no longer allowed. Users who manage libraries or the server
always see everything. Older versions of the apps load pictures without telling who is signed in, so they only show those
of titles that no user is barred from.

Users can limit their own [household profiles](3-clients-and-mobile.md#household-profiles), for example for children.
The limits of the user who manages a profile apply to it as well.

What users can stream is limited [separately](6-streaming.md#limit-users).

## Metadata Updates

After an update of AnyStream that adds more details, existing titles are refreshed one after the other, starting with
the newest. In a large library it can take a few hours until all titles have ratings, trailers and collections.
