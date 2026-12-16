# Switchboard Streaming and Send

Open **Streaming** beneath HDMI 3 (Left from the center → Down twice). The TV waits for a sender; it does not embed YouTube's web player or mirror another screen. Back closes the playlist drawer first. Otherwise Back during playback stops the video and returns to the receiver. Back again exits. Home, switching to HDMI, and leaving Streaming stop the player. The sender page, discovery and playlist controls stay available in the background.

## Connect once

1. Install Switchboard TV 0.8.0 on the TV. Find a QR in Streaming, the Playlists drawer, or below the player scrubber.
2. Scan the QR code with your phone, or type the TV’s displayed `http://IP:8787/` address into a browser on the same trusted network.
3. Choose your display name and select **Join TV**. There are no PIN codes. The browser remembers its own identity; the QR contains only the address.
4. Paste a YouTube video, YouTube livestream, Twitch channel/VOD, direct media URL, or supported web page URL and select **Send to TV**. −10 s/+10 s, Pause/Play/Stop/Next and current playback status are available on the page.

The sender is served directly by the TV. A foreground service starts from Home, when the remote guard connects, and on Android’s startup and update broadcasts. Sending a video can open Streaming through the enabled Switchboard remote guard. If Android blocks the background launch, open the pending video from the Switchboard sender notification. The QR updates with the TV’s address. Availability requires an active TV network connection. On TCL TVs that block third-party auto-start, enable Switchboard TV under **Safety Guard → Permission Shield → App Auto-Start**.

Participants exist in memory while joined. **Leave this TV** removes the session and revokes its token immediately. Closing or disconnecting a sender ends its session after two minutes without an authenticated request. Restarting the receiver clears all sessions. The queue and saved playlists stay on the TV and retain the sender name used when a video was added. The browser keeps its active token in tab session storage so reloading the page within a session works.

Native senders remember the TV address and can rediscover it by TV UUID after a DHCP change. Use **Join TV** to renew an expired session, and **Forget TV** to leave and remove the saved address. The TV's **Participants** view can remove people or clear the active sessions.

Open the QR link from a device on the TV’s Wi-Fi or home network. You can bookmark this address and use it from Home, HDMI or another app while the TV is online.

The web page sends original URLs for the TV to resolve. Use a native sender to detect media and cookies from a site opened in its embedded browser.

The **original page/channel URL** is retained. The TV resolves signed CDN URLs when playback starts; those temporary URLs are never treated as permanent bookmarks. A source itself can still be removed, made private, or require an account. Native senders include the source page when sending detected media. Expired manifests/segments trigger fresh resolution from that page, preserving VOD position, the live program timestamp across sliding windows (or live offset when timestamps are absent), pause state and language/CC choices. Direct stable m3u8 URLs are reopened on expiry too. Three consecutive unsuccessful recoveries stop with an error; healthy playback resets the retry budget. A signed URL alone cannot mint a replacement grant; send its original page.

## Website playback and troubleshooting

For a public page, send its original URL from the QR page. For a video that depends on
a signed-in session, join the TV in **Switchboard Send 0.4.0** on Android, Linux or macOS.
Choose **Browse for video**, sign in if needed, and play the video. Select **Adaptive HLS**
when available. The master playlist lets the player switch quality and find separate audio
and caption tracks. Audio-only choices appear below video when the playlist identifies them.
Leave the sender on the video page to allow renewal. Use a trusted network because
the connection from sender to TV uses local HTTP and can carry session cookies.

The sender identifies HLS using URLs, response types and bounded playlist checks.
Desktop inspects existing browser responses. Android can make a bounded range request
for an observed media candidate. A page that exposes only a browser-local blob, requires
unavailable cookies or generates a different media path on every load may need a manual
resend. The QR page cannot read another tab's session.

