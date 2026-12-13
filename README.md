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

## Our stack

Built inside our own agent stack and recommended alongside it:

- [tool-call-compactor](https://github.com/ronisaguey-ux/tool-call-compactor) — one MCP entry point for an agent: grouped tools, budgeted results, a single config line.
- [wake-condom](https://github.com/ronisaguey-ux/wake-condom) — delivers a wake into a pinned agent session, budget-checked and quiet-hours aware.
- [commit-condom](https://github.com/ronisaguey-ux/commit-condom) — the pre-push gate these commits go through: file and line caps, conventional subjects, secret scan.
- [token-condom](https://github.com/ronisaguey-ux/token-condom) — trims tool output (JSON, logs, tables) before it reaches the model.
- [memory-condom](https://github.com/ronisaguey-ux/memory-condom) — append-only agent memory rendered into AGENTS.md, artifacts for the long text.
- [secret-condom](https://github.com/ronisaguey-ux/secret-condom) — keeps credentials out of the tree and out of every diff.
- [free-ai](https://github.com/ronisaguey-ux/free-ai) — the fallback model lane when the paid provider is down or rate-limited.

This project still runs standalone, but outside that stack you re-wire delivery, model fallback and
the commit gate yourself.
