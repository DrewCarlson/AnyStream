# Music details

Albums and artists come from the tags of the files. `MusicDetailsUpdater` asks the metadata service through `MusicCatalog` for
what is missing when `music.look_up_details` is on, which it isn't by default.

- `music_details` has the answer. `MusicLibrary.fillDetails` puts it into the gaps, so tags, covers from files and locked fields
  always win.
- An album is looked up by the release id in its tags, otherwise by a search that only counts when the service is certain.
- `RefreshScheduler` submits albums as `MetadataTarget.Book`, where only the id matters. It keeps at most five lookups open, with
  a lower priority than everything else, so new movies and shows don't wait for them.
- An answer that isn't ready yet is asked for again after ten minutes or more. Nothing waits for it. When a user asked for it,
  `requested_lookup` remembers that, so it also happens while the setting is off.
- The service answers with what it has when one of its sources is busy, and doesn't say so. What has no picture, genres
  or text is therefore asked for again after a day. Without a picture or genres it's then asked for every month.
- Artists wait until all albums that are due were looked up, because an artist is found by them and not only by a name. The
  picture of one is shown with its credit.
