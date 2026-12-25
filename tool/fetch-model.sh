#!/usr/bin/env bash
# Downloads the voice-separation model (UVR MDX-Net Voc_FT, ~64 MB) into the app assets.
# The file is not committed to git because of its size.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR-MDX-NET-Voc_FT.onnx"
OUT="app/src/main/assets/voc_ft.onnx"
mkdir -p "$(dirname "$OUT")"
curl -L --fail -o "$OUT" "$URL"
ls -la "$OUT"
