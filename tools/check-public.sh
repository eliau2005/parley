#!/usr/bin/env bash
# Fails when a file in git looks like it holds a key, a real recording or somebody's personal data. Quick, so it runs on
# every pull request. It knows only patterns: reading the change is still needed.
set -euo pipefail
cd "$(dirname "$0")/.."
bad=0
report() { if [[ -n $2 ]]; then echo "::error::$1"; echo "$2"; bad=1; fi; }
# New files that are not in git yet count too, so it can be run before the first commit.
list() { git ls-files -z --cached --others --exclude-standard "$@"; }
# Prints only file and line: a CI log is public, and must not repeat what was found.
search() { list -- ':!tools/check-public.sh' ':!gradlew*' | xargs -0 grep -nIPo -e "$1" -- 2>/dev/null | { grep -vP "${2:-^$}" || true; } | cut -d: -f1,2 | sort -u; }

report "Keys, recordings, models and builds do not belong in git" \
    "$(list | tr '\0' '\n' | grep -iE '\.(jks|keystore|p12|pem|ogg|opus|wav|mp3|m4a|f32|npz|onnx|apk|aab|db)$|(^|/)(keystore|local)\.properties$|google-services\.json$|client_secret' || true)"
report "A private key or token" \
    "$(search '-----BEGIN [A-Z ]*PRIVATE KEY|AIza[0-9A-Za-z_-]{35}|GOCSPX-[0-9A-Za-z_-]+|ya29\.[0-9A-Za-z_-]+|gh[pousr]_[0-9A-Za-z]{36}|github_pat_\w+')"
report "A home folder" "$(search '/(home|Users)/[a-z]\w+')"
report "An e-mail address (use example.com)" \
    "$(search '\b[\w.+-]+@[\w-]+(\.[\w-]+)*\.(com|net|org|il|io|dev|me)\b' '@([\w-]+\.)*example\.com$|@users\.noreply\.github\.com$')"
# Invented numbers in samples and tests: 052-1234567 and the like, one digit repeated, or mostly zeros.
report "A phone number that does not look invented" \
    "$(search '(?<![\w.])(\+?972[- ]?|0)5\d[- ]?\d{3}[- ]?\d{4}(?!\w)' '(12-?3[- ]?456\d|(\d)([- ]?\2){6}|0000\d\d?\d?)$')"
exit $bad
