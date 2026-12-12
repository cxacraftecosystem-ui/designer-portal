#!/usr/bin/env bash
set -euo pipefail

missing=()
for p in "$@"; do
  dpkg -s "$p" > /dev/null 2>&1 || missing+=("$p")
done
[ "${#missing[@]}" -gt 0 ] || exit 0

sudo apt-get update -qq
offered=()
for p in "${missing[@]}"; do
  if apt-cache show "$p" 2> /dev/null | grep -q '^Package:'; then
    offered+=("$p")
  else
    echo "$p is not offered by $(. /etc/os-release && echo "$PRETTY_NAME"), so it is skipped"
  fi
done
[ "${#offered[@]}" -gt 0 ] || exit 0
echo "Installing ${offered[*]}"
sudo env DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends "${offered[@]}" > /dev/null
