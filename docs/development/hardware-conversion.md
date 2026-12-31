# Hardware Conversion

How videos are converted with graphics hardware. Everything is in `anystream.service.stream.encoding.hardware`, apart
from `EncoderDetector`, `VideoEncoder`, `VideoTarget`, `ToneMapper` and `SubtitleOverlay` one package above.

## Overview

| Part | Does |
|---|---|
| `HardwarePlatform` | Knows the arguments of one programming interface, like NVENC or VAAPI |
| `HARDWARE_PLATFORMS` | The only place where platforms are registered, best first |
| `EncoderDetector`, `DeviceTests` | Find the devices and test each step with short videos |
| `planPipeline` | Decides what the hardware does for one video and returns all arguments |
| `HardwareConversions` | Chooses the device, counts conversions, remembers failures |

Live streams, all sizes of [automatic quality](automatic-quality.md), prepared versions and converted downloads start with
`HardwareConversions.start(VideoJob)`. Pictures for seeking only decode and use `HardwareConversions.findDecoder`. A stream
converts one size at a time, so there is never a second output that would have to share the decoder.

## Steps

`HardwareStep` lists what hardware can do: `DECODE`, `DEINTERLACE`, `SCALE`, `TONE_MAP`, `OVERLAY`, `ENCODE`. The planner
goes through what a video needs in this order:

- A step uses the filter of the platform when the pictures are on the hardware already, or when all steps after it can stay
  there. Otherwise it uses the filter of the processor.
- `hwdownload` and the filters of `uploadFilters` are added between the two, so each happens once at most.
- Pictures stay on the hardware after decoding when the first step is done there. Otherwise they are decoded in the
  hardware and copied to system memory. All enabled, tested decoder formats qualify at any resolution.
- Rotated video is never decoded on the hardware with pictures that stay there, as ffmpeg only rotates them in the memory.
- Subtitles that need black bars around the video are drawn by the processor.
- Dolby Vision without a base layer is only encoded, unless the platform converts its colors.

Without a device, the arguments are those of the processor alone.

Preview thumbnails and movie credit detection use the same decoder settings. They keep keyframes on the GPU for
supported scaling and tone mapping, then download the frames for JPEG encoding or grayscale analysis. A hardware
failure or timeout triggers a software retry. Episode fingerprints and music loudness measurements use audio only.

## Write a Platform

1. Add a file `<Name>Platform.kt` with a class that implements `HardwarePlatform`.
2. Add it to `HARDWARE_PLATFORMS`. Nothing else has to be registered.
3. Write a test like `VideoPipelineTest` that compares the arguments of `planPipeline` with the ones you expect.

`encoder` identifies the platform, so there is one platform for each `VideoEncoder`. The options for encoding are in
`VideoEncoder.arguments`. Change them there when they are for everybody, or add to them in `encoderArguments`.

| Function | Returns |
|---|---|
| `findDevices` | One `HardwareDevice` for each card, empty when there is surely none. Has to be quick |
| `deviceArguments` | `-init_hw_device` and `-filter_hw_device`, called for every command. Gets the steps that are used, for devices that only some of them need |
| `decoderArguments` | With `keepsSurfaces`, `-hwaccel`, `-hwaccel_device` and `-hwaccel_output_format`. Without it, the same without the output format |
| `uploadFilters` | From the memory to the hardware, `format=nv12,hwupload` or `format=p010le,hwupload` by default |
| `downloadFilters` | The other way. Only when the hardware has pictures in a format that can't be downloaded as nv12 or p010 |
| `deinterlaceFilters` | One picture for each frame, not for each field |
| `scaleFilters` | Also converts between 8 and 10 bits |
| `convertsBitDepth` | False when `scaleFilters` can't do that. The planner then never asks for it, and the encoder gets 10 bits |
| `toneMapFilters` | From 10 bits to BT.709 with 8 bits (nv12). Null for a `range` that the filter converts wrong |
| `overlay` | The filter that draws the subtitle, what moves the subtitle to the hardware, and `videoFilters` when the video needs another format for it. The result has to be nv12 |
| `encoderUploadFilters` | From the memory to the encoder. Only when `VideoEncoder.inputFilter` doesn't work with all devices that `deviceArguments` opens for filters |
| `encoderFilters` | Only when the encoder needs another kind of surface, like `hwmap=derive_device=qsv,format=qsv` |
| `readLoad` | How busy the card is, for administrators |

