Synthetic HLS fixture; no external media or accounts.

Video reuses controls-fixture.mp4 (320x180 test pattern). Audio is generated sine
waves at 440 Hz (English) and 880 Hz (Spanish), 48 kHz AAC at 24 kbit/s.
The master intentionally marks Spanish DEFAULT=YES to test English preference.
Captions cover the 90-second timeline; the MPEGTS map matches FFmpeg's 1.4s start.

Generation (from repository root, FFmpeg):
  ffmpeg -stream_loop 2 -i app/src/androidTest/assets/controls-fixture.mp4 -t 90 -map 0:v:0 -c:v copy -an -hls_time 3 -hls_playlist_type vod -hls_segment_filename app/src/androidTest/assets/hls/video/%03d.ts app/src/androidTest/assets/hls/video/index.m3u8
  ffmpeg -f lavfi -i sine=frequency=440:sample_rate=48000 -t 90 -c:a aac -b:a 24k -hls_time 3 -hls_playlist_type vod -hls_segment_filename app/src/androidTest/assets/hls/en/%03d.ts app/src/androidTest/assets/hls/en/index.m3u8
  ffmpeg -f lavfi -i sine=frequency=880:sample_rate=48000 -t 90 -c:a aac -b:a 24k -hls_time 3 -hls_playlist_type vod -hls_segment_filename app/src/androidTest/assets/hls/es/%03d.ts app/src/androidTest/assets/hls/es/index.m3u8
