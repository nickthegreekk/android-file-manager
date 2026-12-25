# Android File Manager

A personal, open-source Android file manager (Kotlin + Jetpack Compose, Material 3 Expressive,
GPL-3.0): local and remote storage in one tabbed browser, media viewers and editors, and
folder-pair synchronisation over **SMB2/3 and SFTP** with scheduling and conflict policies.

**Status: 1.0.38** (versionCode 40). No ads, no analytics, no cloud; root is optional and off by default
(only System storage uses it, when you turn it on in Settings).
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
- **Home**: "On this device" cards (Storage usage, Videos/Photos/Music tiles, Internal storage,
  Vault, Immich, App files, System storage, Installed apps, removable volumes) and collapsible **Bookmarks**, **Storages**
  and **Sync pairs** sections — a header with the item count and a chevron opens or closes each
  list.
- **Storage analysis** (tap the Storage card on Home): a donut of what fills the shared storage by
  category (Videos, Photos, Music, Documents, Archives, APK files, Other, plus Apps & system), the
  used/free summary, the category list, the **biggest files of each category** and the files over
  10 MB. Every section has a **More** button that opens the full list, **biggest file first**; a
  file row opens its folder in the browser. A **System storage** card shows the system
  partition's used/total and opens the root browser.
- **Browser**: four view modes — **List** (compact single-line rows), **Detail list** (default: icon, name,
  size and date), **Three icons** and **Four icons** grids — picked from the **View** button;
  breadcrumbs, search (local and remote). The top bar ends (from the right) with the **⋮** menu
  (Sort, Show hidden files, Select all, Bookmark this folder, Move deleted items to Trash), **Refresh**, then
  View. The floating folder button opens the Create menu: **New folder** and **New text file**
  (created empty and opened in the editor; the name is used exactly as typed — type `notes.txt`
  for a text file, or just `notes` for a file with no extension). Hold an icon to start multi-selection, hold a
  name for the entry menu. The selection toolbar is the same everywhere: ✕ · "N selected" ·
  Share · Copy · Cut · Delete · ⋮ (Add to vault, Select all, Compress (zip), Open with, Add to home screen).
  **Select all** (in the normal and the selection ⋮ menu) selects everything currently shown, the
  search and hidden-file filter included; the Photos/Videos/Music screens have the same.
  Actions: copy, cut (move), paste, rename, delete, share, Open with,
  **Compress (zip)** (hold a name, or select several items and pick a name → a `<name>.zip` in the
  same folder, never overwriting), **Extract here** on archives (hold a zip/tar/gz name), Properties
  (with streaming **SHA-256 / MD5** checksums for files), Bookmark, Add to home screen (pinned
  launcher shortcut, with incoming share/VIEW).
  - Paste asks when a name already exists: **Keep both** (number the new copy), **Replace existing**
    or **Skip existing**.
  - Deletes on local storage go to an app-managed **Trash** (restore or delete forever); remote
    storages delete permanently with explicit wording.
- **Folder scroll position**: each folder list — and the Photos / Videos / Music screens — remembers
  where it was scrolled: going into a subfolder, or opening a file in the editor or a viewer and
  coming back, returns to the same spot instead of the top.
- **Pull to refresh**: swipe down on a folder list (at the top, or on an empty folder) to re-read
  it in place — the list stays on screen with the refresh indicator while it reloads.
- **Opened by content, not just the name**: a file with no extension (or one that lies) is
  recognised by its first bytes — MP4/MOV/3GP/MKV/WebM/AVI/FLV/MPEG-TS/PS/WMV and M4A/MP3/FLAC/OGG
  media, JPEG/PNG/GIF/WebP/BMP/TIFF/ICO/HEIF images, PDF, plain text, and archives (7z, zip, rar,
  gzip, bzip2, xz, zstd, lz4, Z, tar, ar, cpio, arj) open in the right viewer. A 7z renamed to
  ".z" is listed and extracted as a 7z; a `.gz` that actually holds a tar is browsed as a tar.
