#!/usr/bin/env bash
set -euo pipefail

libs="${1:-app/libs}"

SHERPA_TAG="v2.0.4"
SHERPA_AAR="sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
SHERPA_AAR_SHA256="0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"
SHERPA_AAR_BYTES="42076452"
SHERPA_AAR_ASSET_ID="855242108"

"$(dirname "$0")/fetch_release_asset.sh" k2-fsa/sherpa-onnx "$SHERPA_TAG" "$SHERPA_AAR" "${libs}/${SHERPA_AAR}" \
  "$SHERPA_AAR_SHA256" "$SHERPA_AAR_BYTES" "$SHERPA_AAR_ASSET_ID" >&2
echo "${libs}/${SHERPA_AAR}"
