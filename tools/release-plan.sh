#!/usr/bin/env bash
# Decides the next version from the commits on main since the last release tag, and writes its notes.
# Usage: release-plan.sh auto|major NOTES_FILE     Prints the version, or nothing when there is nothing to release.
#
# Every commit on main is one squashed pull request whose title is "feat: …", "fix: …", "perf: …" or a kind that users do
# not notice (docs, ci, build, test, refactor, chore). A feature raises the minor number, a fix the patch number. The
# major number changes only when the owner asks for it: nothing in a commit message can cause 1.0.0.
set -euo pipefail
cd "$(dirname "$0")/.."
bump=$1 notes=$2

last=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' 2>/dev/null || true)
titles=$(git log --no-merges --format=%s ${last:+"$last"..HEAD})
of_kind() { grep -E "^($1)(\([^)]*\))?!?: " <<<"$titles" || true; }
features=$(of_kind feat) fixes=$(of_kind 'fix|perf')

IFS=. read -r major minor patch <<<"${last#v}"
if [[ $bump == major ]]; then version=$((${major:-0} + 1)).0.0
elif [[ -z $last ]]; then version=0.1.0
elif [[ -n $features ]]; then version=$major.$((minor + 1)).0
elif [[ -n $fixes ]]; then version=$major.$minor.$((patch + 1))
else echo "Nothing users would notice has changed since $last." >&2; exit 0
fi

# "feat(library): search by date (#12)" -> "- Search by date"
section() {
    [[ -z $2 ]] && return
    printf '### %s\n' "$1"
    sed -E 's/^[a-z]+(\([^)]*\))?!?: +//; s/ \(#[0-9]+\)$//; s/^(.)/- \U\1/' <<<"$2"
    echo
}
{
    if [[ -z $last ]]; then echo "The first public release."; echo; fi
    if [[ -n $last ]]; then section New "$features"; section Fixed "$fixes"; fi
} >"$notes"
echo "$version"