- **System storage (root)**: the System storage card on Home and in Storage analysis opens the
  phone's filesystem read-only without root: a virtual `/` listing of the top-level directories an
  app may read (`system`, `vendor`, `product`, `system_ext`, `odm`, `etc`, `mnt`), each browsable
  normally (write actions are hidden). With **Settings → Root → Root access** on (off by default;
  asks for confirmation first) System storage becomes the real filesystem through a root shell
  (`su`, Magisk): the real `/` including `/data`, read and write where the filesystem allows it —
  a read-only system partition still refuses writes ("Read-only file system"). Magisk 31+ no longer
  prompts for root: grant File Manager once in Magisk → Superuser → **Grant Superuser**. The app
  probes `su` only when you enable the switch and when System storage is opened.
- **Archives**: browse and extract **zip/jar/war**, **tar** (plain, .tar.gz/.tgz, .tar.bz2/.tbz2/.tbz,
  .tar.xz/.txz, .tar.lzma/.tlz, .tar.zst/.tzst, .tar.lz4, .tar.Z/.taz, .tar.br), **7z**, **rar**
  (RAR4 and RAR5), **ar/.deb**, **cpio**, **arj**, and single-file compressors **gz, bz2, xz, lzma,
  zst, lz4, br, Z** — streamed over any storage (SMB/SFTP too), with zip-slip protection and no
  overwriting (a second extraction lands in `name (2)`). zstd uses a small bundled libzstd JNI
  library; xz, brotli, LZ4, bzip2 and the rest come from commons-compress/junrar. Password-protected
  archives and multi-volume RAR sets are not supported (a clear message says so). The format is
  detected from the file's bytes too, so renamed archives still work. Tapping a file inside an
  archive extracts only that entry to a temporary copy and opens it straight away (text editor,
  image, PDF or player) without extracting the whole archive first; tapping an archive that is
  inside another archive opens it in the archive viewer (nested archives), and its **Extract here**
  writes next to the outer archive (not into the invisible temporary folder).
- **SAF**: `RemoteDocumentsProvider` exposes the configured storages, app files, shared storage and
  removable volumes as read-only document roots for other apps' pickers.
- **Apps**: opens as a tab in the tab strip like a folder (Home → Installed apps, or **+ → Apps**;
  it stays open next to folder tabs and comes back with the session), with the same top bar
  (search icon, refresh, ⋮ menu) and an "Apps" crumb chip. Inside, Installed / Backups tabs.
  Installed lists every app with one-tap APK / APK+ (split) backup buttons and a dot before the
  name for its backup state: **gray** =
  the installed version is backed up, **red** = a newer version was installed after the backup,
  **no dot** = no backup (legend on screen). Search is the top-bar search icon (same as the
  browser); filter (All / User / System apps), sort (name / size / installed date) and Reverse
  order are in the top-bar **⋮** menu. Backups rows carry the app's own icon and a third line with
  the version installed right now ("Installed version 1.0.1" or "Not installed on this phone"); a
  long press opens a small menu (Install, Share, Delete — delete asks first and removes only the
  backup file). Backups has sort and **Install from another folder…** (pick a folder and an
  .apk / .apks / .apk+ file to open it in the installer; .apks and .apk+ are split bundles, or a
  plain APK renamed). Long-press an installed-app row for its menu: **Backup APK**, **Backup APK+**
  (with the split count) and, for user apps, **Uninstall** — kept away from the one-tap backup
  button; Uninstall asks the system's own confirmation dialog.
  The installer screen for an APK shows the already-installed copy when the app is on the phone —
  "Installed version 1.0.1 · installed on 14 Dec 2026, 12:01 · updated on 23 Dec 2026, 09:40" (or
  "Not installed on this phone") — and refreshes after an install. If the APK is signed with a
  different key than the installed app, the screen says so plainly and offers **Uninstall the
  installed app** (its system page) instead of only the raw installer failure. Backups run in
  parallel: several apps can be backed up at once (up to four copies at a time, a spinner on each
  row, one summary snackbar at the end).
