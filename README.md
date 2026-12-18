# Android File Manager

A personal, open-source Android file manager (Kotlin + Jetpack Compose, Material 3 Expressive,
GPL-3.0): local and remote storage in one tabbed browser, media viewers and editors, and
folder-pair synchronisation over **SMB2/3 and SFTP** with scheduling and conflict policies.

**Status: 1.0.25** (versionCode 27). No ads, no analytics, no cloud, no root.
`docs/DECISIONS.md` is the design record; `docs/SCOPE.md` says what v1 deliberately leaves out.

## Features

### Browsing
- **Storages**: Internal storage, App files, removable volumes (USB OTG / SD card), and any number
  of SMB2/3 shares and SFTP servers. Server passwords live in `EncryptedSharedPreferences` (Android
  Keystore); SFTP host keys are pinned trust-on-first-use and a changed key raises a warning panel.
  Adding an SMB server, **Find shares** asks the server for its share list (SRVSVC NetShareEnum
  over the IPC$ pipe) and lets you pick one instead of typing the share name. SFTP servers can
  authenticate with a password or an **ed25519 key**: generate a key in the app (public line
  shown, with Copy) or paste an imported OpenSSH private key; the key lives in
  `EncryptedSharedPreferences` and is included in the encrypted backup.
- **Tabs**: the strip always starts with a pinned **Main** chip (the Home screen: storages, media,
  bookmarks, sync pairs, search, trash, settings). One tab per storage/folder; long-press a chip to
  name it, ✕ closes, + opens a tab picker. Tabs, the active tab and the clipboard are restored after
  the app is killed.
- **Browser**: four view modes — **List** (compact single-line rows), **Detail list** (default: icon, name,
  size and date), **Three icons** and **Four icons** grids — picked from the **View** button; sort,
  breadcrumbs, hidden-files toggle, search (local and remote). The top bar ends (from the right)
  with the three-dot menu, **Refresh**, then View. The floating folder button opens the Create
  menu: **New folder** and **New text file** (a `.txt` created empty and opened in the editor).
  Hold an icon to start multi-selection, hold a name for the entry menu.
  Actions: copy, cut (move), paste, rename, delete, share, Open with,
  **Compress (zip)** (hold a name, or select several items and pick a name → a `<name>.zip` in the
  same folder, never overwriting), **Extract here** on archives (hold a zip/tar/gz name), Properties
  (with streaming **SHA-256 / MD5** checksums for files), Bookmark, Add to home screen (pinned
  launcher shortcut, with incoming share/VIEW).
  - Paste asks when a name already exists: **Keep both** (number the new copy), **Replace existing**
    or **Skip existing**.
  - Deletes on local storage go to an app-managed **Trash** (restore or delete forever); remote
    storages delete permanently with explicit wording.
- **Archives**: browse and extract zip, tar, tar.gz/tgz, plain .gz (commons-compress), streamed over
  any storage, with zip-slip protection. RAR/7z are out of scope.
- **SAF**: `RemoteDocumentsProvider` exposes the configured storages, app files, shared storage and
  removable volumes as read-only document roots for other apps' pickers.
- **Apps**: Installed-apps screen with APK / APK + split backup and an in-app installer. A dot
  before an app's name shows its backup state: **gray** = the installed version is backed up,
  **red** = a newer version was installed after the backup, **no dot** = no backup (legend on
  screen).
- **Transfers**: a foreground service mirrors copy/move progress into a notification with a Cancel
  action; the in-app progress banner shows the file name, bytes and the current speed (MB/s) on its
  own line, and can be hidden or cancelled.

