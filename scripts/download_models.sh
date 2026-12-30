#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ASSETS_DIR="$PROJECT_DIR/app/src/main/assets"
mkdir -p "$ASSETS_DIR"

rm -f "$ASSETS_DIR/en-es-it-pt.tzf.gz"

echo "==> Downloading TinyASR English model pack (en-ru-uk.tzf.gz, ~31.8 MiB)..."
curl -fSL -o "$ASSETS_DIR/en-ru-uk.tzf.gz" \
  "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models/en-ru-uk.tzf.gz"

echo "==> Downloading TinyASR Tamil model pack (ta-te-kn-ml.tzf.gz, ~36.9 MiB)..."
curl -fSL -o "$ASSETS_DIR/ta-te-kn-ml.tzf.gz" \
  "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models/ta-te-kn-ml.tzf.gz"

echo "==> Downloading Silero VAD model (~1.9 MiB)..."
curl -fSL -o "$ASSETS_DIR/silero_vad.onnx.gz" \
  "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models/silero_vad.onnx.gz"

if [ ! -f "$ASSETS_DIR/en_25k.tsv" ]; then
  echo "==> Building 25k English frequency dictionary..."
  TMP_FREQ="$(mktemp)"
  curl -fSL -o "$TMP_FREQ" \
    "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_50k.txt"
  python3 - "$TMP_FREQ" "$ASSETS_DIR/en_25k.tsv" <<'PY'
import pathlib, re, sys
src, dst = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
word_re = re.compile(r"^[a-z]{1,18}$")
words, seen = [], set()
for line in src.read_text(encoding="utf-8").splitlines():
    parts = line.strip().split()
    if len(parts) < 2: continue
    w, c = parts[0].lower(), int(parts[1])
    if not word_re.match(w): continue
    if len(w) == 1 and w not in ("a", "i"): continue
    if w in seen: continue
    seen.add(w)
    words.append(f"{w}\t{c}")
    if len(words) >= 25000: break
dst.write_text("\n".join(words) + "\n", encoding="utf-8")
PY
  rm -f "$TMP_FREQ"
fi

ls -lh "$ASSETS_DIR"