For detected HLS, each play gets its own in-memory session. The sender supplies the
selected request and up to twelve linked resources it observed, within the 16 KiB limit.
Android looks up cookies only for observed resources on the page's own origin and
uses exposed request headers for other origins. The TV rechecks scheme, host and port at each request and redirect. Extra key and
playlist credentials match their exact URL, including the query. Segment scopes can
cover other media segments in the same directory. The primary stream context applies
within the original directory when no more specific scope matches. The source user agent can follow the stream. Cookies, origin and referrer
stay scoped. New server cookies are isolated by origin and honor path, expiry and Secure.
A new grant replaces the previous headers and scopes, including omitted fields.

When a link fails, the TV can request a fresh link from the original sender. That sender
can reuse a newer matching stream or reload the same eligible GET page. It never opens
a URL supplied by a renewal request. Some players need you to press Play again. A declined
or unavailable renewal falls back to TV extraction from the original page, without sender
credentials. Switching videos, stopping, leaving or revoking the session ends assistance.
Keep a stable page URL in saved lists. Session credentials are unavailable for queued replays.

| What the TV reports | What to try |
| --- | --- |
| Site rejected a request (401 or 403) | Open the site in the native sender, sign in and send the detected video again. |
| Missing or expired link (404 or 410) | Send the original page so the TV can get a current URL. |
| Unavailable or invalid AES key | Check the sender session. Standard full-segment AES-128 requires access to the site's 16-byte key. |
| Unsupported SAMPLE-AES or a DRM license requirement | Use the provider's TV app or a supported alternate stream. |
| Unsupported codec | Choose another quality or audio track the TV can decode. |

The TV checks the master playlist's session hints and the selected playlists' key
methods and formats before decoding. Media3 handles standard AES-128 and key rotation.
Switchboard does not acquire provider DRM licenses. Diagnostics expose a short reason
and an action on the TV and through sender playback status.

## Shared watch queue

Use **Add to playlist** in the browser sender, choosing **Up next** or a saved list and an optional video title. Everyone joined to the same TV sees the same pending videos and can use **Up**, **Down**, **Remove**, or **Play now**. Changes refresh on other visible sender tabs every three seconds. Stale reorder/removal requests return a conflict and refresh the list instead of overwriting another person's edits. The queue holds up to 100 videos.

Adding while the TV is idle starts the first queued video. Otherwise the new item waits. Videos advance automatically when playback finishes; **Next** advances manually, including out of a livestream. **Send to TV** still replaces current playback immediately and preserves the pending queue. A failed video waits for a new URL or Next rather than silently draining the list. Clear queue removes pending items and leaves current playback alone.

Pending entries are saved privately on the TV across closing Streaming or restarting the app. Reopening Streaming waits for a sender; editing/removing a saved entry does not start playback. Select Play now or Next to resume. Only source URLs, optional titles, sender tags and SponsorBlock choices are saved. Resolved CDN links and source cookies are never added by the resolver to queue storage. If you explicitly save an already signed URL, it can still expire. The native sender apps retain their immediate-send controls; queue editing is available through any phone/desktop browser at the TV's QR address.

## Saved playlists and TV management

From Home, press **Down → Playlists → OK**, or select Playlists in the Streaming lobby. **Up next**, **Saved**, and **People** are available in the same manager. During a video, reveal the player controls and select **Playlists** for a right-hand drawer. Its Back action returns from a saved list to the library, then closes the drawer and restores focus to the playlist button. The video surface stays mounted; opening or editing a list preserves play/pause state.

Create, rename, delete, reorder and remove videos in named lists from either the TV or browser. **Save up next** copies the pending queue. On the TV, **Add current video** saves the original page URL. **Play all** replaces the pending queue and starts its first item; **Add to queue** appends a copy. Playing one saved item leaves the saved list intact. Saved lists remain on the TV across receiver restarts. Limits: 20 lists, 100 videos per list, 500 saved videos in total. Revision checks reject stale destructive edits. API sender tags are assigned by the TV from the joined identity, rather than trusted from request bodies.

