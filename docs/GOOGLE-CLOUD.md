# Google Cloud and Drive

Checked against Google's pages in December 2026. Where Google does not say something, this page says so.

## What exists now
Parley has a Google Cloud project of its own: the Drive API is on, the audience is External, in **Testing** with the owner
as the only test user, and there is one OAuth client of type Android, for package `app.parley` and the SHA-1 of the release
certificate. The app asks for one scope, `drive.file`.

## Is any of this secret?
No. An Android client has no secret, and Parley contains no client id, key or token at all.

| | Secret? | Why |
|---|---|---|
| Project and client id | No | They name the app; they open nothing. |
| Package name, SHA-1 (and SHA-256) of the certificate | No | Anyone can read them from the APK. |
| **`parley-release.jks` and its passwords** | **Yes** | Whoever has them can publish an app that phones accept as an update of Parley, and that Google takes for Parley. |
| The access token on a user's phone | Yes | It opens that user's Parley files for about an hour. It is never logged. |

**What really protects it:** Google Play services looks at which app is asking, by package name and signing certificate, and
matches them to the [Android client](https://developer.android.com/identity/authorization). Then the user must choose an
account and agree. So another app cannot ask as Parley without the signing key. On a phone that its owner has modified this
check can be fooled, but only there, and only for an account whose owner agrees: it does not open anyone else's files.

The F-Droid build asks through Android's account manager instead of Google's library. The answer comes from the same Google Play
services, by the same package name and certificate, so it uses the same client: [F-Droid](F-DROID.md).

**`drive.file`** covers only files the app made or the user opened with it; Google lists it as
[non-sensitive](https://developers.google.com/workspace/drive/api/guides/api-specific-auth). Even a stolen token cannot read
the rest of a Drive.

## Do not change the project later
Which files `drive.file` shows depends on the app that made them, and Google identifies that app by its Cloud project (its
Picker asks for the [project number as the app id](https://developers.google.com/workspace/drive/picker/guides/web-picker)).
Google does not state the consequence outright, so treat it as a rule of caution: after moving to another project, Parley
would not see earlier backups. The files would stay in the user's Drive, but calls would count as not backed up and be
uploaded again, and calls whose audio is only in Drive would not play. A new client **in the same project**, for example for
another signing key, does not have this problem.

## Opening it to everyone
While the status is Testing, only listed test users can sign in, at most 100, they see a warning, and access
[ends after seven days](https://support.google.com/cloud/answer/15549945), so backup would stop every week. In production any
Google account can sign in, and Google describes that expiry only for Testing.

Because `drive.file` is non-sensitive, verification of the app is
[not mandatory](https://support.google.com/cloud/answer/13463073), and the
[100-user cap](https://support.google.com/cloud/answer/15549945) for unverified apps, which concerns sensitive and restricted
scopes, does not apply.

In the [Google Cloud console](https://console.cloud.google.com/auth/overview), with Parley's project selected, in this order:

1. **Put the site online.** The repository is public, Settings > Pages has GitHub Actions as its source, and the Pages
   workflow has run. <https://eliau2005.github.io/parley/> and <https://eliau2005.github.io/parley/privacy/> open in a
   private window.
2. **Prove ownership** in [Search Console](https://search.google.com/search-console), with a Google account that is an owner
   of the project: add <https://eliau2005.github.io/parley/> as a URL prefix and use the HTML tag. *Open point:* the
   authorized domain below is `eliau2005.github.io`, and Google's pages do not say whether proving a path under it is enough.
   If it is refused, the whole of `https://eliau2005.github.io/` has to be proven, which needs a site at that address.
3. **Google Auth Platform > Branding:** app name Parley, a support e-mail address (users see it), homepage and privacy policy
   as above, authorized domain `eliau2005.github.io`, developer contact. **No logo:** adding one
   [requires verification](https://support.google.com/cloud/answer/15549049). Homepage and privacy policy are listed there as
   required for external apps in production.
4. **Audience > Publish app**, and confirm. The status becomes In production.
5. **Test with a second Google account** that was never a test user: connect, back up one call, play it from Drive. Check
   after more than seven days that backup still works. The owner should disconnect and connect once too, since access given
   during Testing may still end.
6. **Optional: brand verification.** It is needed only to
   [show the app's name and logo](https://support.google.com/cloud/answer/13463073) on Google's consent screen; until then
   people see the domain instead. Google says it usually takes
   [minutes, or two to three working days](https://developers.google.com/identity/protocols/oauth2/production-readiness/brand-verification).

Google also asks to keep [testing and production in separate projects](https://developers.google.com/identity/protocols/oauth2/production-readiness/policy-compliance).
So never add clients for debug builds to this project; make another one for that.

## Quotas and abuse
Drive allows [1,000,000 units a minute per project and 325,000 per user](https://developers.google.com/workspace/drive/api/guides/limits);
reading costs 5, an edit 50, a list 100, a download 200. A backup uses a few hundred units per call, so thousands of users
fit. Uploads count against each user's own storage and 750 GB a day.

Nobody can run up a bill: the standard tier is free and is slowed down when exceeded. From April 2027 Google charges only
projects that joined its Scaled Tier. **Do not join it and do not attach a billing account.** If somebody does misuse the
quota, the console shows it under APIs & Services > Drive API, and Parley's users would at worst see backups wait.

## For a fork
A build signed with another key is another app to Google, and signing in to Drive fails in it. That is intended: a fork must
not act in Parley's name. Everything except Drive works. To have Drive too:

1. Choose your own package name (`applicationId`), and your own name for the app.
2. Make a Google Cloud project, turn on the Google Drive API, and set up Branding and Audience. Testing is enough for
   yourself.
3. Clients > Create client > Android, with your package name and the SHA-1 of your key (`keytool -list -v -keystore …`).
   Nothing has to be put in the code.
4. Point the updates at your own repository (`UpdateModule`), or people will be offered releases they cannot install.