- **Transfers**: a foreground service mirrors copy/move progress into a notification with a Cancel
  action; the in-app progress banner shows the file name, bytes and the current speed (MB/s) on its
  own line, and can be hidden or cancelled.

### Vault & encrypted backup
- **Vault** (`Internal storage/Vault`): an encrypted folder on the phone. Create it with a password
  (at least 6 characters, one capital letter; **no password recovery**; a warning appears if the
  password starts or ends with a space) and optionally fingerprint unlock (Android Keystore).
  Failed reads or a sensor lockout never turn fingerprint unlock off; if the Keystore key is
  invalidated (fingerprints changed, or a lockout), unlocking with the password re-enables it with
  one fingerprint prompt (if you cancel, the next password unlock asks again). Files and folders are stored as encrypted blobs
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
  - Leaving the vault, switching tabs, backgrounding the app, or **the auto-lock time without a
    touch** locks it (Settings → Security → **Vault auto-lock**, or Vault settings: Never / 1 / 3 /
    5 / 10 minutes; default 3); a locked vault asks for the password/fingerprint first. The lock
    waits while a copy/move that reads or writes the vault is running, then locks as soon as the
    transfer ends. Settings → Security has **Change vault password**, **Vault settings**
    (fingerprint, lock now),
    **Vault trash** and **Backup & restore** rows, each opening its screen with inline unlock.
- **Encrypted backup** (Settings → Security → **Backup & restore**): exports a password-protected
  file via the SAF picker containing settings, servers and their passwords, SFTP keys, sync pairs,
  bookmarks and SSH host-key pins (AES-256-GCM, PBKDF2 600 000 iterations). Restore merges by id;
  the vault and Trash are not included. Backups exported by earlier versions restore too (1.0.31
  fixed a header check that made every restore fail).

### Immich (read-only)
- **Immich**: sign in with your server address, email and password (the session is kept in the
  app's encrypted preferences and refreshes its token by signing in again). Browse the library by
  month with thumbnails; a photo opens in the image viewer (zoom, slideshow, Picture info, share,
  print) and a video in the player, streaming the original from the server. Read-only — uploading,
  deleting and renaming stay in the Immich app. Plain `http://` LAN addresses and `https://` both
  work; nothing is hardcoded, you type the address.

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
  treating files as deleted, and every folder that could not be listed is reported. The index is
  rebuildable — a database from a newer build is recreated and the next run re-compares everything.
  Manual and scheduled runs share a per-pair lock.

### Open with (other apps)
- **Open with** lists the installed apps that can open the file (icon and name) with a
  **Remember for .ext** switch. Once remembered, the entry-menu item reads **Open with <app>** and
  opens it directly, while **Open with…** asks again; switching the switch off and picking an app
  forgets the remembered one (a remembered app that was uninstalled is forgotten automatically).
  Tapping a file type the app has no viewer for shows the same chooser (with a **Text editor** row)
  instead of a dead end; `.bat`, `.cmd`, `.ps1`, `.reg`, `.py` and many other script/config
  extensions open straight in the text editor.
- **Whenever a built-in viewer fails** — player error or a missing audio decoder, an image that
  cannot be decoded, a PDF that cannot be read, an archive that cannot be opened, a text file that
  cannot be read — the error screen shows an **Open with…** button that opens the same chooser, so
  e.g. a 3GP the built-in player cannot decode goes to VLC, or a broken ZIP to another archive app.
  Local files are shared in place; remote (SMB/SFTP) files are copied to the cache for the
  receiving app.
- **Office documents** (`docx`, `xlsx`, `pptx`, `doc`, `xls`, `ppt`, `odt`, `ods`, `odp`, `odg`,
  `rtf`, …) are never opened as archives: tapping one opens the **Open with** chooser for the
  installed office apps (OpenDocument Reader, Microsoft Word/Excel, Google Docs/Sheets, LibreOffice,
  … — including apps that only declare a `content://` filter, like LibreOffice) and remembers the
  choice per extension like any other type.
- **APKs opened from other apps**: an `.apk` opened from another app — a browser download, a
  files app, a messenger — can open in File Manager's installer screen (installed version,
  signature check, split bundles), and a `.apks` / `.apk+` handed over as an archive goes to the
  installer too. In the browser, the long-press menu of an `.apk` / `.apks` / `.apk+` starts with
  **Install**.
