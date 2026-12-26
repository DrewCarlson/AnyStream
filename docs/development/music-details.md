# Music details

Albums and artists come from the tags of the files. `MusicDetailsUpdater` asks the metadata service through `MusicCatalog` for
what is missing when `music.look_up_details` is on, which it isn't by default.

- `music_details` has the answer. `MusicLibrary.fillDetails` puts it into the gaps, so tags, covers from files and locked fields
  always win.
- An album is looked up by the release id in its tags, otherwise by a search that only counts when the service is certain.
- `RefreshScheduler` submits albums as `MetadataTarget.Book`, where only the id matters. It keeps at most five lookups open, with
  a lower priority than everything else, so new movies and shows don't wait for them.
- An answer that isn't ready yet is asked for again after ten minutes or more. Nothing waits for it.
- A picture for an artist is only looked up when somebody opens its artwork. The chosen one is shown with its credit.
- Artists can be looked up too, but nothing calls it yet. The apps have no place for the text. Once they have, artists have to wait for their albums, because an artist
  is found by them and not only by a name.
