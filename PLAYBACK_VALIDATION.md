# Playback validation — 2026-11-28

## Installed 0.5.0 on the physical TV

Switchboard 0.5.0 (versionCode 8) was updated in place on the owner's TCL Android
12/API 31 TV using its original matching certificate. Native Media3 playback
rendered real video frames and decoded audio buffers. All six remote mappings,
other launcher settings, the TV UUID and existing sender credentials were
preserved. A pre-existing sender token successfully authenticated after migration.
The temporary test APK and test participants were removed; the remote guard is
bound with the complete original service list. Streaming was left waiting for a
sender. Power, CEC and global audio volume were not changed.

## Playback and startup

Times measure the TV play handler to its first rendered video frame. Repeats were
issued in the same receiver session; network and service conditions can change.
No full extractor fallback was needed for these tests.

| Case | Decoded video | First frame | Repeat | Rebuffers during observation |
| --- | --- | --- | --- | --- |
| [YouTube VOD](https://www.youtube.com/watch?v=094y1Z2wpJg) | 3840×2160 | 3.084s | 1.194s | 0 in 60s |
| [YouTube Live](https://www.youtube.com/@LofiGirl/live) | 1920×1080 | 3.506s | 0.863s | 0 in 15s |
| [Twitch Live](https://www.twitch.tv/lofigirl) | 1920×1080 | 4.343s | 1.114s | 0 in 30s |
| [Twitch VOD](https://www.twitch.tv/videos/2920156347) | 1280×720 | 3.588s | 1.311s | 0 in 15s |

The final 4K YouTube run reached 61.900s with
1,489 rendered frames, 3,132 decoded audio buffers,
zero drops and zero rebuffers. This retains the finite-range fix for the original
four-second stall. The older yt-dlp VisionOS benchmark on this TV took 15,396ms
for metadata extraction alone; the new first-frame figures include player setup.

## Twitch startup correction

The first 0.5.0 live test took 32,929ms to render and buffered once. A fresh public
site-profile playlist contained three Amazon-marked segments and one stitched-ad
date range. Its public embed counterpart had 15 segments and no such markers.
Live resolution now prefers that public embed profile; VOD retains the site
profile. On the same TV/channel, first frame fell to 4,343ms and the repeat to
1,114ms, with zero rebuffers during the 30-second observation. The corrected
candidate remains the unreleased 0.5.0/code 8 and is the installed/delivered APK.

Explicitly marked Twitch ads still become HLS gaps, and the maintained extractor
remains a fallback. This observation does not guarantee seamless removal of every
future ad break or unmarked creator promotion.

## SponsorBlock and audible sound

The actual SponsorBlock service supplied one merged range for the Veritasium VOD.
With skipping off, the actual native player stayed inside the sponsor at
1248.240s. Turning skipping on sought to 1328.493s,
clamped to the native duration. Live broadcasts correctly had no VOD sponsor
ranges. Submitted ranges cannot identify every sponsorship.

Initial probes intentionally muted only the ExoPlayer instance. The owner then
confirmed clear audible speech during an explicitly unmuted YouTube check at the
existing TV volume. Subsequent public playback checks enabled player sound. All
four service tests also verified actual decoded audio; no microphone recording or
global volume adjustment was used.

## Controls, playlists and participants

The physical TV passed the actual −10s/+10s buttons (12→22→12 seconds), zero/end
clamps and OS D-pad focus. The playlist drawer retained the same player and
advancing playback; Back closed it and restored button focus. Editing a paused
video's list preserved pause. Native create/reorder/rename/delete/cancel dialogs,
adding the current URL, persistence across reopening, the Home Playlists entry,
and playing a saved item without losing drawer focus all passed.

The queue fixture decoded real media and verified reordered automatic completion,
manual Next, retaining pending videos on Stop and no replay from stopped edits.
Two separate HTTP participants joined the actual TV without PINs, appeared by
name, received canonical sender tags despite forged request fields, renamed,
shared/reordered/renamed/removed/deleted a saved list, and left. These edits did
not replace the playing video. Only their own fixtures were removed. Actual TV
web assets matched the bundled source and expose the name-based sender page.

## Other regression and historical evidence

JVM protocol, QR and launcher regressions, Android build/lint, two-browser flows,
real Android sender edge gestures and packaged Linux/native macOS smoke tests are
covered separately by CI. The scripts that configure an emulator refuse physical
hardware. Use opt-in LivePlaybackProbe for TV work, then remove it and verify the
original accessibility guard as described in HANDOFF.md.

The original 0.4.2 YouTube failure starved at 4.64s with only 4.713s buffered,
114 rendered 4K frames and zero drops. Bounded Googlevideo requests fixed that
while preserving full file length and seek offsets. Its 62.121s validation had
1,497 rendered frames and zero rebuffers; the final 0.5.0 run above rechecks this.

Before the TV returned, a cloud emulator's YouTube VOD request returned
LOGIN_REQUIRED and its live page supplied no video ID; those were not counted as
playback passes. The physical 0.5.0 observations above supersede that installation
boundary. A separate home-network transport experiment resolved YouTube in 755ms,
decoded bounded 4K VP9/Opus samples, and fetched a live HLS manifest in 1,073ms.
Those host experiments are not used as TV startup measurements.

The sender supplies original URLs; the TV resolves fresh media addresses and uses
native codecs. YouTube's advertising player is not executed. SWF applications,
DRM and blob-only sources remain unsupported; see STREAMING.md for mechanisms
and limits. Private TV screenshots, credentials and preferences stay outside the
repository and source archive.