## Opening performance

Public YouTube videos first use a short anonymous watch-page request for visitor context, followed by a public player metadata request. Twitch channels/VOD first use the public playback-access-token endpoint and construct a native HLS manifest URL. Live channels prefer the public embed profile, which avoided the marked ad-only startup playlist observed with the site profile during TV testing; VOD retains the site profile. Unsupported responses, challenges, clips and other sites fall back to yt-dlp/QuickJS. Unsupported native formats retry through the maintained extractor. Expired grants are re-resolved repeatedly over a long session rather than limited to one retry.

Extractor initialization and the daily official update run asynchronously from the lobby rather than blocking each video. Up to eight resolved entries are cached only in RAM (VOD five minutes, live thirty seconds); the first queued public video is prefetched while current playback runs. Cache hits do not extend expiry. Media failure and network loss invalidate entries. Source cookies are not persisted. The original URL remains the saved destination. First-frame timing includes fallback attempts and is exposed as `startupMs`; actual performance depends on network and service responses.

## Playback and ads

The TV uses Media3 ExoPlayer and Android's native media codecs, including HLS and DASH. Separate YouTube video/audio tracks are merged during playback, without downloading or transcoding a complete video on the sender. Finite byte-range requests honor the extractor’s chunk-size hint for progressive YouTube media. This avoids the CDN throttling seen with an open-ended request, while preserving the full file length and arbitrary seeks. HLS/DASH manifests and unrelated media servers keep their normal request paths. The player has Playlists beside the settings wheel, Audio and CC in the settings drawer, and a sender QR centered below the scrubber. The playlist drawer also shows the QR. The player controls and open drawer dismiss after three seconds without remote input, including when paused or a control is highlighted. Remote key presses restart that timer. The browser still provides relative seeking and Next. Codec, HDR, maximum resolution, and audio support depend on the TV hardware and the source.

YouTube uses the anonymous public-player fast path described above, with the bundled yt-dlp Android runtime and QuickJS as fallback, without loading the advertising player. The extractor checks for an official yt-dlp update asynchronously from the lobby each day; the TV also has an explicit Update video extractor button. Official YouTube JavaScript challenge components may be fetched by yt-dlp. YouTube changes can require new extractor/runtime releases, and login challenges or region restrictions can prevent playback.

SponsorBlock is on by default for YouTube VOD. Sponsor, self-promotion, interaction, intro, outro, preview, and non-music segments are skipped; the TV toggle disables skips for the current receiver session. Requests use SponsorBlock's four-character SHA-256 prefix API, match the actual video ID locally, reject stale-duration ranges, and merge overlapping ranges. It never submits viewing statistics or votes. Live video has no reliable VOD timeline and is excluded. If SponsorBlock is unavailable, playback continues with a visible notice. Unsubmitted sponsorships cannot be detected.

Twitch live/VOD use native HLS. The public embed live profile reduces the observed initial ad-only wait; it does not guarantee that every future session has no server-side ad break. On Twitch CDN playlists, segments explicitly marked by `Amazon` titles or `twitch-stitched-ad`/`stitched-ad-` date ranges become HLS gaps: Media3 does not download/play those marked segments. Sequence numbers, timestamps, and discontinuities are preserved. Playback can wait/freeze through server-side ad breaks when Twitch supplies no live replacement. Unmarked stitched ads and creator-read promotions cannot be reliably recognized, so universal seamless Twitch ad removal is not guaranteed.

## YouTube video quality

Open the settings wheel during YouTube playback and select **Quality**. The menu shows the resolutions available on the TV for that video. **Auto** uses the best compatible format for YouTube uploads and adapts to the stream for YouTube Live. Changing quality keeps the playback position and pause state. A new video starts on Auto.

## Audio languages and captions

