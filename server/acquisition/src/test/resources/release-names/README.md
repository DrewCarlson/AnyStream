# Names of releases

`ReleaseCorpusTest` reads every `.txt` file in this folder and prints all differences at once. To add names, for example from a
real library, put them into a new file or append them to one of these.

Each line has a name and what the parser has to read from it:

```
Quiet.River.2020.1080p.WEB-DL.DDP5.1.H.264-FOX => title=Quiet River | year=2020 | quality=P1080 WEB_DL | codec=H264 | audio=EAC3 5.1 | group=FOX
```

- ` => ` compares everything, so a field that isn't named has to be empty. `refused` means that the parser returns nothing.
- ` ~> ` only compares the fields that are named, an empty value like `year=` means that there must be none.
- A line with only a name fails, and the test prints it with everything that was read, ready to be checked and copied.
- Lines that start with `#` and empty ones are skipped.

| Field | Values |
|---|---|
| `title` | All possible titles, separated by ` // ` |
| `episodes` | `S1E2`, `S1E2-4`, `S1E2+5`, `S1E2 abs 26`, `date 2024-01-15 part 2`, `abs 153`, `abs 1-12 pack`, `S1`, `S1-3 part 2 extras`, `series`, `part 1-2 of 6`, `special S5 Title` |
| `named` | The title of the episode |
| `quality` | Names of `Resolution`, `ReleaseSource` and `QualityModifier` |
| `revision` | The version, `real` with its count, `repack` |
| `audio` | `TRUEHD 7.1 ATMOS, AC3 5.1` |
| `languages` | `deu+eng original several` |
| `subtitles` | `eng+fra burned` |
| `bonus` | Only bonus material, has no value |
| `year`, `edition`, `codec`, `bits`, `hdr`, `3d`, `service`, `group`, `part`, `imdb`, `tmdb`, `tvdb`, `checksum`, `unclear` | As in `ReleaseName` |