### Vault & encrypted backup
- **Vault** (`Internal storage/Vault`): an encrypted folder on the phone. Create it with a password
  (at least 6 characters, one capital letter; **no password recovery**; a warning appears if the
  password starts or ends with a space) and optionally fingerprint unlock (Android Keystore;
  re-enable after fingerprints change). Files and folders are stored as encrypted blobs
  (AES-256-GCM, PBKDF2-HMAC-SHA256 key); the encrypted index holds the real names and a separate
  encrypted thumbnail cache sits in `.vault/thumbs`.
  - **Adding files**: in the vault the floating folder button opens a menu — **New folder**,
    **New text file** and **Add items**. Add items picks a storage (internal, app files, removable
    volume, SMB or SFTP); browse the folders and **single-tap a file to add it** (long-press →
    Select → **Add to vault** for several). After the copy it asks *Copied to the vault. Remove the
    original (unencrypted) file?* Yes/No.
  - **Move to vault**: the entry (long-press) menu on every other storage has **Move to vault** —
    copies the item in encrypted and removes the original (unlocks the vault first if locked).
  - **Move out of vault**: the vault entry menu has **Move out of vault** — choose a storage and a
    destination folder; it decrypts a copy there and then asks *Remove the encrypted copy?*
    (Yes moves the vault item to the vault trash).
  - The vault has its own **Vault trash** (restore, delete forever, empty — all with
    confirmations) — separate from the normal Trash. Search never enters the vault.
  - Leaving the vault, switching tabs, backgrounding the app, or **3 minutes without a touch**
    locks it; a locked vault asks for the password/fingerprint first. Settings → Security has
    separate **Change vault password**, **Vault trash** and **Vault settings** (fingerprint,
    lock now) screens, each able to unlock in place.
- **Encrypted backup** (Settings → Security → **Backup & restore**): exports a password-protected
  file via the SAF picker containing settings, servers and their passwords, SFTP keys, sync pairs,
  bookmarks and SSH host-key pins (AES-256-GCM, PBKDF2 600 000 iterations). Restore merges by id;
  the vault and Trash are not included.

### Sync (the point of the app)
- A **pair** is one local folder ⇄ one folder on a server. The local folder can be inside the app's
  private files folder or **any folder on phone storage** (Download, DCIM, Documents, … — needs
  All files access). Direction: upload, download or two-way; deletes propagate only when asked.
- Paths are chosen with a **folder picker** (browse the share or the app's local folders, create a
  new folder on the way) — no typing paths.
- **Schedule**: off (manual) or a slider from every 15 minutes to every day, run by WorkManager;
  Wi-Fi-only by default (Settings → Sync only on Wi-Fi).
- **Conflict policy** per pair, for a file changed on both sides:
  - **Newer wins** — the side with the newer mtime is copied over the other; a tie within the 2 s
    slack keeps both;
  - **Keep both** — the server's copy is renamed to `<name> (conflict <time>)` and both sides end up
    with both files;
  - **Ask me** — nothing is changed; the file is listed under "Waiting for your decision" on the pair
    screen (and counted on Home) with its **local and server size + modified time** and
    **Keep local / Keep remote / Keep both** buttons. A scheduled run that leaves files waiting
    posts a notification; it clears once the pair has no pending conflicts.
- **Engine**: change detection is (size, mtime) per side against a SQLite index; writes go to
  `name.part` and are renamed into place; an interrupted transfer resumes from the leftover `.part`
  plus a sidecar that pins the source version; an unreadable listing aborts the run rather than
  treating files as deleted. Manual and scheduled runs share a per-pair lock.

### Viewers, editors, printing
- **Photos**: full-screen viewer with swipe paging, pinch/double-tap zoom and pan, EXIF rotation,
  downsampling for large files. The top bar holds the name, **(i) Picture info** (EXIF: dimensions,
  date taken, camera, exposure, aperture, ISO, focal length, flash, GPS location — works for
  SMB/SFTP photos too) and a **⋮ menu** with **Slideshow** (flat 3 seconds per photo, loops, keeps
  the screen on, Stop slideshow), **Share**, **Print** and **Delete** (local files go to Trash;
  the viewer then moves to the next photo). Opened from the Photos screen it pages through that
  list across folders in the shown sort/album order; opened from a browser folder it pages that
  folder's images. The audio player can share the current track too.
- **Video & audio** (media3/ExoPlayer, background playback via `MediaSessionService`): fullscreen
  controls, gestures, subtitles (embedded tracks and external `.srt`, rendered as white
  medium-weight text with a dark outline and no background box), and an arm64 FFmpeg audio
  extension so AC-3/E-AC3/DTS/TrueHD tracks the platform cannot decode still play.
