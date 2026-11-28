# Downloads

`Downloads` in `client/core` keeps files of the current user on a device. It is shared, a platform only provides
`DownloadFiles` for small files and `DownloadTransfers` for the media. Where a platform can't download, dependency
injection has no `Downloads`, and the presenters that take it as an optional parameter offer nothing.

Only Android implements it so far, with the `DownloadManager` of Media3 in `MediaTransfers`.

**Requests**

| Route | |
|---|---|
| `POST /api/downloads/{id}` | What is needed to play the file: tracks, size, and a version that changes when it is replaced |
| `GET /api/downloads/{id}/file?version=` | The original file with ranges, `409` when it was replaced |
| `GET /api/downloads/{id}/subtitles/{trackId}` | The cues, `202` while they are still extracted |
| `PUT /api/downloads/{id}/tracks` | The audio and subtitles that were chosen in a download, for other files of the title |
| `POST /api/downloads/check` | Whether files are still allowed and the same, with the latest positions |
| `POST /api/stream/progress` | What was played without the server |

Unlike the addresses of a stream, these need the header of a session. A download lasts longer than a session of the
player, so its access is checked for every request, and again while a file is sent.

**Storage**

- Everything is stored by the id of the user: `{user}/{media link}/record.json`, its subtitles, and `{user}/progress.json`.
  A new version of a file has another key, so its bytes are never mixed with those before.
- Neither the address of the server nor a session is stored. `MediaTransfers.authorize` adds them to each request, and
  refuses it when somebody else is signed in.
- Bodies contain the id of the user they are meant for. The server answers `409` when the session belongs to someone
  else, as another user can sign in while a request is prepared.

**Positions**

An entry of `/api/stream/progress` is one time that something was played. It is identified by the user, the media link and
`startedAt`, and grows until the player is closed. While there is a connection it is sent every few seconds.

- The device can have the wrong time. `sentAt` tells the server the difference, all times are corrected by it.
- A position is only stored when it is newer than the current one, and than the last time that the title was marked as
  watched or unwatched or was removed from Continue Watching. `forgotten_position` remembers the latter.
- `offline_playback` remembers which entries were received, so that sending one again changes nothing and a longer one
  extends its entry of the history. Rows are needed because the history can be deleted by the user.

**Android**

- From Android 14 a user-initiated job (`TransferJobService`) downloads, before that a foreground service
  (`TransferService`). Both may only be started while the app is visible. `MainActivity` does it again in `onStart`.
- `SyncJobService` sends positions once there is a network, also when the app isn't running.
- Media3 refers to files by `anystream-download://` addresses, which `createMediaSource` only reads from the cache.
