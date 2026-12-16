# Streaming distribution notices

Switchboard's streaming builds incorporate youtubedl-android under GPL-3.0.
Distribute these builds with GPL-3.0-or-later licensing and corresponding source;
the full license is in COPYING and this repository contains the application
source. Switchboard Send is GPL-3.0-or-later. Preserve dependency notices and
provide the source version matching each distributed binary.

| Dependency | Version | Source / license |
| --- | --- | --- |
| youtubedl-android library and packaged Python/QuickJS runtime | 0.18.1 | https://github.com/yausername/youtubedl-android — GPL-3.0; runtime component notices retained in the upstream packages |
| yt-dlp | bundled/updatable official stable | https://github.com/yt-dlp/yt-dlp — Unlicense, with bundled component licenses |
| AndroidX Media3 | 1.11.1 | https://github.com/androidx/media — Apache-2.0 |
| OkHttp | 4.12.0 | https://github.com/square/okhttp — Apache-2.0, provided through the Media3 OkHttp adapter |
| ZXing core | 3.5.3 | https://github.com/zxing/zxing — Apache-2.0; QR generation and decoder tests |
| NanoHTTPD | 2.3.1 | https://github.com/NanoHttpd/nanohttpd — BSD-3-Clause |
| Electron / Chromium | 43.0.0 | https://github.com/electron/electron — MIT and bundled Chromium notices; LICENSE.electron.txt and LICENSES.chromium.html ship in desktop packages |
| bonjour-service | 1.3.0 | https://github.com/onlxltd/bonjour-service — MIT; dependency licenses retained in app.asar |
| SponsorBlock API | external service | https://wiki.sponsor.ajay.app/w/API_Docs — community segment data used through its public read API |

Complete direct/transitive desktop versions are pinned in package-lock.json.
Desktop packaging and test tools are development dependencies. Android's org.json
implementation is provided by the OS; the separate org.json artifact and JUnit
are used only for JVM tests. FFmpeg/aria2 Android extensions are not included.
