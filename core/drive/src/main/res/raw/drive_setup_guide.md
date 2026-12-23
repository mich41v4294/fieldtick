# Set up Google Drive backup

FieldTick backs up to **your own** Google Drive without Google Play services. Because the app is
built by you, Google needs an OAuth client that belongs to you. This takes about 10 minutes, once.

FieldTick only gets the `drive.file` permission: it can see **only the files it created itself**
(the *FieldTick Backups* folder), nothing else in your Drive.

## 1. Create a Google Cloud project

1. Open <https://console.cloud.google.com/> and sign in with the Google account that should hold the backups.
2. Top bar → project picker → **New project**. Name it e.g. `FieldTick`. Create and select it.

## 2. Enable the Google Drive API

1. **APIs & Services → Library**, search for **Google Drive API**, open it, click **Enable**.

## 3. Configure the consent screen ("Google Auth Platform")

1. **APIs & Services → OAuth consent screen** (newer consoles: **Google Auth Platform → Branding**).
2. User type **External**. App name `FieldTick`, your e-mail as support and developer contact.
3. **Data access / Scopes**: add `.../auth/drive.file`, `openid` and `email`.
   These are non-sensitive, so no Google verification is needed.
4. **Audience → Publishing status → Publish app** so the status is **In production**.
   *Important:* in "Testing" status Google expires the sign-in after **7 days** and backups stop.
   You will see an "unverified app" warning when signing in – that is expected for a personal app:
   tap **Advanced → Go to FieldTick (unsafe)**.

## 4. Find the SHA-1 of your signing certificate

The OAuth client is bound to the package name **{{PACKAGE}}** and the SHA-1 fingerprint of the key
that signs the APK you install.

- From the project folder: `./gradlew :app:signingReport` → use the **SHA1** of the variant you
  install (debug builds use `~/.android/debug.keystore`).
- Or with keytool:
  `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android`
  (for a release keystore use its path/alias and your passwords).
- Installed app (adb): `adb shell pm dump {{PACKAGE}} | grep -A2 signatures` shows the cert hash.

## 5. Create the OAuth client

1. **APIs & Services → Credentials → Create credentials → OAuth client ID** (or **Google Auth Platform → Clients → Create client**).
2. Application type **Android**. Package name `{{PACKAGE}}`, SHA-1 from step 4. Create.
3. Open the new client → **Advanced settings** → enable **Custom URI scheme** → Save.
   (Disabled by default since 2023; without it sign-in fails with *invalid_request / custom scheme URIs are not allowed*.)
4. Copy the **Client ID** (looks like `1234567890-abc123.apps.googleusercontent.com`). There is no client secret.

*Alternative if the Android client gives trouble:* an OAuth client of type **iOS** with bundle ID
`{{PACKAGE}}` also works – it allows the custom redirect scheme by default and needs no SHA-1.

## 6. Put the client id into the build

In the project's `local.properties` (not committed to git) add:

```
fieldtick.drive.clientId=1234567890-abc123.apps.googleusercontent.com
```

or build with `./gradlew -PfieldtickDriveClientId=1234567890-abc123.apps.googleusercontent.com :app:assembleDebug`.
Rebuild and install. The redirect URI the app uses is `{{REDIRECT}}`.

## 7. Connect

Settings → Backup → **Connect Google Drive**, pick your account and allow access. A *FieldTick Backups*
folder appears in your Drive after the first backup.

## Troubleshooting

- **Sign-in expires every week** → consent screen still in *Testing*; publish it (step 3.4) and sign in again.
- **"invalid_client" / "unauthorized_client"** → package name or SHA-1 don't match the installed APK, or the id was mistyped.
- **"custom scheme URIs are not allowed"** → step 5.3.
- **"Drive API has not been used / is disabled"** → step 2.
- **No connection** on GrapheneOS → check FieldTick's *Network* permission in app info.
- Revoke access any time at <https://myaccount.google.com/permissions>; backups already in Drive stay.