- **Saving a shared file**: when another app shares a file to File Manager (Share → File
  Manager), a **Save to…** dialog asks where it goes: pick a storage (Internal storage, App files,
  removable volumes or a server), browse to the folder, optionally create one, then **Use this
  folder**. Nothing is saved until the destination is chosen.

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
  extension so AC-3/E-AC3/DTS/TrueHD tracks the platform cannot decode still play. An **(i) Info**
  button (top bar for audio, controls row for video) opens **Video info** / **Audio info**: size,
  duration, resolution, video codec, frame rate, video bitrate, audio codec, channels, sample
  rate, audio bitrate, container and total bitrate. **Picture-in-picture**: leaving the app while a
  video plays shrinks it into a floating window (or tap the PiP button in the video controls); the
  player's own controls and gestures stay out of the way while in the small window.
- **Text editor** (save, discard guard; keeps the file's encoding — UTF-8, UTF-16 with BOM, or
  Latin-1 as a fallback — so non-UTF-8 text is neither garbled on open nor corrupted on save).
  A file that does not look like text (NUL or many control characters — encrypted or binary data)
  shows a notice with **Show as text** or **Open with…** instead of dumping raw bytes; text over
  100,000 characters opens in a **read-only paged viewer** (lazy 2000-character chunks, no Save)
  so large files (e.g. an encrypted 1.3 MB JSON backup) stay responsive; over 2 MB is refused.
  The **⋮** menu has **Find in text** (search bar with match count and Previous/Next, every match
  highlighted, the current one stronger), **Wrap lines**, **Line numbers** (gutter), and **Text
  size** (Small / Medium / Large / Extra large) — all persisted. Find also offers **Replace** and
  **Replace all** (with a "Replaced N" note), and the top bar has **Undo / Redo** (a quick typing
  burst counts as one step).
  **PDF viewer** (pager, pinch/double-tap zoom). Print is in the **⋮** menu on both.
- **Print** PDFs, images and text through the system print dialog (Save as PDF or a print service).
- **Photos / Videos / Music** screens from Home: MediaStore lists, the same **View** button (List,
  Detail list, Three icons, Four icons) for lists and thumbnail grids, multi-select, and the same
  entry actions as the browser. Sort (Newest / Oldest / Largest / Name) and the album filter are in
  the top-bar **⋮** menu. Newest/Oldest first sort by the **date the photo or video was taken** —
  MediaStore DATE_TAKEN, else EXIF, video metadata or a date in the file name (cached per file
  version) — so copied files keep their real dates instead of showing the copy date.

### Settings
Every section is a titled card of rows: **Language** and **Theme** dropdowns, switches, and
navigation rows with a chevron.
- Appearance: Language (System / English / Ελληνικά / Español / Português / Português (BR));
  Theme (System / Light / Dark); **Material You** wallpaper colours or eight accent colours.
- Files: show hidden files, move deleted local items to Trash.
- Permissions: all in one card — **All files access**, **Usage access**, **Install unknown apps**,
  **Notifications** — each shows **Allowed** or an **Allow** button that opens the right system
  page (the notification row uses the Android 13+ permission dialog, or the app's notification
  settings when it can no longer ask).
