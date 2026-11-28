`tone.m4a` is a generated 440 Hz sine, not a recorded voice or third-party media.
It exercises MP4 priming/padding metadata while checking that encoded audio bytes
and chunk offsets are untouched.

Regenerate with FFmpeg:

```sh
ffmpeg -f lavfi -i 'sine=frequency=440:sample_rate=16000:duration=0.25' \
  -c:a aac -b:a 24000 -movflags +faststart -y tone.m4a
```
