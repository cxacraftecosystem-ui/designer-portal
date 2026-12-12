#!/usr/bin/env bash
set -euo pipefail

libs="${1:-app/libs}"
assets="${2:-app/src/androidTest/assets/trace-models}"

ORT_AAR="onnxruntime-android-reduced-1.32.0-build-2"
ORT_AAR_SHA256="62ab834f9ab7c31715261bb96e5e193f974d1097083d81246996696ab095fd03"
ORT_AAR_BYTES="14974950"
TEED_ID="teed-biped-5-opset17"
TEED_FILE="model.fp32.onnx"
TEED_SHA256="040cd759d5a59d4718fd69a07bf555c6341e4a54ef39f449847d1526553777be"
TEED_BYTES="254585"

if [ -z "${AWS_ACCESS_KEY_ID:-}" ] || [ -z "${AWS_SECRET_ACCESS_KEY:-}" ] || [ -z "${BUCKET:-}" ]; then
  echo "::error::MODEL_ARTIFACTS_READ_AWS_ACCESS_KEY_ID, MODEL_ARTIFACTS_READ_AWS_SECRET_ACCESS_KEY or the MODEL_ARTIFACTS_BUCKET variable is not set, so the reduced ONNX Runtime AAR cannot be fetched"
  exit 1
fi

verified() {
  [ -f "$1" ] && [ "$(stat -c%s "$1")" = "$3" ] && echo "$2  $1" | sha256sum -c --quiet - 2>/dev/null
}

fetch() {
  local key="$1" out="$2" sha="$3" bytes="$4"
  mkdir -p "$(dirname "$out")"
  if verified "$out" "$sha" "$bytes"; then
    echo "$out: already present and verified"
    return 0
  fi
  rm -f "$out"
  aws s3 cp "s3://${BUCKET}/${key}" "$out" --only-show-errors --no-progress
  if ! verified "$out" "$sha" "$bytes"; then
    echo "::error::$key did not match its pinned size $bytes and SHA-256 $sha"
    rm -f "$out"
    exit 1
  fi
  echo "$out: fetched from model-artifacts and verified"
}

fetch "model-artifacts/${ORT_AAR}/${ORT_AAR}.aar" "${libs}/${ORT_AAR}.aar" "$ORT_AAR_SHA256" "$ORT_AAR_BYTES"
fetch "model-artifacts/${TEED_ID}/${TEED_FILE}" "${assets}/${TEED_ID}/${TEED_FILE}" "$TEED_SHA256" "$TEED_BYTES"
