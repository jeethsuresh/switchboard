# Switchboard Streaming and Send

Open **Streaming** beneath HDMI 3 (Left from the center → Down twice). The TV waits for a sender; it does not open YouTube's website or mirror another screen. Back during playback stops the video and returns to the receiver. Back again exits. Home, switching to HDMI, and leaving Streaming stop the player and close its network listener.

## Connect once

1. Install Switchboard TV 0.4.0 on the TV and Switchboard Send on Android, macOS, or Linux.
2. Put both devices on the same trusted network and open Streaming on the TV.
3. In Send, choose **Find TVs**, or enter the TV's displayed `http://IP:8787` address. Enter the TV's six-digit PIN and select Pair.
4. Paste a YouTube video, YouTube livestream, Twitch channel/VOD, direct media URL, or supported web page URL and select **Send to TV**. Android also accepts links through the system Share menu.

Pairing survives restarts. Each TV has a persistent UUID and each sender receives its own random token. Saved TVs are rediscovered by UUID, so a DHCP address change does not require pairing again; Find TVs retries discovery if necessary. A router's client isolation, VPN, or blocked multicast may require entering the current address manually. **Forget paired devices** on the TV revokes all tokens; Forget in Send removes only that sender's local saved connection. No hosted service, account, subscription, or Google Cast receiver is required.

The **original page/channel URL** is retained. The TV resolves signed CDN URLs when playback starts; those temporary URLs are never treated as permanent bookmarks. A source itself can still be removed, made private, or require an account. Detected CDN media links can expire; reopen the source page to detect a new link.

## Playback and ads

The TV uses Media3 ExoPlayer and Android's native media codecs, including HLS and DASH. Separate YouTube video/audio tracks are merged during playback, without downloading or transcoding a complete video on the sender. Remote D-pad/player controls work; senders offer Pause, Play, Stop, and playback status. Codec, HDR, maximum resolution, and audio support depend on the TV hardware and the source.

YouTube is resolved using the bundled yt-dlp Android runtime and QuickJS, without loading the advertising player. The extractor checks for an official yt-dlp update on the first page lookup each day; the TV also has an explicit Update video extractor button. Official YouTube JavaScript challenge components may be fetched by yt-dlp. YouTube changes can require new extractor/runtime releases, and login challenges or region restrictions can prevent playback.

SponsorBlock is on by default for YouTube VOD. Sponsor, self-promotion, interaction, intro, outro, preview, and non-music segments are skipped; the TV toggle disables skips for the current receiver session. Requests use SponsorBlock's four-character SHA-256 prefix API, match the actual video ID locally, reject stale-duration ranges, and merge overlapping ranges. It never submits viewing statistics or votes. Live video has no reliable VOD timeline and is excluded. If SponsorBlock is unavailable, playback continues with a visible notice. Unsubmitted sponsorships cannot be detected.

Twitch live/VOD use native HLS. On Twitch CDN playlists, segments explicitly marked by `Amazon` titles or `twitch-stitched-ad`/`stitched-ad-` date ranges become HLS gaps: Media3 does not download/play those marked segments. Sequence numbers, timestamps, and discontinuities are preserved. Playback can wait/freeze through server-side ad breaks when Twitch supplies no live replacement. Unmarked stitched ads and creator-read promotions cannot be reliably recognized, so universal seamless Twitch ad removal is not guaranteed.

## Web and legacy Flash-hosted video

Send the page first to let yt-dlp's site/generic extractors find its media. For JavaScript-based HTML5 players, use Browse for video, start the page's video, then select a detected media item. Find page videos also reads the current `<video>`/`<audio>` sources. Desktop detection additionally examines response MIME types; Android observes media request extensions and DOM sources. Both support direct MP4, WebM, HLS, DASH, and other containers supported by Media3.

A Flash-era site's underlying HTTP FLV/H.264 video can be extracted and sent. SWF applications, arbitrary Flash bytecode, RTMP-only content, legacy codecs absent from the TV, DRM-protected players, and browser-local `blob:`/MediaSource buffers are not native network media. For a blob player, use its detected upstream HLS/DASH URL or original page. There is no screen capture, DRM bypass, paid-content unlock, or guaranteed extraction from every site. Embedded advertisements are not universally identifiable on arbitrary sites.

Detected media sends include only its URL, MIME type, browser User-Agent/Referer, and cookies scoped to that media URL, when needed. They do not copy the full browser cookie store. Browser sessions remain local; desktop remote pages run sandboxed with no Node integration, preload bridge, or receiver token. Android WebView has no JavaScript-to-native bridge and disallows file/content access.

## Local-network protocol