New videos always prefer English, even when a manifest marks another language as default. The Audio button lists available languages/tracks. YouTube native resolution retains one format per language/role and fetches only the selected audio source; changing it preserves the playhead and pause state. HLS/DASH use Media3 track selection. CC offers Off and available caption languages, including YouTube caption sidecars. Captions start off; selections survive grant renewal for the current video. A new video returns to English-first audio and captions off. Availability depends on what the source actually provides.

## Web and legacy Flash-hosted video

Send the page first to let yt-dlp's site/generic extractors find its media. If those cannot resolve it, a bounded WebView fallback runs the page's own JavaScript, follows standard iframe embeds and observes HTML media sources and manifest/fetch requests. It can activate ordinary play controls; popup windows and file/content access are blocked. It has no JavaScript-to-native bridge and is destroyed on completion, timeout or cancellation. This is a general detector with no provider-specific HTML parser. YouTube/Twitch remain on their native/yt-dlp paths; the fallback does not execute their advertising web players, including inside iframes. For a player requiring interaction or login, use Browse for video in a native sender, start its video, then select a detected item. Find page videos also reads the current `<video>`/`<audio>` sources. Both senders also inspect media request metadata and bounded playlist samples. Both support direct MP4, WebM, HLS, DASH, and other containers supported by Media3.

A Flash-era site's underlying HTTP FLV/H.264 video can be extracted and sent. SWF applications, arbitrary Flash bytecode, RTMP-only content, legacy codecs absent from the TV, DRM-protected players, and browser-local `blob:`/MediaSource buffers are not native network media. For a blob player, use its detected upstream HLS/DASH URL or original page. There is no screen capture, DRM bypass, paid-content unlock, or guaranteed extraction from every site. Embedded advertisements are not universally identifiable on arbitrary sites.

Detected media sends include the selected URL, original `pageUrl`, MIME type, and applicable browser request headers and resource scopes. They do not copy the full browser cookie store. Browser sessions remain local; desktop remote pages run sandboxed with no Node integration, preload bridge, or receiver token. Android WebView has no JavaScript-to-native bridge and disallows file/content access.

## Local-network protocol

The receiver and sender website listen while the TV service is running, on TCP 8787. DNS-SD service `_switchboard._tcp.` advertises `id` and `protocol=1`. The background receiver needs an active TV network connection.

| Request | Authorization | Body/result |
| --- | --- | --- |
| `GET /`, `/sender.js`, `/sender.css` | None | Bundled web sender assets |
| `GET /v1/info` | None | `{protocol:1,id,name}` |
| `POST /v1/join` | No PIN; existing identity needs its token | `{name,clientId}` → `{protocol:1,id,token,participantId,name}`; `/v1/pair` is a legacy alias |
| `POST /v1/play` | `Authorization: Bearer TOKEN` | `{requestId,url,pageUrl?,direct?,mime?,headers?,scopes?,renewable?,sponsorBlock?}` |
| `GET /v1/renewal?playId=ID` | Original joining session | `{active,renewalId?}` for the original play request ID. Poll about every three seconds while the page remains open. |
| `POST /v1/renewal` | Original joining session | `{playId,renewalId,url,mime?,headers?,scopes?}` or `{playId,renewalId,declined:true}`. The replacement must retain the media origin. A challenge expires within 15 seconds and can be used once. |
| `POST /v1/control` | Bearer | `{requestId,command}`; pause/resume/stop/next, absolute seek with nonnegative `seconds`, or seek-relative with signed `seconds` |
| `GET /v1/queue` | Bearer | `{revision,items,limit}`; TV-owned pending videos |
| `POST /v1/queue` | Bearer | `{requestId,command,...}`; add with `url,title?,sponsorBlock?`; move/remove/play with `id,revision`; move uses `beforeId` (empty means end); clear uses `revision` |
| `GET /v1/session` | Bearer | Bundled `{status,queue,library,people}` for one browser polling request |
| `GET /v1/participants` | Bearer | Participant names/presence and own identity; POST `leave` removes self |
| `GET /v1/playlists`, `/v1/playlists/ID` | Bearer | Named list summaries or one list’s videos |
| `POST /v1/playlists` | Bearer | create/save-queue/add/rename/delete/move/remove/play/append/play-item; mutation and playback use `playlistId,revision` where applicable |
| `GET /v1/status` | Bearer | `{state,error,errorCode,encryption,positionSeconds,title,url,resolver,renewals,…}` with hostname only in `url`; accepted playback requests may subsequently fail |

