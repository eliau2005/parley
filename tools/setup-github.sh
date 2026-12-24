#!/usr/bin/env bash
# Applies the repository's settings and protection. Run it once by hand, after the first push to a PUBLIC repository
# (docs/RELEASING.md). Running it again brings everything back to what is written here.
# Usage: tools/setup-github.sh owner/name
set -euo pipefail
cd "$(dirname "$0")/.."
repo=${1:?owner/name}
[[ $(gh api "repos/$repo" --jq .visibility) == public ]] || { echo "$repo is not public: GitHub Free protects only public repositories." >&2; exit 1; }
put() { gh api --silent -X "$1" "repos/$repo$2" "${@:3}"; }

echo "Merging: squash only, with the pull request's title"
put PATCH "" -F allow_squash_merge=true -F allow_merge_commit=false -F allow_rebase_merge=false \
    -f squash_merge_commit_title=PR_TITLE -f squash_merge_commit_message=BLANK \
    -F delete_branch_on_merge=true -F allow_auto_merge=true -F allow_update_branch=true

echo "Secret scanning, private vulnerability reports, Dependabot"
put PATCH "" --input - <<<'{"security_and_analysis":{"secret_scanning":{"status":"enabled"},"secret_scanning_push_protection":{"status":"enabled"}}}'
put PUT /private-vulnerability-reporting
put PUT /vulnerability-alerts
put PUT /automated-security-fixes

echo "Actions: read-only by default, only actions pinned to a commit, approval for every outside contributor"
put PUT /actions/permissions/workflow -f default_workflow_permissions=read -F can_approve_pull_request_reviews=false
put PUT /actions/permissions --input - <<<'{"enabled":true,"allowed_actions":"selected","sha_pinning_required":true}'
put PUT /actions/permissions/selected-actions --input - <<<'{"github_owned_allowed":true,"verified_allowed":false,"patterns_allowed":["gradle/actions/*"]}'
put PUT /actions/permissions/fork-pr-contributor-approval -f approval_policy=all_external_contributors

echo "Published releases cannot be changed"
put PUT /immutable-releases

echo "The release environment: from main only, after the owner's approval"
me=$(gh api user --jq .id)
put PUT /environments/release --input - <<<"{\"prevent_self_review\":false,\"reviewers\":[{\"type\":\"User\",\"id\":$me}],\"deployment_branch_policy\":{\"protected_branches\":false,\"custom_branch_policies\":true}}"
if ! gh api "repos/$repo/environments/release/deployment-branch-policies" --jq '.branch_policies[].name' | grep -qx main; then
    put POST /environments/release/deployment-branch-policies -f name=main -f type=branch
fi

echo "Pages: published by a workflow, not from a branch"
if gh api --silent "repos/$repo/pages" 2>/dev/null; then put PUT /pages -f build_type=workflow; else put POST /pages -f build_type=workflow; fi

echo "Rulesets"
for file in .github/rulesets/*.json; do
    name=$(jq -r .name "$file")
    id=$(gh api "repos/$repo/rulesets" --jq ".[] | select(.name == \"$name\") | .id")
    if [[ -n $id ]]; then put PUT "/rulesets/$id" --input "$file"; else put POST /rulesets --input "$file"; fi
done
echo "Done. See https://github.com/$repo/settings/rules"
