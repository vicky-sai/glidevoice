<p align="center">
  <img src="docs/icon.png" width="112" alt="GlideVoice icon" />
</p>

<h1 align="center">GlideVoice</h1>

<p align="center">
  An ultra-lightweight, 100% offline Android keyboard with glide typing and Telegram's <strong>TinyASR</strong> on-device speech recognition.
</p>

## Features

- **Gboard-Style Tap & Glide Typing** — Pure `Canvas`-drawn keyboard (zero Compose/AndroidX bloat) with soft Material 3 rounded keys, pill-shaped spacebar & action button, **Catmull-Rom cubic Bézier** swipe trails, a 25k-word **spatial & kinematic** glide decoder (2D Gaussian key clouds, velocity + curvature salience weighting, on-device personalized touch-offset adaptation, and bigram language-model context fusion), prefix suggestions, next-word prediction, custom dictionary via 1-tap strip save, continuous ~500-emoji picker, optional **number row**, start-of-typing Emoji & toast-free Clipboard buttons, Tall default height, and automatic reset to Alphabets on reopen.
- **Offline Voice Dictation (TinyASR)** — Native Rust/JNI bridge to [`dkaraush/tinyasr`](https://github.com/dkaraush/tinyasr) (v10) compiled with **NDK r30 LTS** (`16 KB` page-aligned for Android 15/16/17), Silero VAD, live streaming partial text, animated waveform, punctuation/capitalization, and a full-context `beam=4` second pass for **English** and **Tamil** (`en` / `ta`, long-press Spacebar to toggle).
- **Private & Offline** — Only `RECORD_AUDIO` and `VIBRATE` permissions. **No `INTERNET` permission.** Bundles `en-ru-uk.tzf` (English), `ta-te-kn-ml.tzf` (Tamil), and `silero_vad.onnx` (unloads inactive pack so peak RAM stays ~120 MiB).
- **Latest Dec 2026 Stable Stack** — AGP `9.5.3` (built-in Kotlin), Gradle `9.9.4`, Android 17 (`compileSdk 37` / `targetSdk 37`), Build-Tools `37.0.0`, NDK r30 LTS (`30.0.16248370`).
- **Minimal Setup App** — 1-screen onboarding checklist, live typing/gliding/voice test box, and toggles for glide typing, number row, haptics, auto-cap, spell check, double-space period, keyboard height (**Tall** default), voice language (**English** / **Tamil**), and voice accuracy (`beam=4` vs greedy).

## Project Structure

```text
app/src/main/
├── java/com/glidevoice/keyboard/
│   ├── GlideVoiceIME.kt     # InputMethodService + start-of-typing Emoji/Clipboard + live dictation
│   ├── KeyboardView.kt      # Pure-Canvas QWERTY + cubic Bézier trail + tap coords + accent popups
│   ├── GlideDecoder.kt      # 2D Gaussian + kinematic velocity/curvature + LM fusion decoder
│   ├── NextWordPredictor.kt # Learned personal bigrams + built-in English bigrams
│   ├── CustomDictionary.kt  # On-device saved words (added only via keyboard strip / undo)
│   ├── EmojiPickerView.kt   # Continuous 7-category Unicode emoji picker
│   ├── TinyAsrEngine.kt     # Lazy EN/TA model unpack & swap + AudioRecord + JNI wrapper
│   ├── MainActivity.kt      # Setup checklist, test box, settings, saved-word chips
│   └── Prefs.kt             # SharedPreferences wrapper
├── jni/tinyasr_jni.c        # C JNI bridge with big-core thread pinning
└── assets/en_25k.tsv        # Frequency-ranked English dictionary
native/build_native.sh       # Builds libtinyasr_jni.so (NDK r30 LTS, 16 KB aligned)
scripts/download_models.sh   # Fetches TinyASR EN/TA + Silero VAD models
```

## Build from Source

Prerequisites: JDK 21, Gradle `9.9.4`, Android 17 SDK (`API 37`, Build-Tools `37.0.0`), NDK r30 LTS (`30.0.16248370`), Rust with `aarch64-linux-android` target.

```bash
# 1. Clone TinyASR source (sparse, skips other language packs)
git clone --filter=blob:none --sparse --depth 1 https://github.com/dkaraush/tinyasr.git /home/antigravity/tinyasr-src
git -C /home/antigravity/tinyasr-src sparse-checkout set src include

# 2. Download models (en-ru-uk.tzf.gz + ta-te-kn-ml.tzf.gz + silero_vad.onnx.gz)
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
