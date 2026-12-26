# Database

AnyStream uses a single [SQLite](https://www.sqlite.org) database for application data, media file references, and
metadata.

## SQLite

SQLite is the ideal choice for application portability and to maintain a simple developer experience.

**Portability**

- End users are not required to install additional software to run AnyStream (besides a JRE).
- Usage in a container (i.e. Docker) does not require multiple containers or multiple internal applications.
- SQLite has broad OS/architecture increasing the number of targets AnyStream can support.
- The database is a single file that can be backed up or transferred to different hosts without modification or errors.

**Simplicity**

- Reduced datatype complexity and limited niche SQL functionality support
- Built in full-text search ([FTS5](https://www.sqlite.org/fts5.html))
  and [JSON storage](https://www.sqlite.org/json1.html)
- Limited developer configuration required to build and run the project

Using SQLite is not a perfect experience, for example the lack of `RETURNING` support for `DELETE` statements results in
more queries and server code to verify and return result data.

With that said, it remains the best option for reducing the support overhead and maintaining a simple experience for
users.

There are no plans to change or support multiple databases.

## Libraries

There are 3 parts to consider for providing a stable developer and end user experience for the database:

**Migrations**

To maintain a stable database schema and content over time,
[Flyway](https://github.com/flyway/flyway?tab=readme-ov-file) is used to perform schema and data migrations.

Flyway is a JVM library that is bundled with AnyStream to track and perform migrations automatically.

**Database Driver**

[xerial/sqlite-jdbc](https://github.com/xerial/sqlite-jdbc?tab=readme-ov-file)
provides both the SQLite library and [JDBC](https://en.wikipedia.org/wiki/Java_Database_Connectivity) driver.

**Query DSL**

Interacting with the database is done via [jOOQ](https://github.com/jOOQ/jOOQ?tab=readme-ov-file).
It provides a familiar typesafe SQL DSL for Kotlin making SQL easy and safe with tight coupling to related server code.

[etiennestuder/gradle-jooq-plugin](https://github.com/etiennestuder/gradle-jooq-plugin?tab=readme-ov-file)
is used to integrate [jOOQ's codegen](https://blog.jooq.org/why-you-should-use-jooq-with-code-generation/) capabilities.

## Schema Design

[Single Table Inheritance](https://en.wikipedia.org/wiki/Single_Table_Inheritance) is applied when possible to simplify
building media kind agnostic application APIs.
For example: Metadata for movies, tv shows/episodes, and music artists/albums/songs are all stored in the `metadata`
table.

Files are in `media_link`. A file with a movie or episode has its `metadata_id`, and in `root_metadata_id` the movie or
show. Extras have an `extra_type` and only a `root_metadata_id`, so a query for files by `root_metadata_id` has to leave
them out unless it wants them. `chosen_at` is set when a user chose the title with "Fix match" or
accepted an uncertain match. Scans, NFO files and corrections by episode title leave the file alone then.

`MediaLinkDao.inPlayingOrder` decides which file of a title is played. Everything that shows or plays one file of a title
has to use it, otherwise a list plays another file than the page of the title.

Artists, albums and tracks are linked by their parent like shows, seasons and episodes. What only music has is in
`music_title`: its `key` finds the title again when another file of the same album is read. `music_file` keeps the tags
of each file, because the other files of an album decide whether it is a compilation. `music_loudness` has what
`LoudnessScheduler` found out about the version of a file. All titles belong to one library.
`MusicLibrary` is the only one that changes them, one file at a time.

`music_listen` has the tracks that users have listened to. `MusicListenRecorder` writes it from the positions of the
players. Unlike `playback_history` it goes away with its track, and administrators can't read it.

`scrobble_account` has the accounts of users at services like Trakt, and `scrobble` what still has to be sent there.
`ScrobbleQueue` fills it in the transaction that stores what was watched or heard, so use `WatchedMediaDao` and
`MusicListenDao.insert` for that. Imports write the tables themselves, because nobody wants to send those. `Scrobbling`
empties it. The credentials are encrypted by `CredentialsVault`, whose key is not in the database.

An audiobook is a single title that all of its files are linked to. `audiobook_title` has its `key`, authors and series,
`audiobook_file` the tags and the place of each file in the book. `AudiobookLibrary` is the only one that changes them.
`audiobook_state` has the speed and the position of a user, as the file that was played last and the position in it, so
it stays right when files are added in front. `playback_state` and the history have nothing about books.

A `podcast` is a feed that is read once for everybody who has a `podcast_subscription` to it. Neither it nor its
`podcast_episode`s are in `metadata`, because they belong to no library. `PodcastDao` returns an episode as an audiobook with
one file, and `PodcastPlayback` answers the websocket of the players for it. So the players know nothing about podcasts.
`podcast_episode_state` has the position of a user. Everything that users can make the server load has to use `PublicHttp`,
which refuses addresses in the network of the server.

Books are described in [Books](books.md).

### Episode Orders

`show_order` has the order of a show, as the ids that the provider has for its orders. Null is the default one.

- `display_order` is the one that the show is meant to have, and `applied_order` the one that the numbers in `metadata` are in.
  They differ until a refresh moved the episodes. `ShowOrderWriter` does that in one transaction: it only changes the season and
  numbers of the existing rows, so everything that belongs to an episode stays. Each order has its own seasons. Those of the
  others have no `parent_id`, and their order behind the `remote_id`.
- `file_order` is the one that the names of the files are in. It is independent, because files with absolute numbers or in a
  single season shouldn't put the whole show in one season. `FileOrders` and `OrderFinder` find it out, and `Identifier` matches
  files by it. A show has only one, but files with absolute numbers that don't fit are always looked up in an absolute order.
- `file_places` has the season and number of each episode in `file_order`. The stored numbers can be different ones, also when it
  is applied: the provider puts episodes that the order leaves out, and all but the first of those that share a number, in a
  season behind the last one. Files never belong to them just because of their number.
- `is_rematch_due` is set together with a new `file_order`, until `Identifier` has added the jobs that match all files again. When
  a file gets another episode, `MediaLinkDao` moves the watched marks that come from playing it.
- `is_chosen` is set when an administrator chose the order. The server doesn't change any of them then.
- `sources` has the attribution of the order, which has to be shown with it.

The `remote_id` of an episode always has the numbers of the default order. Everything that exchanges numbers with others, like NFO
files, scrobbling, imports and the search for subtitles, has to use `ShowOrderDao.findDefaultNumber` instead of `parent_index`
and `index`. It is null for episodes that only a file tells while another order is applied. When the provider doesn't have the order anymore or doesn't support orders, the numbers stay as they are.

The orders are only requested when at least three files don't fit. `EpisodeOrders` and `FileOrders` keep the answer while the
files of a show are identified. While the provider prepares them, files without a certain match wait, the others go on.

## Migrations

See [Flyway > Migrations](https://documentation.red-gate.com/flyway/flyway-concepts/migrations)

Migrations are written in standard SQL and stored in: `server/db-models/src/main/resources/db/migration`

Migrations are run automatically on server startup via `runMigrations()` in `RunMigrations.kt`.
The server will fail to start if any migration fails.

Before it changes an existing database the server saves a copy, see `DatabaseBackups`. A prepared backup replaces the
database even earlier, so nothing may connect to the database before `restorePrepared()` in `Application.module()`.

Never run `VACUUM` or `VACUUM INTO`: `searchable_content` is connected with `metadata` and `searchable_person` with `tag`
by the rowid, which SQLite may change.
Backups are made with the backup API of SQLite, which copies the pages as they are.

## Edited Metadata

A user can enter another value for a field of a title. Its row in `metadata_field_source` is then `locked` and remembers
what the provider says in `provider_value`, which gets back into `metadata` when the field is unlocked.

What an NFO file says about a title is kept in `metadata_nfo`. An import puts it over the values of the provider before
they are written, so for a locked field `provider_value` can come from the file. `library_nfo` lists the libraries whose
titles are written to NFO files.

- `MediaField` lists the fields that can be edited. Whatever else writes one of their columns has to leave locked ones
  alone and call `updateProviderValues()`, like `MetadataWriter` and `MetadataExtrasWriter`.
- Imports and edits of a title run one after the other, see `TitleLocks`.
- Compare the names of files with both the title and `MetadataDao.findAsProvided()`.

All pictures of a title are in `metadata_image`. `MetadataImageStore.shown()` decides which one is shown: the `selected`
one, the one next to the files (with a `local_path`), or the newest one of a provider. Those that a user uploaded or picked
from the provider have the source `user`, those that are only next to the files `local`. A picture that a provider has as
well keeps the source of the provider. Free pictures have a `credit`, which has to be shown with them. Check pictures from anywhere but the provider with `readPicture()`.

What can be chosen comes from every `ArtworkSource`: the provider (`MetadataProvider.findImages()`), the catalogs of music
and books, and `LocalPictures` for files. Clients only send back an address from that list, the server never opens another one.

## Using jOOQ

### Coroutines Support

### Data Models
