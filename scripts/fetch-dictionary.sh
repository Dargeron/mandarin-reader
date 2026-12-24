#!/usr/bin/env sh
# Download CC-CEDICT if it is not here yet, then compile the lexicon that the app ships.
set -eu
cd "$(dirname "$0")/.."
source=data/cedict.gz
if [ ! -s "$source" ]; then
  tmp=$(mktemp)
  trap 'rm -f "$tmp"' EXIT HUP INT TERM
  curl -fsSL --retry 3 --max-time 90 \
    'https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz' -o "$tmp"
  gzip -t "$tmp"
  mv "$tmp" "$source"
fi
python3 scripts/build_lexicon.py
