#!/usr/bin/env bash
# Downloads what "Only my voice" needs, both checked against a pinned SHA-256:
# - sherpa-onnx 2.0.4 for Android (k2-fsa, Apache 2.0) into app/libs: computes the voice print.
# - 3D-Speaker CAM++ speaker model (zh/en, Alibaba DAMO, Apache 2.0, ~28 MB) into the assets.
# Run once before building; the CI build runs it too. Everything runs on the phone, offline.
set -euo pipefail
cd "$(dirname "$0")/.."
VER=2.0.4
AAR=sherpa-onnx-static-link-onnxruntime-$VER.aar
AAR_SHA=0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087
MODEL=3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx
MODEL_SHA=53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b
fetch() { # url dest sha
  if [ -f "$2" ] && echo "$3  $2" | sha256sum -c - >/dev/null 2>&1; then echo "Already there: $2"; return; fi
  mkdir -p "$(dirname "$2")"
  curl -fSL --retry 3 -o "$2.part" "$1"
  echo "$3  $2.part" | sha256sum -c -
  mv "$2.part" "$2"
}
fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VER/$AAR" "app/libs/$AAR" "$AAR_SHA"
fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/$MODEL" \
  app/src/main/assets/voiceid.onnx "$MODEL_SHA"
echo "Voice print ready"