Set `direct:true`, `renewable:true` and `pageUrl` for sender-assisted playback. Each scope is
`{url,headers,segment?}`. Only an observed segment should carry `segment:true`. The accepted sender headers are `User-Agent`, `Referer`, `Origin` and `Cookie`.
The receiver validates the grant and reads the body in memory. No renewal IDs or grant
fields appear in shared status. Older clients can continue sending a page or a direct link.

Only HTTP(S) source URLs are accepted. Request JSON is capped at 16 KiB. Browser requests are accepted only from the exact receiver origin; foreign/null Origins and cross-site API requests are rejected. Host headers are restricted to IP literals, localhost, or local mDNS names at the receiver port to prevent public-domain DNS rebinding. There is no permissive CORS. Static resources use a restrictive CSP and deny framing; tokens are compared in constant time. Joining is deliberately open to people on the local network while Streaming is open; an existing identity can only be reused with its token. A bounded 64-entry request-ID set prevents duplicate commands within a receiver session. Four workers and socket timeouts bound connection handling. No video titles, URLs, or tokens are logged by application code. The isolated test fixture logs only its synthetic requests  for browser regression tests.

Pairing/control use local HTTP, not TLS: use a trusted LAN, and do not expose the port publicly. Receiver tokens live in memory. The native sender can cache its current token in its private app store, and the web sender uses tab session storage. The TV stores the explicitly shared pending queue, rather than a general viewing history. Detected-media headers exist only for the current request/player; browser cookies are not persisted by the TV. This feature adds Internet/LAN media dependencies to the formerly dependency-free launcher, but the receiver starts in the background and the native player starts when Streaming plays a video.

## Build

Requires JDK 17+, Android SDK 36 and the pinned Gradle wrapper. The new Android sender follows [ANDROID_NAVIGATION.md](ANDROID_NAVIGATION.md).

