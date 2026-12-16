# Automatic Quality

A player that sends `adaptsQuality` in its `PlaybackRequest` gets the address of `hls/master.m3u8` instead of a single
playlist. Players that don't know the field get what they always got.

## Sizes

`chooseSizes` decides which sizes a video is offered in, within the maximum of the user, the file and the player. There
is one `StreamPlan` for each of them. When the bandwidth of the user is limited, the largest size needs less than the
limit together with its audio. Users who may not convert videos get no sizes. Two things make it possible to change between them after every segment:

- **All segments start at the same times.** That is why the original video can't be one of the sizes, its keyframes are
  elsewhere.
- **The sound is the same**, including the number of channels.

The master playlist lists the size first that the server has prepared, as players start with that one. It is chosen by
the `bandwidth` of the request, which players remember from earlier streams.

The playlist of a size is `playlist.m3u8?token=...&size=1`, its segments are named `<media link>-s1-<index>.ts`.

A player that asks for [DASH](dash.md) gets the same sizes in one manifest, with mp4 segments.

## Encoders

`TranscodeSessionManager` keeps one `Stream` for each player and a `Session` for each of its sizes. A stream never has
more than one encoder, so it also counts once for the limit of the administrator:

- A segment of another size starts an encoder at that segment, and stops the one before. Only when the player still waits
  for a segment nearby in the old size, that one is finished first.
- Finished segments of other sizes stay available, but are the first to be deleted when the space runs out.
- What fails on the hardware for one size is avoided for the others too, see [Hardware Conversion](hardware-conversion.md).

## Measuring in the Players

The time that the server needs to start another encoder says nothing about the connection. ExoPlayer and AVPlayer measure
while they receive data. video.js measures from the request, which `measureBandwidth` in the web client corrects.