Rules:

- Return null for everything that this ffmpeg doesn't have. `context.ffmpeg.hasFilter("tonemap_cuda")` tells whether a
  filter exists, and `hasOption("scale_vt", "format")` whether it has an option. For the second one the filter has to be in
  `inspectedFilters`. The Docker image has the ffmpeg of Jellyfin, other installations usually don't.
- Don't check the model of the card. Every step is tested on every device, so it is enough that the arguments are right.
- Look up every option in the source of FFmpeg or the patches of Jellyfin.
- Use the same `card` as the other platforms for the same card, as they share the limit of conversions. On Linux that is the
  path of the render node, which `findRenderNodes()` lists with the maker of the card.
- `id` must stay the same after a restart. `driver` should have the version when it is easy to find, as the tests are
  repeated when it changes, and at every start without it. `model` tells cards apart that would have the same `id`.
- Set `isGeneric` for an interface that reaches cards that others support better, like Vulkan. It is only used when none of
  the others works.
- On Linux, VAAPI platforms extend `VaapiSurfacePlatform`. What depends on the vendor looks at `HardwareDevice.maker`.
  `HardwareDevice.interfaces` has what `findDevices` found out about the card, like whether it shares pictures with OpenCL.
- Set `keepsFieldOrder` to false when the decoder loses which field is the first. The processor then decodes interlaced
  video, and the hardware can still deinterlace it.
- Set `hasLowPowerMode` when a device might only encode with `context.isLowPower`.
- Surfaces that `encoderFilters` moves to the encoder are tested, too. When that fails, the card only encodes.
- The planner adds `setparams` with the colors of the original at the start, and removes the HDR metadata after
  `toneMapFilters`.
- Use `createOpenClToneMap` for `tonemap_opencl`. HLG needs another curve than HDR10 there, as the filter makes it too dark.
- A frame that is wrong but has no error is worse than one that fails. White paper (203 nits) should be about as bright as
  with `ToneMapper`, otherwise return null for this range.

## AMD

### Linux

VAAPI has one platform for all cards, but the driver of AMD needs other filters. `AmdVaapiPlatform(others)` is registered for
`VideoEncoder.VAAPI`. It finds the cards of AMD by `HardwareDevice.maker` and replaces what they need differently. `others` is
`VaapiPlatform`, which does everything else for them, and everything for the other cards. It only looks for those, so that no
card is found twice.

| Step | Filters |
|---|---|
| Decode, encode | VAAPI. H.264 without reordered pictures, HEVC with the headers of the driver unless ffmpeg is the one of Jellyfin |
| Deinterlace, scale | `deinterlace_vaapi`, `scale_vaapi` |
| Tone mapping | `libplacebo` on Vulkan, for HDR10, HLG and Dolby Vision with and without a base layer |
| Subtitles | `libplacebo` to RGB, then `overlay_vulkan`, only with the options that Jellyfin adds |

- Pictures go from VAAPI to Vulkan as DRM PRIME and back without a copy. All devices have to be derived from the same `drm`
  device for that. libplacebo only runs on the device of `-filter_hw_device`, so that is Vulkan when one of these steps is
  used, and uploads need `hwupload=derive_device=vaapi`.
- The pictures come back as RGB. `scale_vaapi` converts them to nv12 and removes an offset that the encoder can't handle.
- Cards before Vega don't have `VK_EXT_image_drm_format_modifier`. Their pictures are imported by `hwmap` and copied by
  `scale_vulkan` first, which needs a change of Jellyfin. `findDevices` runs ffmpeg once for each card to find out, and keeps it
  with the version of Mesa in `driver`.
- Never use `tonemap_vaapi` and `overlay_vaapi`, the driver doesn't support them. OpenCL would have to copy all pictures, so
  the processor converts HDR when Vulkan is missing, after the hardware made the pictures smaller.