- **Text editor** (save, discard guard) and **PDF viewer** (pager, pinch/double-tap zoom).
- **Print** PDFs, images and text through the system print dialog (Save as PDF or a print service).
- **Photos / Videos / Music** screens from Home: MediaStore lists, album filter, sort, the same
  **View** button (List, Detail list, Three icons, Four icons) for lists and thumbnail grids,
  multi-select, and the same entry actions as the browser. Newest/Oldest first sort by the **date
  the photo or video was taken** — MediaStore DATE_TAKEN, else EXIF, video metadata or a date in the
  file name — so copied files keep their real dates instead of showing the copy date.

### Settings
- Appearance: System / Light / Dark theme; **Material You** wallpaper colours or eight accent colours.
- Language: System / English / Ελληνικά / Español / Português / Português (BR).
- Security: **Change vault password**, **Vault trash**, **Vault settings** (fingerprint unlock,
  lock now), **Backup & restore**.
- Sync: Wi-Fi-only sync, list of sync pairs (opens the pair screen).
- Workspace tabs: rename the open tabs.
- Files: show hidden files, move deleted local items to Trash.
- Home menu (⋮): Settings, About. About shows the version, links to the GitHub repository and
  checks GitHub releases for a newer version (Download APK / Release page when one exists). The
  check also runs silently at most once a day, and its last answer is cached so About opens with
  it already filled in.

## Known limits
- Android 11+ (minSdk 30), arm64 only. UI languages: English, Greek, Spanish, Portuguese (pt + BR).
- Remote storages have no Trash; "Replace existing" on a folder merges into it.
- No FTP, no cloud providers, no root, no app lock — deliberate.

## Layout

| Path | What it is |
|------|------------|
| `app/` | Android application: Compose UI, Android glue, native FFmpeg audio extension (`src/main/jni/`) |
| `core/fs/` | `Fs` abstraction, `FsPath`, `LocalFs`. **Plain JVM** module |
| `core/smb/` | `SmbFs`, the SMB2/3 backend over smbj. **Plain JVM** module |
| `core/sftp/` | `SftpFs`, the SFTP backend over sshj (host-key trust is an interface; the app passes the pinner). **Plain JVM** module |
| `core/sync/` | `SyncPlanner` (pure decisions), `SyncExecutor`, `SyncIndex`. **Plain JVM** module |
| `docs/` | `DECISIONS.md`, `SCOPE.md`, `PROVENANCE.md` |
| `Releases/` | Built release APKs (gitignored; kept on disk per version) |
| `tools/` | `build-ffmpeg.sh` — builds the FFmpeg static libs the audio extension links against |

The core modules are plain JVM on purpose: the code that decides what to copy and how conflicts are
settled runs under JUnit with no device, network or Android runtime (109 tests, core + app).

## Build

Requirements: JDK 17, Android SDK (compileSdk/target 37), NDK + CMake 3.22 for the FFmpeg JNI
target, and the FFmpeg static libraries under `app/src/main/jni/ffmpeg/` (gitignored; recreate with
`tools/build-ffmpeg.sh`). The SDK path lives in `local.properties` (gitignored).

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/
./gradlew :app:assembleRelease      # minified; signed with keystore.properties (gitignored)
./gradlew :core:fs:test :core:sync:test :core:sftp:test :core:smb:test
```

Release APKs are copied to `Releases/FileManager-<version>-release.apk` (`*.apk` is gitignored).

## Prior art

Independent implementation — no code from another file manager has been copied. Projects whose
existence informed the scope, and exactly what was read from each, are listed in
`docs/PROVENANCE.md`.

## Licence

GPL-3.0 (see `LICENSE`). Dependencies: Apache-2.0 (smbj, sshj, commons-compress, media3, Kotlin,
AndroidX), MIT-style (Bouncy Castle), and FFmpeg for the audio extension (built separately by
`tools/build-ffmpeg.sh`, under its own licence).