```sh
bash tests/run-tests.sh
./gradlew :cast-protocol:test :app:testDebugUnitTest :sender-android:testDebugUnitTest :app:assembleDebug :sender-android:assembleDebug :app:lintDebug :sender-android:lintDebug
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

Regression tests exercise real receiver HTTP sockets, named joining, legacy token migration, persistence/revocation, participant limits and canonical sender tags, authorization, rejected origins/URLs/headers, bounded bodies, duplicate commands, sponsor ranges, marked Twitch ad gaps, destination branches/bounds, and the launcher Streaming focus path. Desktop smoke tests exercise actual Electron pairing, original-URL sending, controls/status, DOM/network media detection, scoped-cookie forwarding, and remote-page isolation against a local fixture.

Compilation and fixture tests alone do not establish live service availability. Actual TV audio/video decoder and SponsorBlock checks are documented in [PLAYBACK_VALIDATION.md](PLAYBACK_VALIDATION.md); those observations apply to the tested sources and dates. macOS archives built on Linux are structurally verified; launching them requires macOS. Preserve the physical-TV/ADB instructions in HANDOFF.md when performing device testing.

### Emulator probes

On an isolated API 34+ emulator, build both instrumentation APKs with
`./gradlew :app:assembleDebugAndroidTest :sender-android:assembleDebugAndroidTest -PprobeRunner=ca.jeeth.switchboard.StreamingProbe`, then run `bash tests/run-device-tests.sh`. The script installs only the built apps/test APKs and changes navigation/animation settings on the selected emulator. It must not be run against the owner's physical TV. The receiver probe uses two local origins to test signed extensionless HLS, rotating cookies, a rejected AES key, sender renewal, credential-free redirects, actual frame decoding and a DRM diagnosis. The sender probe exercises a WebView page with a rotating stream URL. The receiver probe also uses synthetic multilingual HLS with English captions, exercises script-generated iframe media detection, repeated HTTP 403 grant renewal with seek/pause/language restoration, and cancellation. It uses a synthetic local MP4 and checks remote-driven overlay expiry, QR placement, playlist drawer continuity/focus/Back, native named-list dialogs and the Home entry, authenticated play/pause/stop, finite CDN range/seek/EOF behavior, native shared-queue order/completion/Next/stop, plus continued receiver availability after leaving Streaming. The sender probe injects actual OS left/right gestures, cancellation, hardware Back, a modal, and IME dismissal. CI runs these with an accelerated Android 15 emulator.

### Web sender regression

Build `./gradlew :cast-protocol:webSenderTestClasspath`, install the existing desktop test dependencies with `cd sender-desktop && npm ci && npx playwright install chromium`, then run `node sender-web/test/browser-smoke.cjs` from the repository root. The test launches the actual Java receiver on an ephemeral loopback port and checks two named participants, renaming/leaving, saved list CRUD/copy/order, sender tags, mobile joining, saved tokens, URL sending, controls, SponsorBlock selection, no repeated send on reload, invalid URL rejection, forgetting/revocation, and narrow-screen layout. Requests must stay on the receiver origin. QR unit tests decode the generated matrix back into the exact address and reject pairing secrets in QR URLs.

### Opt-in real-media tests

`LivePlaybackProbe` is separate from the emulator setup script. It requires `-e allowExternal true` and an explicitly selected public source URL. It does not alter navigation, animation, power or accessibility settings. Build with `-PprobeRunner=ca.jeeth.switchboard.LivePlaybackProbe`, sign the temporary test APK with the installed TV app's matching key, and use `am instrument -w -e allowExternal true -e url URL ca.jeeth.switchboard.test/ca.jeeth.switchboard.LivePlaybackProbe`. `observeMs` sets the playback observation period and `noRebuffer=true` fails on any buffering after playback starts. Playback probes mute their player by default without changing global volume. Use `-e muted false` for an intended audible check and `-e repeat true` to measure a second request in the same session. Optional `sponsorAt`/`sponsorEnd` test the actual TV toggle both off and on. `mode=hls`, `mode=interface`, `mode=queue` and `mode=range` use only local synthetic fixtures. Remove the test package and rebind the existing remote guard after testing; preserve the exact accessibility configuration as described in HANDOFF.md.


The public service probe is optional: `SWITCHBOARD_PUBLIC_MEDIA=true bash tests/run-device-tests.sh` runs YouTube VOD/live and Twitch VOD/live after the synthetic checks. It requires an isolated emulator and rebuilds the opt-in probe. It checks real decoded frames/audio, first-frame time and the native resolver; YouTube VOD also exercises the SponsorBlock toggle. Both setup scripts refuse physical hardware. Service availability, bot challenges and datacenter IP restrictions can fail these checks independently of fixture regressions. Normal CI leaves this option off; the workflow also exposes a `public_media` dispatch input once available from the repository's default branch. Device logs and synthetic UI screenshots are uploaded as `switchboard-device-checks`.

## Home routing

The TCL firmware prioritizes its Google Home activity over third-party Home role holders. Switchboard uses the explicitly enabled remote guard for Home key/window routing. The guard now runs as a foreground service with a silent ongoing notification to reduce background termination. Test screenshot automation uses `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`; default UI automation can disconnect the Home guard. TV installs/tests must preserve and verify the existing service list, global accessibility flag, actual Home behavior and mapped buttons. Google launcher/recovery packages remain enabled.