- Encoders pad 1080 lines to 1088 or, for AV1 on the first cards that have it, 1082. H.264 and HEVC say which lines are
  visible. For AV1 the additional lines can be seen.

### Windows

`AmfPlatform` decodes with D3D11VA and encodes with AMF. Its filters depend on ffmpeg:

- **Jellyfin**: `bwdif_opencl`, `scale_opencl`, `tonemap_opencl` and `overlay_opencl`. Each step maps the Direct3D surface to
  OpenCL and back, which needs surfaces from a pool with a fixed size. Newer versions also have filters for Direct3D like
  `scale_d3d11`, which could replace them when they have been tested more.
- **FFmpeg 8**: only `vpp_amf`, which needs an AMF device for the filters. With one of Direct3D it negotiates the wrong format.
- **Others**: the processor does everything between decoding and encoding.

H.264 is only decoded with the ffmpeg of Jellyfin, as others show broken pictures after seeking in files with open GOPs.
`forced_idr` needs FFmpeg 8 or Jellyfin. Without it, the test for keyframes fails and the encoder isn't used.

## VideoToolbox

`VideoToolboxPlatform` is for all Macs. They have a single device, as macOS distributes the work when there are several
encoders. There is no fixed number of conversions.

| Step | FFmpeg | FFmpeg of Jellyfin |
|---|---|---|
| Decode | H.264, HEVC, VP9, AV1 and MPEG-2, as far as the chip can | The same |
| Scale | `scale_vt`, which keeps the number of bits | `scale_vt` with `format`, which it needs |
| Convert HDR | Processor, after scaling | `tonemap_videotoolbox` |
| Subtitles | Processor, after scaling | `overlay_videotoolbox` |
| Deinterlace | Processor | `bwdif_videotoolbox` |
| Encode | H.264, HEVC and HEVC with HDR10. There is no encoder for AV1 | The same |

Tested with FFmpeg 8.1 on an M1 Max:

- Interlaced H.264, MPEG-2 and AV1 aren't decoded. ffmpeg then reports `Failed setup for format videotoolbox_vld`.
- `scale_vt` can convert colors, but isn't used for HDR10: it cuts off everything above 230 nits. White in HLG gets 61% of the
  signal instead of 84%. Its conversion from HLG to PQ is exact, though, with white at 203 nits.
- `scale_vt` reads the colors that the decoder found. `setparams` only changes them for pictures that are uploaded after it.
- `yadif_videotoolbox` returns right pictures but crashes when it ends, so it is never used.
- Without `-allow_sw`, ffmpeg only uses encoders in hardware.
- All forced keyframes are IDR frames, for H.264 and HEVC, also with pictures that never leave the hardware.

`tonemap_videotoolbox` wasn't run. By its source, `tonemap=mobius:param=0.3:tonemap_mode=max:peak=400` is the same curve as
the one of `ToneMapper`. Only colors that SDR doesn't have look different, as they are cut off. Average Y, U and V of
`testsrc2` with less saturation in HLG:

| | Y | U | V |
|---|---|---|---|
| Processor | 121.6 | 127.7 | 115.5 |
| `scale_vt`, then processor | 121.6 | 127.7 | 115.7 |
| `scale_vt` to PQ, then the formula of `tonemap_videotoolbox` | 120.9 | 127.0 | 116.0 |
| `scale_vt` to BT.709 | 96.8 | 125.7 | 121.1 |

Processor time for 5 seconds of HDR10 in 4K, converted to 1080p:

| | Seconds |
|---|---|
| Processor alone | 12.5 |
| Only decoded and encoded on the hardware | 7.7 |
| Also scaled there, colors converted by the processor | 5.4 |
| HDR kept in HEVC, or SDR | 0.2 |

## Known Limits