The receiver listens only while Streaming is open, on TCP 8787. DNS-SD service `_switchboard._tcp.` advertises `id` and `protocol=1`. There is no background receiver, wake-on-cast, router forwarding, or Internet relay.

| Request | Authorization | Body/result |
| --- | --- | --- |
| `GET /v1/info` | None | `{protocol:1,id,name}` |
| `POST /v1/pair` | On-screen PIN | `{pin,clientId}` → `{protocol:1,id,token}` |
| `POST /v1/play` | `Authorization: Bearer TOKEN` | `{requestId,url,direct?,mime?,headers?,sponsorBlock?}` |
| `POST /v1/control` | Bearer | `{requestId,command}`; pause/resume/stop, or seek with nonnegative `seconds` |
| `GET /v1/status` | Bearer | `{state,error,positionSeconds}`; accepted playback requests may subsequently fail |

Only HTTP(S) source URLs are accepted. Request JSON is capped at 16 KiB. Browser Origin requests are rejected, credentials are compared in constant time, PIN attempts are limited to five/minute, and at most 16 senders are saved. The PIN rotates every ten minutes. A bounded 64-entry request-ID set prevents duplicate commands within a receiver session. Four workers and socket timeouts bound connection handling. No video titles, URLs, PINs, or tokens are logged by application code.

Pairing/control use local HTTP, not TLS: use a trusted LAN, and do not expose the port publicly. Tokens live in app-private Android preferences and a private desktop configuration file (OS-backed encryption where available). The TV stores no browser cookies or source history; detected-media headers exist only for the current request/player. This feature adds Internet/LAN media dependencies to the formerly dependency-free launcher, but the receiver and player initialize only when Streaming is opened.

## Build

Requires JDK 17+, Android SDK 36 and the pinned Gradle wrapper. The new Android sender follows [ANDROID_NAVIGATION.md](ANDROID_NAVIGATION.md).

```sh
bash tests/run-tests.sh
./gradlew :cast-protocol:test :app:assembleDebug :sender-android:assembleDebug :app:lintDebug :sender-android:lintDebug
```

Outputs are `app/build/outputs/apk/debug/app-debug.apk` and `sender-android/build/outputs/apk/debug/sender-android-debug.apk`. These development APKs use a debug key; preserve your existing signing key when updating an installed TV APK. Do not uninstall the existing launcher just to install an APK signed by a different key: that would erase its preferences and mappings.

Desktop requires Node 22.12+ and npm. Electron 43 installs its development runtime explicitly:

```sh
cd sender-desktop
npm ci
npm run setup
npm test
npm start
npm run dist -- --linux --x64
npm run dist -- --mac --x64 --arm64
SWITCHBOARD_SEND_EXECUTABLE=./dist/linux-unpacked/switchboard-send npm run test:ui
```

Linux ships a portable tar.gz; extract and run `switchboard-send`. macOS ships separate Intel/Apple Silicon ZIPs containing `.app` bundles. They are unsigned/unnotarized development builds; use Finder's Open action as permitted by macOS security settings. CI builds Android, Linux, and both macOS architectures, runs protocol/native focus tests and lint, and smoke-tests the packaged desktop app on Linux and the macOS runner's native architecture. There is no automatic release publishing workflow.

## Validation boundaries

Regression tests exercise real receiver HTTP sockets, pairing persistence/revocation/rate limits, authorization, rejected origins/URLs/headers, bounded bodies, duplicate commands, sponsor ranges, marked Twitch ad gaps, destination branches/bounds, and the launcher Streaming focus path. Desktop smoke tests exercise actual Electron pairing, original-URL sending, controls/status, DOM/network media detection, scoped-cookie forwarding, and remote-page isolation against a local fixture.

Compilation and fixture tests do not establish live YouTube/Twitch availability or physical TV codec behavior. Those require on-device playback with real streams. macOS archives built on Linux are structurally verified; launching them requires macOS. Preserve the physical-TV/ADB instructions in HANDOFF.md when performing device testing.

### Emulator probes

On an isolated API 34+ emulator, build both instrumentation APKs with
`./gradlew :app:assembleDebugAndroidTest :sender-android:assembleDebugAndroidTest -PprobeRunner=ca.jeeth.switchboard.StreamingProbe`, then run `bash tests/run-device-tests.sh`. The script installs only the built apps/test APKs and changes navigation/animation settings on the selected emulator. It must not be run against the owner's physical TV. The receiver probe uses a synthetic local MP4 and checks authenticated play/pause/stop plus listener teardown. The sender probe injects actual OS left/right gestures, cancellation, hardware Back, a modal, and IME dismissal. CI runs these with an accelerated Android 15 emulator.
