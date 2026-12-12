#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 3 ]; then
  echo "usage: $0 LOCAL_FILE KEY REPLACE(true|false)" >&2
  exit 2
fi
file="$1"; key="$2"; replace="$3"
: "${BUCKET:?BUCKET is required}"

sha="$(sha256sum "$file" | cut -d' ' -f1)"
bytes="$(stat -c%s "$file")"
existing="$(aws s3api head-object --bucket "$BUCKET" --key "$key" --query 'Metadata.sha256' --output text 2>/dev/null || true)"

if [ -n "$existing" ] && [ "$existing" != "None" ]; then
  if [ "$existing" = "$sha" ]; then
    echo "$key: already published with this digest ($sha, $bytes bytes)"
    exit 0
  fi
  if [ "$replace" != "true" ]; then
    echo "::error::$key is already published as $existing, and this build made $sha. Published keys are immutable; dispatch with replace to supersede them."
    exit 1
  fi
fi

aws s3 cp "$file" "s3://$BUCKET/$key" --only-show-errors --no-progress \
  --metadata "sha256=$sha" --content-type application/octet-stream
check="$(aws s3api head-object --bucket "$BUCKET" --key "$key" --query '[ContentLength, Metadata.sha256]' --output text)"
if [ "$check" != "$bytes	$sha" ]; then
  echo "::error::$key reads back as '$check', expected '$bytes $sha'"
  exit 1
fi
echo "$key: published ($sha, $bytes bytes)"