- Root: **Root access** switch (off by default) — System storage browses the real filesystem
  through su (Magisk); the confirmation dialog warns about banking apps / Play Integrity.
- Sync: Wi-Fi-only sync. **Sync pairs**: your pairs (opens the pair screen).
- Workspace tabs: rename the open tabs.
- Security: **Change vault password**, **Vault settings** (fingerprint unlock, lock now),
  **Vault trash**, **Backup & restore**.
- Home menu (⋮): Settings, About. About shows the version, links to the GitHub repository and
  checks GitHub releases for a newer version (Download APK / Release page when one exists). The
  check also runs silently at most once a day; its last answer is cached per installed version, so
  it checks again right after an app update.

### Robustness
- **Network timeouts**: SMB and SFTP sessions use a 15 s connect timeout and a 30 s socket read
  timeout. A timeout is reported as "connection timed out" without a hidden retry; other
  connection failures reconnect once.
- **Thumbnails & metadata**: thumbnails (browser, Photos/Videos, Immich) are stored as rows in a
  SQLite database (`databases/thumbs.db`) instead of loose image files, bounded by age (30 days)
  and total size (100 MB); **Settings → Cache** shows that size together with the archive temporary
  files and has a **Clear** button, and the archive temp folder is emptied on every app start; at
  most four thumbnails are built at once; EXIF (orientation and
  Picture info) is read from the first 256 KB of a file instead of the whole photo, and the
  photo/video date extraction is cached per file version.
- **Large folders**: filtering and sorting are memoized, so a folder with thousands of files opens
  right away and stays responsive while selecting.
- **Uniform states**: every list screen shows the same centred loading spinner, the same empty
  state (icon, title, optional hint) and the same error block with **Retry**.

## Known limits
- Android 11+ (minSdk 30), arm64 only. UI languages: English, Greek, Spanish, Portuguese (pt + BR).
- Remote storages have no Trash; "Replace existing" on a folder merges into it.
- No FTP, no cloud providers, no app lock — deliberate. Root is opt-in and only used for System
  storage when turned on.

## Layout

| Path | What it is |
|------|------------|
| `app/` | Android application: Compose UI, Android glue, native FFmpeg audio extension (`src/main/jni/`) |
| `core/fs/` | `Fs` abstraction, `FsPath`, `LocalFs`. **Plain JVM** module |
| `core/smb/` | `SmbFs`, the SMB2/3 backend over smbj. **Plain JVM** module |
| `core/sftp/` | `SftpFs`, the SFTP backend over sshj (host-key trust is an interface; the app passes the pinner). **Plain JVM** module |
| `core/sync/` | `SyncPlanner` (pure decisions), `SyncExecutor`, `SyncIndex`. **Plain JVM** module |
| `core/vault/` | Vault crypto: AES-256-GCM chunked files, PBKDF2 KDF, metadata and encrypted index. **Plain JVM** module |
| `docs/` | `DECISIONS.md`, `SCOPE.md`, `PROVENANCE.md` |
| `Releases/` | Built release APKs (gitignored; kept on disk per version) |
| `tools/` | `build-ffmpeg.sh` — builds the FFmpeg static libs the audio extension links against |

The core modules are plain JVM on purpose: the code that decides what to copy and how conflicts are
settled runs under JUnit with no device, network or Android runtime (112 tests, core + app).

## Build

Requirements: JDK 17, Android SDK (compileSdk/target 37), NDK + CMake 3.22 for the FFmpeg JNI
target, and the FFmpeg static libraries under `app/src/main/jni/ffmpeg/` (gitignored; recreate with
`tools/build-ffmpeg.sh`). The SDK path lives in `local.properties` (gitignored).

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/
./gradlew :app:assembleRelease      # minified; signed with keystore.properties (gitignored)
./gradlew :core:fs:test :core:sync:test :core:sftp:test :core:smb:test :core:vault:test :app:testDebugUnitTest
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