| Platform | Limit |
|---|---|
| Rockchip | Only with the FFmpeg of Jellyfin. The encoder has 8 bits, so HDR10 is always converted. There is no encoder for AV1. HDR and interlaced video need the OpenCL driver of the Mali card |
| Vulkan | Changing the size or the number of bits, and converting HDR need libplacebo. Subtitles need the FFmpeg of Jellyfin, as the original filter drops pictures between them. AMD, Intel and NVIDIA have different versions of the extensions for video, and older drivers have none |
| Video4Linux | Only encodes. The encoder isn't used when it writes the headers of H.264 only once, as segments can't be played without them. That is the case for the Raspberry Pi 4, whose driver can repeat them, but ffmpeg doesn't set `V4L2_CID_MPEG_VIDEO_REPEAT_SEQ_HEADER`. The Raspberry Pi 5 has no encoder |

## Detection

`findDevices` is called at the start of the server and only tests whether H.264 with forced keyframes works, for all
platforms at the same time. Videos can be converted from then on. `detectCapabilities` tests everything else:

- **Decoders**: small files are created with the software encoders of ffmpeg. They are decoded with pictures that stay on
  the hardware and are then downloaded, which fails when ffmpeg uses the processor instead. Formats for which there is no
  software encoder are trusted.
- **Filters**: grey pictures are uploaded, filtered and downloaded. They have to be grey afterwards. After
  tone mapping and drawing half transparent white, the brightness has to be right as well.
- **HEVC and AV1** are tested for support and speed even when the administrator disables their use for playback.

Cards are tested at the same time, everything on the same card one after the other. The result is in `hardware.json` in the
data folder. It is used again when the version, encoders and filters of ffmpeg, and the device with its driver are the
same. Devices that didn't work or don't tell the version of their driver, like those of AMD and Intel on Windows, are always
tested again. When an administrator repeats the detection, the old results are used until all new ones are there.

## Choice and Limits

`HardwareConversions` sorts the devices by the preferred one, then by the number of conversions on the card, then by the
order of `HARDWARE_PLATFORMS`. For HEVC and AV1, those that are too slow for the video come last. Cards that reached their
limit are skipped. The limit is the setting, or the number of other conversions that were running when a driver reported
that there are too many. That can be 0 when other programs use the encoder. It is tried again after 10 minutes.

HEVC and AV1 can't continue in software. They ignore the limit when a stream is running already, and only new videos avoid
a card that is full. After players got the header of such a stream, it stays on its device, also when an administrator turns
off the hardware.

## Failures

`VideoPipeline.findSuspects` finds the step that failed from the errors of ffmpeg, by the names of filters and known
messages of decoders. When nothing matches, it suspects the filters for tone mapping, subtitles and deinterlacing first, then
decoding and scaling, then encoding. The next command for this file leaves the suspects out. So each failure removes at least
one step until the device isn't used at all, and then the next device or the processor takes over.

`TranscodeSessionManager` starts the next command at the first segment that is missing. This also happens when nothing was
written for 30 seconds, which avoids the whole device for the file, as players don't wait for several attempts. Before the
first segment, 8 seconds without a file and without work for the processor are enough, and only decoding is avoided at first.
After failures of two files with the same codec, profile, size and target, the step is avoided for all of them. Everything is
forgotten after an hour, or after 10 minutes when ffmpeg only hung, as the computer can have been busy. It is also forgotten
when the server stops, and when the detection is repeated.

Tests that took too long are repeated at the next start, all other results are kept.

## Administration

- `GET /api/admin/hardware` returns a `HardwareStatus` with the devices, what they can do and why not more, their
  conversions, and the last failures.
- `POST /api/admin/hardware/detect` repeats the detection. It answers at once with `isDetecting`.
- `TranscodeSession.hardwareSteps` tells what the hardware does for a stream.
- `anystream --check-hardware` runs `HardwareCheck` instead of the server. It repeats the detection without `hardware.json`,
  converts videos of 4 seconds with `planPipeline` on every device, compares the average colors, pictures and keyframes with the
  processor, and tries again without the suspects after a failure. Use it for a new platform, and ask for its output when
  somebody has other hardware than you.
- `findHint` explains the usual reasons why a device doesn't work at all, by the messages of ffmpeg.

The settings are rows of the table `setting` with keys that start with `hardware.`, read by `readHardwareOptions`.
