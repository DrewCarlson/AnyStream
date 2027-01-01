# DASH

DASH is another description of the streams that HLS players get. There is one session with one encoder, one token and the
same limits. Only the first address that the player gets is different.

## Which Format Is Used

A player tells in `capabilities.dash` of its `PlaybackRequest` what it plays from DASH, with `fmp4` as the only container.
It is empty for players that only know HLS, which never get anything else.

| `streamFormat` | Result |
|----------------|--------|
| not set | DASH if it copies the video and HLS wouldn't, or if both copy the video and only DASH copies the audio. HLS otherwise. |
| `DASH` | DASH for every file with video that can't be played directly |
| `HLS` | HLS |

`PlaybackSource.mimeType` is `application/dash+xml` for DASH. The methods are still called `HLS_COPY`, `HLS_PARTIAL` and
`HLS_FULL`, they only tell what is converted.

What can be copied depends on the format (`StreamFormats.kt`):

| | HLS | DASH |
|---|---|---|
| Video | H.264, HEVC | H.264, HEVC, VP9, AV1 |
| Audio | AAC, AC-3, E-AC-3 | AAC, AC-3, E-AC-3, Opus |

The difference is that a manifest always names the codecs with profile and level. HLS playlists of copied video don't, and
video.js refuses mp4 segments without it. AC-3 is only copied when it is known to be in every segment, and never with automatic
quality.

`PlaybackAttempts` asks for `HLS` once a DASH stream failed, before it gives up the method. This is remembered for other audio
tracks and qualities of the same file.

A Chromecast plays DASH, too. The app that sends the video to it states what the receiver supports (`castCapabilities`).

## Addresses

All of them are below `/api/stream/<media link>/dash/` and need the `token` of the session as a query parameter.

| Path | Content |
|------|---------|
| `manifest.mpd` | The manifest, with text subtitles when `subtitles=true` is set |
| `video-<size>/init.mp4`, `audio/init.mp4` | The header of a track |
| `video-<size>/<index>.mp4`, `audio/<index>.mp4` | A segment of a track |
| `subtitles/<track>/<index>.vtt` | The same as in HLS |

They also work for HLS sessions whose segments are mp4, and the HLS playlists work for DASH sessions. Sessions with MPEG-TS
segments have no manifest.

## Manifest

`createDashManifest` writes a static presentation. The `SegmentTimeline` comes from `StreamPlan.segmentStarts`, so it is complete
before anything was converted. A request for a segment starts or continues the encoder like in HLS.

- There is one adaptation set for the video, one for the audio and one for each text subtitle.
- The video has a representation for every [size](automatic-quality.md), starting with the one that is prepared.
- The audio only has the chosen track, with its language, label, channels and purpose. Another track needs a new session, as the
  encoder reads only one.
- HDR10 and HLG are listed with the CICP values for primaries, transfer and matrix, but only while the video is still HDR.
- Codecs come from the header of the segments (`Mp4Header.findCodec`). For several sizes the level of H.264 is calculated, as
  the others have no header yet.

The apps draw subtitles themselves, so they leave out `subtitles=true`.

## Separate Tracks

Segments contain video and audio, but DASH players expect them apart. `readSegmentTrack` finds the media of one track in a segment
and writes a new `moof` for it. The media itself is sent from the file, nothing is converted or stored again.

The audio is the same in all sizes, so a request for it is answered from any size that has the segment. It never starts an encoder
for another size than the one that plays.

The header of mp4 segments belongs to one encoder. When hardware fails after the first segment was delivered, the session can't
go on in software like with MPEG-TS, and the player falls back to HLS.
