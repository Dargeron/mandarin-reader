#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")/.."
target=app/src/main/assets/cedict.data
if [ -s "$target" ]; then exit 0; fi
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT HUP INT TERM
curl -fsSL --retry 3 --max-time 90 \
  'https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz' -o "$tmp"
gzip -t "$tmp"
mv "$tmp" "$target"
