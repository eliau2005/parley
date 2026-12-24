# Releasing

## How it works
- `main` takes only squashed pull requests, and the title of each becomes its commit: `feat: …`, `fix: …`.
- **The version is the newest tag.** The Release workflow counts it from the commits since then: a feature raises the minor
  number, otherwise a fix raises the patch number. Nothing is typed and nothing is committed. `1.0.0` comes only when the
  owner starts the workflow with `major`; no commit can cause it.
- `versionCode` = major × 1,000,000 + minor × 1,000 + patch: 0.1.0 is 1000. The app compares only this number.
- A local build has the version of the newest tag it knows, and 0.1.0 without any.
- One run builds once, without the signing key; waits for approval; signs, checks the certificate, version and processor
  type; and publishes the APK with its SHA-256, a proof of origin and the notes. Installed apps find it within a day.

*Why not release-please:* it needs a pull request per release, and one made with the built-in token starts no checks, so with
a protected `main` it could be merged only with an extra personal token. Tags alone do the same with less.

## What runs, and when
| | When | Time (estimate, 4-core GitHub runner) |
|---|---|---|
| CI, documents only | Every push to a pull request | 1 minute |
| CI, code without screens (`speech`, `cloud`, `core/data`, `update`) | " | 8–11 minutes |
| CI, `app`, `core/domain` or the build itself: also renders every screen | " | 12–17 minutes |
| PR title | When opened, pushed or renamed | seconds |
| Cache | On `main`, only when dependencies or build files changed | 10–14 minutes |
| Release | Every push to `main`; builds only for a feature or a fix | Seconds, or 8–12 minutes plus approval |

Nothing is tested again on `main`: a pull request must be up to date before merging, so the files are the same. Standard
runners are free for public repositories.

## First publication
Do these in order, once.

1. **Licence:** Apache-2.0, in `LICENSE`. It is in place.
2. **Hide your e-mail address.** It is part of every commit for good:
```bash
cd ~/GitHub/parley
git config user.name eliau2005
git config user.email "$(gh api user --jq .id)+eliau2005@users.noreply.github.com"
```
   Also turn on *Keep my email addresses private* and *Block command line pushes that expose my email* at
   <https://github.com/settings/emails>.
3. **Look at what will be public**, then make the first commit:
```bash
tools/check-public.sh && git add -A && git status --short
git diff --cached --name-only | grep -E 'jks|keystore\.properties' && echo "STOP: a key is included"
git commit -m "feat: first public version"
```
4. **Create the repository** and send it. This is the moment it becomes public:
```bash
gh repo create eliau2005/parley --public --source . --remote origin --push \
  --description "Read, search and keep your recorded calls. Transcribed on the phone."
```
5. **Settings and protection:** `tools/setup-github.sh eliau2005/parley`. Then run the Pages workflow again if its first run
   failed because Pages was not on yet: `gh workflow run pages.yml`.
6. **The signing key**, only into the `release` environment. The values go straight from the files to GitHub and are not
   shown:
```bash
base64 -w0 parley-release.jks | gh secret set KEYSTORE_BASE64 --env release
value() { sed -n "s/^$1=//p" keystore.properties | tr -d '\r\n'; }
value storePassword | gh secret set KEYSTORE_PASSWORD --env release
value keyAlias      | gh secret set KEY_ALIAS --env release
value keyPassword   | gh secret set KEY_PASSWORD --env release
gh secret list --env release     # names only
```
   If a password contains a backslash, use `gh secret set NAME --env release` and type it instead.
   **Keep a copy of `parley-release.jks` and its passwords outside this computer and GitHub.** GitHub never gives secrets
   back, and without the key no installed Parley can be updated again.
7. **Try the protection:** open a small pull request, for example in the README. CI should take about a minute and *Squash
   and merge* become available without an approval. `git push origin main` with a commit should be refused.
8. **Release 0.1.0** as below. Install it by hand over the present app, which it replaces with all data kept.
9. **Drive for everyone:** [the steps in Google Cloud](GOOGLE-CLOUD.md#opening-it-to-everyone). The site
    <https://eliau2005.github.io/parley/> and the policy <https://eliau2005.github.io/parley/privacy/> come first.

## Every later release
1. Merge a pull request. A `feat`, `fix` or `perf` title starts the release by itself; other kinds release nothing.
   A deliberate 1.0.0, 2.0.0… is started by hand: `gh workflow run release.yml -f bump=major`.
2. When it waits, open the run: its summary shows the version and the notes. If they are right, *Review deployments* >
   approve. If not, reject; nothing was published, and a corrected title in a new pull request changes the next notes.
3. Install it on your own phone from Settings > Updates.

**If publishing fails** after signing, delete the draft on the releases page and use *Re-run failed jobs*.

**To withdraw a release,** delete it on the releases page, but keep its tag. Phones that have not installed it drop it at their
next check, at most a day later and again just before installing. Phones that have it cannot go back: publish a fix. A
published version is never replaced, and its number is never used again.

## Protection of `main` and tags
`.github/rulesets/*.json`, applied by `tools/setup-github.sh`:
- `main`: a pull request, with `CI` and `PR title` passed and up to date, squashed, linear, open conversations resolved. No
  force push, no deletion. No approval is required, because you cannot approve your own. Nobody may bypass it, you
  included; in an emergency, switch the ruleset off in Settings > Rules, which is deliberate and is recorded.
- `v*` tags can be made (the workflow does) but not moved or deleted, and published releases are immutable.

Rulesets, required approval of the `release` environment and build attestations need a **public** repository on the free plan.
In a private one, rulesets and environments' secrets need Pro, and the approval and attestations need Enterprise. Secret
scanning and push protection are free for public repositories.

## Licence
Parley is under Apache-2.0: anyone may use and change it, with credit. sherpa-onnx and CAM++ (Apache-2.0) need their licence
and notices kept, and the speech model (CC BY 4.0) needs visible credit with a link to its licence. `THIRD_PARTY_NOTICES.md`
and the About screen do that. The licence of the code does not cover the models.
