#!/usr/bin/env bash
set -uo pipefail
dir="${1:?}"
report="${2:?}"
shift 2
analyzer="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/cmdline-tools/latest/bin/apkanalyzer"
{
  for variant in "$@"; do
    apk="$dir/app-$variant.apk"
    echo "=== $variant"
    echo "apk_bytes $(stat -c%s "$apk")"
    "$analyzer" apk file-size "$apk" | sed 's/^/file_size /' || true
    "$analyzer" apk download-size "$apk" | sed 's/^/download_size /' || true
    unzip -lv "$apk" | awk 'NR>3 && $1 ~ /^[0-9]+$/ {split($8,p,"/"); top=p[1]; if (top=="lib") top="lib/" p[2]; raw[top]+=$1; comp[top]+=$3} END {for (k in raw) printf "part %s raw=%d compressed=%d\n", k, raw[k], comp[k]}' | sort
    unzip -lv "$apk" | awk 'NR>3 && $8 ~ /^classes[0-9]*\.dex$/ {printf "dex %s raw=%d compressed=%d\n", $8, $1, $3}'
    unzip -lv "$apk" | awk 'NR>3 && $8 ~ /^lib\/arm64-v8a\// {printf "so %s raw=%d compressed=%d\n", $8, $1, $3}' | sort -t= -k2 -n -r | head -20
    unzip -l "$apk" | grep -E "dexopt/baseline\.prof|baseline\.profm" | sed 's/^/baseline /' || echo "baseline none"
    "$analyzer" dex references "$apk" | sed 's/^/dex_refs /' || true
    "$analyzer" dex packages --defined-only "$apk" > "$dir/packages-$variant.txt" 2>/dev/null || true
    awk '$1=="M" {m++} $1=="C" {c++} END {printf "defined_methods %d defined_classes %d\n", m, c}' "$dir/packages-$variant.txt" || true
    for prefix in androidx.compose com.google.mlkit com.k2fsa ai.onnxruntime com.google.ai.edge.litertlm androidx.media3 androidx.camera okhttp3 retrofit2 kotlinx.serialization kotlin com.google.android.gms com.google.zxing coil3 net.openid com.designprototype com.fieldrepository com.offlinetracer; do
      awk -v p="$prefix" '$1=="M" && index($6, p)==1 {m++} END {printf "methods_by_prefix %s %d\n", p, m}' "$dir/packages-$variant.txt" 2>/dev/null || true
    done
    "$analyzer" manifest print "$apk" 2>/dev/null | grep -E "profileinstaller|ProfileInstall|InitializationProvider|<provider|startup" | sed 's/^/manifest /' | head -20
  done
  echo "=== shipped-ABI size estimate: APK bytes minus x86 and x86_64 native libraries"
  for variant in "$@"; do
    apk="$dir/app-$variant.apk"
    x86=$(unzip -lv "$apk" | awk 'NR>3 && ($8 ~ /^lib\/x86\// || $8 ~ /^lib\/x86_64\//) {s+=$3} END {print s+0}')
    echo "shipped_abi_estimate $variant $(( $(stat -c%s "$apk") - x86 ))"
  done
} > "$report" 2>&1
cat "$report"
