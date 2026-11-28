# Playback validation — 2026-11-28

## Physically validated baseline: 0.4.2

Tests ran on the owner's TCL Android 12/API 31 TV, using its native Media3 player and hardware decoders. No emulator result is substituted for these observations. The temporary probe required explicit external-media opt-in and checked actual rendered video frames, decoded audio buffers, live timelines and advancing position.

## Real services

| Case | Public test source | Observed playback |
| --- | --- | --- |
| YouTube VOD | [Veritasium: Collatz Conjecture](https://www.youtube.com/watch?v=094y1Z2wpJg) | 3840×2160, native audio/video |
| YouTube Live | [Lofi Girl's current broadcast](https://www.youtube.com/@LofiGirl/live) | 1920×1080, live timeline, native audio/video |
| Twitch Live | [Lofi Girl](https://www.twitch.tv/lofigirl) | 1920×1080, live timeline, native audio/video |
| Twitch VOD | [NASA: U.S. Spacewalk 101](https://www.twitch.tv/videos/2920156347) | 1280×720, seekable VOD, native audio/video |

All four service paths passed on 0.4.1. An old YouTube livestream ID was correctly rejected as an unavailable recording; the channel `/live` destination resolved the current broadcast. Twitch had an initial buffering period before content frames became available. These are dated observations of the public sources, rather than a guarantee that a broadcast/recording will remain available.

## Four-second YouTube hitch

The initial implementation reproducibly starved at about 4.64 seconds with only 4.713 seconds buffered. The decoder had rendered 114 4K frames with zero drops. Progressive YouTube tracks were being opened as unbounded HTTP requests, ignoring the extractor's finite-chunk hint. Version 0.4.2 fetches bounded CDN byte ranges while exposing the complete remaining file length to the extractor and preserving seek offsets. Only progressive Googlevideo media with a known size takes this path; HLS and unrelated servers retain their normal transport.

On the same 4K video, the corrected build buffered 55.6 seconds immediately and reached 62.121 seconds with 1,497 rendered video frames, 3,149 decoded audio buffers, zero dropped frames and **zero rebuffering events after playback started**. This test kept the original 4K selection. It did not hide the hitch by lowering resolution or skipping the first seconds.

## SponsorBlock on the real video

The actual SponsorBlock service returned a sponsor segment at 1240.6686–1328.521 seconds, merged with an adjacent marked range. With the actual TV toggle off, playback stayed inside the sponsor (1250.927 seconds in the corrected build). Turning the toggle on jumped to 1328.493 seconds, the native media duration; the slight difference from the submitted endpoint is clamped correctly. The video decoded normally before the test. SponsorBlock is excluded for livestreams and only skips submitted segments.

## Shared queue and request regression

The TV fixture probe passed real native decoding, automatic completion into the reordered next item, manual Next, preserving pending videos on Stop, and no playback replay when editing the stopped queue. A finite-range HTTP fixture rejected open-ended requests and verified exact bytes across chunk boundaries, non-aligned seeks, exact EOF, requested lengths and close behavior. Browser tests used two separately paired contexts to add/reorder/remove/play/clear the same queue, reload without replaying a command, render names as text, and fit the visible queue on a 320px-wide screen. JVM tests covered saved order/options, bounded storage, stale-edit conflicts and real authenticated HTTP idempotency.

## Mechanism and limits

The sender sends an original URL to the TV; it does not mirror the sender's screen or transcode a complete video. In the tested 0.4.2 baseline, yt-dlp plus its bundled QuickJS runtime resolved fresh media URLs. Version 0.5.0 adds anonymous public-player fast paths and retains that fallback; its separate validation boundary is recorded below. Media3 merges separate YouTube audio/video sources and uses Android's decoders. YouTube's advertising player is never loaded. SponsorBlock uses the four-character SHA-256 prefix API and checks the video ID locally; a 250ms player tick seeks past valid ranges.

Twitch resolves into native HLS. Explicitly marked Twitch ad segments are converted to HLS gaps while preserving sequence/timestamps. When the server provides no replacement content, playback can wait; this testing does not establish universal seamless Twitch ad removal. Arbitrary sites can use the generic extractor, direct HTTP media, or media URLs detected by the optional native sender's browser. SWF applications, DRM and browser-local blob buffers are not native network video sources. See [STREAMING.md](STREAMING.md) for details.

## Version 0.5.0 boundary

The new UI/joining changes build with Android lint and JVM regressions passing.
Two separate browser contexts exercised named joining/renaming/leaving, canonical
sender tags, shared queue and saved playlist create/rename/delete/add/reorder/play/
append, reload without replaying commands, ten-second control requests and a
320-pixel layout. The packaged Linux sender passed actual Electron named joining,
original-URL send, playback controls, HTML5 detection, scoped-cookie forwarding and
remote-page isolation. Both unsigned macOS architectures are packaged; native
macOS smoke validation runs in CI.

The TV became unreachable over ADB before this update could be installed. Its last
verified installed production build remains 0.4.2. The 0.5.0 public-player fast
paths and startup changes therefore must not be reported as measured physical-TV
startup improvements until retested there. The prior 4K range/SponsorBlock/live
results above describe the actual earlier TV tests. The original-key-signed 0.5.0
APK is ready for an in-place update; no power, CEC or global volume settings were
changed to regain access.
