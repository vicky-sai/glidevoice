<p align="center">
  <img src="docs/icon.png" width="112" alt="GlideVoice icon" />
</p>

<h1 align="center">GlideVoice</h1>

<p align="center">
  An ultra-lightweight, 100% offline Android keyboard with glide typing and Telegram's <strong>TinyASR</strong> on-device speech recognition.
</p>

## Features

- **Tap & Glide Typing** — Pure `Canvas`-drawn keyboard (zero Compose/AndroidX bloat; ~69 KB DEX code) with glowing Bézier swipe trails, a geometric 25k-word frequency-ranked glide decoder, prefix suggestions, key popups, haptics, long-press digits/punctuation, spacebar cursor scrubbing, double-space period, and swipe-left Backspace word delete.
- **Offline Voice Dictation (TinyASR)** — Native Rust/JNI bridge to [`dkaraush/tinyasr`](https://github.com/dkaraush/tinyasr) (v10) with Silero VAD, live streaming partial text, animated waveform, punctuation/capitalization, and a full-context `beam=4` second pass.
- **Private & Tiny** — Only `RECORD_AUDIO` and `VIBRATE` permissions. **No `INTERNET` permission.** Bundles `en-es-it-pt.tzf` + `silero_vad.onnx` (~35 MB total APK, `arm64-v8a`, 16 KB page-aligned for Android 15/16).
- **Minimal Setup App** — 1-screen onboarding checklist, live typing/gliding/voice test box, and toggles for glide typing, haptics, auto-cap, double-space period, keyboard height, voice language (`en` / `es` / `it` / `pt`), and voice accuracy (`beam=4` vs greedy).

## Project Structure

```text
app/src/main/
├── java/com/glidevoice/keyboard/
│   ├── GlideVoiceIME.kt     # InputMethodService + live dictation bar
│   ├── KeyboardView.kt      # Pure-Canvas QWERTY + glide trail + popups
│   ├── GlideDecoder.kt      # Geometric 25k-word glide & prefix decoder
│   ├── TinyAsrEngine.kt     # Lazy model unpack + AudioRecord + JNI wrapper
│   ├── MainActivity.kt      # Setup checklist, test box, settings
│   └── Prefs.kt             # SharedPreferences wrapper
├── jni/tinyasr_jni.c        # C JNI bridge with big-core thread pinning
└── assets/en_25k.tsv        # Frequency-ranked English dictionary
native/build_native.sh       # Builds libtinyasr_jni.so (16 KB aligned)
scripts/download_models.sh   # Fetches TinyASR + Silero VAD models
```

## Build from Source

Prerequisites: JDK 21, Gradle 8.8+, Android SDK (API 35) + NDK `28.2.13676358`, Rust with `aarch64-linux-android` target.

```bash
# 1. Clone TinyASR source (sparse, skips other language packs)
git clone --filter=blob:none --sparse --depth 1 https://github.com/dkaraush/tinyasr.git /home/antigravity/tinyasr-src
git -C /home/antigravity/tinyasr-src sparse-checkout set src include

# 2. Download models (en-es-it-pt.tzf.gz + silero_vad.onnx.gz)
./scripts/download_models.sh

# 3. Compile TinyASR JNI library for arm64-v8a (16 KB page-aligned)
./native/build_native.sh

# 4. Build signed release APK
gradle assembleRelease --no-daemon
```

Output: `app/build/outputs/apk/release/app-release.apk`

## Credits & License

- Code in this repository is licensed under the **Apache License 2.0**.
- Speech recognition powered by [TinyASR](https://github.com/dkaraush/tinyasr) (Apache-2.0) and Silero VAD (MIT).
- Glide dictionary derived from [FrequencyWords](https://github.com/hermitdave/FrequencyWords).
