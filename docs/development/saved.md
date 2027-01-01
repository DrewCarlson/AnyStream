# Saved on a Device

Users save titles on a device, and find them under **Saved**. "Downloads" is only what the server downloads, so clients
never use this word for files on a device. The code and the routes still have the older name.

`Downloads` in `client/core` keeps files of the current user on a device. It is shared, a platform only provides
`DownloadFiles` for small files and `DownloadTransfers` for the media. Where a platform can't download, dependency
injection has no `Downloads`, and the presenters that take it as an optional parameter offer nothing. The list is
`SavedScreenPresenter` at `Routes.Saved`, the settings are the page "Saved on this device".

Android implements it with the `DownloadManager` of Media3 in `MediaTransfers`, iOS with background sessions of
`NSURLSession` in `UrlSessionTransfers`.

## Requests

| Route | |
|---|---|
| `POST /api/downloads/{id}` | What is needed to play the file: tracks, size, and a version that changes when it is replaced |
| `GET /api/downloads/{id}/file?version=` | The original or converted file with ranges, `409` when it was replaced or is gone |
| `GET /api/downloads/{id}/orders/{order}` | How far a [converted file](#converted-files) is, `404` when the server has forgotten it |
| `DELETE /api/downloads/{id}/orders/{order}` | The device has the file or doesn't want it anymore |
| `GET /api/downloads/shows/{id}?user=&count=` | The next files of a show that weren't watched, for [kept episodes](#kept-episodes) |
| `GET /api/downloads/{id}/subtitles/{trackId}` | The cues, `202` while they are still extracted |
| `GET /api/downloads/{id}/extras` | Markers, subtitles and pictures for seeking as the server has them now, for a file that the device has already |
| `PUT /api/downloads/{id}/tracks` | The audio and subtitles that were chosen in a download, for other files of the title |
| `POST /api/downloads/check` | Whether files are still allowed and the same, with the latest positions and the revision of the extras |
| `POST /api/stream/progress` | What was played without the server |

Unlike the addresses of a stream, these need the header of a session. A download lasts longer than a session of the
player, so its access is checked for every request, and again while a file is sent.

## Storage

- Everything is stored by the id of the user: `{user}/{media link}/record.json`, its subtitles, and `{user}/progress.json`.
  A new version of a file has another key, so its bytes are never mixed with those before.
- When a file that the server has replaced is saved again, the complete one stays as `previous` in the record of the new one.
  It is played until the new one is complete, and is deleted once no player uses it. If there isn't space for both, it is
  deleted first. The new version keeps its subtitles and other small files in a folder of its own, `extras.directory`.
- Neither the address of the server nor a session is stored. `MediaTransfers.authorize` adds them to each request, and
  refuses it when somebody else is signed in.
- Requests contain the id of the user they are meant for. The server answers `409` when the session belongs to someone
  else, as another user can sign in while a request is prepared.
- `{user}/settings.json` has the quality of new downloads and the shows whose episodes are kept.

## Extras

Everything that a player uses besides the file is stored as well, so that playback without the server is the same: chapters
and skippable parts, subtitles, the pictures for seeking (`previews.bif`, the one file of `/api/image/previews/{id}`), lyrics,
and the files before and after an episode. Artwork is in `{user}/.artwork/{id}-{type}`, as all episodes of a show and all
tracks of an album use the same.

- `record.json` is the manifest. Its `extras` list the stored files and pictures with their size, which counts for the size
  that the user sees. They are deleted with the download, a picture with the last download that uses it.
- Each file is added to the record once it is there, so only what is missing is loaded later. `version` is set when nothing
  is, and has to be increased when the app stores something new. Records of earlier versions of the app have 0.
- At most two requests run at the same time. A failure never affects the download, and is tried again with the next sync.
- Pictures only use mobile data when downloads may, and leave the reserved space free.
- The server often finds markers and creates pictures days later. `POST /check` has a revision of them, and
  `Downloads.sync` asks for `/extras` when it is another one.
- `Pictures` shows a stored picture when neither the server nor the image cache has it after a second.

## Converted files

`POST /api/downloads/{id}` decides: the original is sent when the device can play it and the wanted `quality` doesn't
reduce it. Otherwise the server converts it, if the user may convert video, and the answer has a `conversion`. The bitrate
limit of the user applies to the converted file. The one for connections outside of the home doesn't, as a download may take
longer than the video. Video that everything plays (H.264 up to 1080p) is only repackaged.

- Each file is converted for one download. The device makes up the id of the `order`, so asking again doesn't convert the
  file twice. `download_conversion` is the queue: without a size and a problem an order is waiting.
- The version of the file is `converted-{id of the row}`. Ids are never used again, so parts of different files can't be
  mixed. `convertedFrom` has the version of the original, which `POST /check` and the tracks refer to.
- `DownloadConversions` converts one file at a time. It pauses while a player needs the processor. Files are in `downloads`
  of the data path, the one in progress in `downloads/work`, which is deleted when the server starts.
- A file is deleted when the device has it, when the download is removed, or when the device hasn't asked for 7 days. It
  orders the file again then. `downloads.max_gb` limits all of them together, and 2 GB of the disk stay free. An
  order that lacks space stays in the queue, and others that fit are converted meanwhile.
- The app asks every 5 seconds while it runs, and starts the transfer once the file is ready. When the app isn't running,
  the transfer starts the next time that it is.

Prepared versions use the same `PreparedVersionEncoder`, with its pausing, priority and check of the result. Their queue,
files and loop are separate: those belong to the library and stay, these belong to one device and don't.
`BackgroundWork.isConvertingDownload` keeps prepared versions waiting meanwhile, since nobody waits for them. An order
copies the file of a prepared version that has its height and at least its bitrate, when that isn't larger than the
converted file could be.

## Kept episodes

`Downloads.sync` asks for the next files of every kept show. It downloads those that are missing, and removes the ones that
were watched. Only downloads with `keptFor` are touched, never those that the user has started. A file also goes when the
server has enough others that come next, but not while a disk of the server is disconnected. Episodes that the user removes
don't come back. The network is the same as for all downloads.

On Android, `KeepEpisodesJobService` syncs every 6 hours, also when the app isn't used, and downloads for as long as the
system lets it, which is some minutes. The job ends with a restart of the device until the app is opened. On iOS it only
happens when the app is opened.

## Albums, playlists and audiobooks

An `AudioDownload` has the tracks or the book as the server described them, in `{user}/audio.json`. Its files are records like
those of videos, with `audio` set, so that the transfers, the space, access and new versions work the same. Several can use a
file, which is removed with the last one of them.

- `Downloads.startAudio` asks for one file after the other and lets other tasks run in between. What is missing is asked for
  again by the next `sync`, for example when the app was closed meanwhile.
- `sync` also loads the album, playlist or book again. Files that the server lists no longer are removed, unless
  `POST /check` has no version for them, as a disk of the server can be disconnected.
- The player for music asks `Downloads` for each file like the one for videos, and streams what isn't there. Tracks have no
  position, and playing them offline isn't reported to the server.
- The position in a book is part of `progress.json`. `/api/stream/progress` gets the file and the position in it like for a
  video, and `AudiobookDao.saveOfflinePosition` stores it unless the book was changed later. `Downloads.openBook` sends what is
  left, and uses the position of the server afterwards.

## Positions

An entry of `/api/stream/progress` is one time that something was played. It is identified by the user, the media link and
`startedAt`, and grows until the player is closed. While there is a connection it is sent every few seconds.

- The device can have the wrong time. `sentAt` tells the server the difference, all times are corrected by it.
- A position is only stored when it is newer than the current one, and than the last time that the title was marked as
  watched or unwatched or was removed from Continue watching. `forgotten_position` remembers the latter.
- `offline_playback` remembers which entries were received, so that sending one again changes nothing and a longer one
  extends its entry of the history. Rows are needed because the history can be deleted by the user.

## Platforms

**Android**

- From Android 14 a user-initiated job (`TransferJobService`) downloads, before that a foreground service
  (`TransferService`). Both may only be started while the app is visible. `MainActivity` does it again in `onStart`.
- `SyncJobService` sends positions once there is a network, also when the app isn't running.
- Media3 refers to files by `anystream-download://` addresses, which `createMediaSource` only reads from the cache.

**iOS**

- The system downloads while the app is suspended, and starts it when everything is done, which `handleDownloadEvents`
  receives. Closing the app in the app switcher ends all transfers, they continue when it is opened.
- A session can't change its networks, so there is one for Wi-Fi and one for all. Changing the setting moves the transfers.
- The header of the session is part of the request that the system stores. When it is refused, the next attempt starts
  with a new request.
- Files are `media/{user}/{media link}/{version}.mp4`, or with another extension, in the application support directory, without a backup.
  AVPlayer believes the extension, so it is chosen by the content. What was received of an interrupted file is in `.resume`.
- Nothing can wait for a connection. Positions are sent when the app is opened.
