#!/usr/bin/env bash
# Makes site/share-<language>.png for every <article> in share.html. Needs Google Chrome or Chromium.
# Run it again after changing share.html, the headline or the screenshots, and look at the result.
set -euo pipefail
cd "$(dirname "$0")"
chrome=$(command -v google-chrome chromium chromium-browser | head -1)
profile=$(mktemp -d)
trap 'rm -rf "$profile"' EXIT
for lang in $(sed -n 's/^<article id="\([^"]*\)".*/\1/p' share.html); do
    image=../../site/share-$lang.png
    "$chrome" --headless=new --user-data-dir="$profile" --no-first-run --hide-scrollbars --force-device-scale-factor=1 \
        --window-size=1200,630 --virtual-time-budget=2000 --screenshot="$PWD/$image" "file://$PWD/share.html#$lang" 2>/dev/null
    # WhatsApp leaves out pictures that are much larger.
    size=$(stat -c %s "$image")
    echo "$image: $size bytes"
    ((size < 300000)) || { echo "Too large to share" >&2; exit 1; }
done
