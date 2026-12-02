# Subtitles in Streams

Players of AnyStream load all cues of a text subtitle and draw them over the picture. A TV that is used with AirPlay and
the small window of iOS only show what is part of the stream, so HLS streams also have a master playlist:

| Address below `/api/stream/{mediaLinkId}/hls` | Content |
|---|---|
| `master.m3u8?subtitles=true` | The stream and all text subtitles |
| `playlist.m3u8` | The segments of the video, also used without the master playlist |
| `subtitles/{trackId}/playlist.m3u8` | One WebVTT segment for each segment of the video |
| `subtitles/{trackId}/{index}.vtt` | What is shown during this segment |

All of them need the `token` of the session. With [automatic quality](automatic-quality.md) the master playlist has all
sizes, and the subtitles only when they are asked for.

**Rules**

- `PlaybackSource.masterUrl` is only for players that need it, the others use `url`. It is null when the original file is
  played, without text subtitles, and when the video can't be described: AVPlayer refuses HDR without its
  `VIDEO-RANGE` and `FRAME-RATE`.
- The subtitles have the order of the text tracks in `PlaybackSource.subtitleTracks`, which is how the app finds them.
- None is selected automatically. The app selects one while AirPlay or the small window is active, and stops drawing it.
- A session with `PlaybackRequest.streamsSubtitles` doesn't play the original file while a text subtitle is chosen.
  If that stream can't start within 30 seconds, for example because of the limit for converted videos, the original file
  is played without it.
- AVPlayer waits for the segments of a selected subtitle and stops the video when one is missing. Answer with an empty one
  when it can't be read.
- Until all subtitles of a file are extracted, each position that the player seeks to reads its own part of the file. At
  most three are read at the same time. The one that wasn't needed for the longest time is ended for another, and its
  requests get empty segments.

**Time**

ffmpeg adds 1.4 seconds to all timestamps in MPEG-TS, but none in fMP4. Every WebVTT segment tells this in its
`X-TIMESTAMP-MAP`. `SubtitleTimingTest` compares it with real segments, copied and encoded, from the start and after
seeking.
