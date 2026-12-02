# Private Diary

Offline-only encrypted diary for Android. One screen, one file, no network.

- No `INTERNET` permission in the manifest — the app cannot reach the network.
- Content lives only in `getFilesDir()/diary.enc`; `allowBackup="false"` and
  `fullBackupContent="false"`, plus `data_extraction_rules.xml` that excludes
  everything from cloud backup and device transfer.
- `FLAG_SECURE` on the window: no screenshots, no recents preview.
- Key = Argon2id(passphrase, 16-byte salt, t=3, m=64 MiB, p=2, 32 bytes).
  Never Android Keystore: the ciphertext is portable.
- File format: `PDIARY1` | salt(16) | iv(12) | AES-256-GCM ciphertext.
- Fail closed: a decryption failure shows "could not open diary" with the file
  size and a *copy encrypted file* button; a save failure retries once and then
  shows "SAVE FAILED - do not close". `onCreate` is wrapped so a startup failure
  renders a full-screen error instead of crashing.

## Build

```
export JAVA_HOME=~/.local/opt/jdk17
export ANDROID_HOME=~/.local/opt/android-sdk
~/.local/opt/gradle-8.7/bin/gradle assembleRelease
# app/build/outputs/apk/release/app-release.apk
```
