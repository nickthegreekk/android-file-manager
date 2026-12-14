# Android File Manager

An open-source Android file manager (Kotlin + Jetpack Compose) with audio/video/text/PDF viewing,
in-app APK backup/installer, and **file sync over SMB2/3 and SFTP**.

Status: **1.0.0**. SMB2/3 and SFTP storages (browse, stream, edit, sync); folder-pair sync with
resume, conflict copies and WorkManager scheduling; viewers (video with subtitles and gestures,
audio, photo pager with zoom, text editor, PDF); archives; SAF DocumentsProvider; USB OTG; an
Installed-apps screen with APK / APK+ backups and an in-app installer. See `docs/DECISIONS.md`
for the design record.

## Layout

| Path          | What it is                                                                 |
|---------------|----------------------------------------------------------------------------|
| `app/`        | Android application: Compose UI, SAF backend, Android-only glue            |
| `core/fs/`    | `Fs` abstraction, `FsPath`, `LocalFs` (java.nio). **Plain JVM** module      |
| `core/smb/`   | `SmbFs`, the SMB2/3 backend over smbj. **Plain JVM** module               |
| `core/sync/`  | `SyncPlanner`: pure decision logic, no I/O. **Plain JVM** module           |
| `core/sftp/`  | `SftpFs`, the SFTP backend over sshj. **Plain JVM** module                |

The three `core` modules are JVM, not Android, on purpose: the code that decides *what* to copy is
the part worth testing, and it then runs under plain JUnit without a device or an emulator.

## Build

The SDK lives at `/mnt/SSD1TB/android-sdk` (recorded in `local.properties`).

```sh
./gradlew :app:assembleDebug          # APK at app/build/outputs/apk/debug/
./gradlew :app:assembleRelease        # minified APK; signed with keystore.properties (gitignored)
./gradlew :core:fs:test :core:sync:test :core:sftp:test
```

## Prior art

Independent implementation — no code from another file manager has been copied. Projects whose
existence informed the scope, and exactly what was read from each, are listed in
`docs/PROVENANCE.md`. In short: `Local1stDotApp/XFiles` (GPL-3.0) is offline by design, so it cannot
sync to a server; `SysAdminDoc/FileExplorer` (MIT) has transfers, which are not synchronisation —
it has no index, no change detection, no conflicts and no resume. Neither has the thing this project
is built around.

## Licence

GPL-3.0 (see `LICENSE`). Chosen to sit alongside the ecosystem this app belongs to (Material
Files, Amaze, Flow). Dependencies: Apache-2.0 (smbj, Kotlin, AndroidX), Bouncy Castle (MIT-style),
LGPL-2.1 is *not* pulled in yet — jcifs-ng would be, if an SMB1-only server ever forces it.
