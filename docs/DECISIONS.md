# Decisions

Newest first. Each entry says what was chosen, and what it costs.

## 2026-12-14 — base scaffold

**Toolchain mirrored from `VoiceAssistant`**, not re-picked: AGP 9.5.3, Kotlin 2.4.10, Gradle
wrapper 9.7.1, Compose BOM 2026.08.00, JDK 17, SDK `/mnt/SSD1TB/android-sdk` (platform 37,
build-tools 36.0.0). Cost: bound to that toolchain's quirks; benefit: one known-good combination on
this machine instead of two.

**`minSdk 30`** (Android 11). Java NIO, `MediaStore`, and scoped storage all exist, and
`MANAGE_EXTERNAL_STORAGE` is available, so there is exactly one storage model to write — no legacy
`READ_EXTERNAL_STORAGE` branches, which are the bulk of the storage code in older file managers.
Cost: no Android 10 and below.

**Three plain-JVM `core` modules.** The sync planner decides what to copy; that decision is where
the bugs live, so it must be testable with JUnit and temp directories alone. Cost: any Android-only
API (SAF, WorkManager) has to live in `app/` behind the `Fs` interface.

**`Fs`/`FsPath` abstraction** instead of `java.io.File`. A local disk, a SAF tree and an SMB share
disagree about separators and legal names, and user-supplied names passed as String are how `..`
traversal arrives. Cost: one interface to keep honest for every backend.

**smbj 0.15.0 for SMB2/3** (Apache-2.0), not jcifs-ng. Modern API with offset reads/writes (needed
for resumable transfers), no SMB1, real 3.x support. Cost: no SMB1 — an ancient server would need
jcifs-ng (LGPL-2.1) as a second backend.

**`slf4j-simple`** as the logging binding for now, because smbj logs through slf4j. This is a
placeholder: it prints to `System.err`. Replace with a small Logcat binding before release, or smbj
will be invisible in `logcat`.

**GPL-3.0.** Matches the neighbourhood and rules out nothing we need. Changeable now; not later,
once contributors exist. Deliberately no MuPDF (AGPL or commercial) — PDF preview will use the
platform `PdfRenderer` (Apache-2.0 deps only).

**`setMtime` on SMB is best-effort** (`FileBasicInformation` with the existing timestamps passed
back through). Unverified against a real Samba until a share is attached; if it turns out the
server ignores it, the sync engine's cheap (size, mtime) change detector needs a per-share "mtime
is unreliable" flag.

## 2026-12-14 — sync engine (milestones 1–2)

**`WriteMode` replaced `openWrite(path, append)`**: `Truncate` / `Append` / `Resume(offset)`. A
boolean could not express "continue this file at byte 31 457", and resume is not append — append
means "whatever the end is now", resume means "the offset I measured". Cost: an interface change
across every backend, paid once, now, while there are three.

**The `.part` file is the journal.** A transfer writes `<name>.part` beside its target, then renames
it into place. If the process dies, the leftover `.part`'s *size* is the resume offset: no separate
journal file to fall out of sync with reality, and the target is never half-written. Verified by a
test that pre-seeds a 20 000-byte `.part` and asserts the engine read only the missing 30 000 bytes.

**A listing gap aborts the run.** `Fs.listRecursive` returns `WalkResult(files, failures)` instead of
throwing, and the executor refuses to start when either side has a failure. Rationale: an unreadable
directory that is silently treated as empty is indistinguishable from "everything inside was
deleted", and with deletes enabled that is how a sync engine eats a folder. A test delegates an
`Fs` that throws `AccessDenied` on one directory and asserts nothing on the server was touched.

**Conflicts keep both files on both sides.** The server's version is renamed to
`name (conflict <epoch>).ext`, the local version takes the canonical name, and the kept copy is
brought down — so both sides end up holding both versions and the next run plans nothing. Tested,
including the convergence assertion. Cost: two transfers per conflict instead of one; a conflict is
rare and being able to say "nothing was lost" is worth it.

**Per-file failures do not stop the run**; they land in `SyncReport.failures` and the remaining
actions still execute. Only the listing gap aborts, because only that one is ambiguous.

**`SyncIndex` is an interface with no storage opinion.** In-memory implementation for tests; SQLite
lands with the persistence milestone. `fileId` is already carried through for rename detection, but
the planner does not consume it yet.

## 2026-12-14 — what the first real 200 MB sync run changed

The device run killed Wi-Fi mid-upload on purpose; that part worked (see below). It also exposed two
bugs that only a real device could:

1. **FUSE and Samba disagree about mtime.** For the same transfer the phone reported `.377` and
   Samba `…000`; the index stored one mtime per path, so `377 ms ≠ 0` made the engine re-upload a
   200 MB file on every run.
2. **Samba dropped the mtime we set on a 200 MB upload** (it kept the completion time), which made
   the *other* side look changed and produced a conflict where none existed.

Both come from one wrong assumption: **that the two sides can be made to report the same mtime**.
They cannot, so the index now records each side separately (`SyncSide` for local and remote, what
each side *actually reports after the transfer* via `snapshot()`, not what we asked `setMtime` to
set). Change detection compares each side against its own row. `mtime` also compares with a 2 s
slack (FAT granularity), and **`Adopt`** records a path that both sides already agree on with no
history, instead of treating it as a conflict.

Cost: a schema change (SQLite v2; the migration copies the old single row into both sides) and one
extra stat per side per transfer. Benefit: the pair converges even against a server that ignores
`setMtime` entirely — covered by a test with a wrapping `Fs` whose `setMtime` is a no-op.

**Measured on the device, also worth keeping:** killing Wi-Fi mid-transfer left a 32 MiB `.part` on
the share; the next run resumed from it and read only the tail (progress started at 48 MiB, not
16 MiB), then SHA-256 of both sides matched. `svc wifi disable` cut the link but `svc wifi enable`
did **not** bring it back — `cmd wifi set-wifi-enabled enabled` did.

## 2026-12-14 — SFTP backend (milestone 4)

**sshj 0.50.0**, not JSch. Modern API (offset `RemoteFile.read/write`, `FileAttributes.Builder`,
`SFTPClient`), Apache-2.0, and aligns with the bcprov/bcpkix 1.87 already in the dependency graph.
Cost: the larger of the two Java SSH libraries; JSch would be smaller but its API is older and its
fork churn is a known problem.

**Paths are absolute on the server** (`FsPath("a/b")` → `/a/b`), unlike SMB where they are relative
to the share root. The protocols genuinely differ; hiding that would make one `FsConfig.fsRoot`
mean two things. In the app, the pair's `remoteRoot` is what the user picks.

**Host keys are accepted promiscuously for now** (`PromiscuousVerifier`). Acceptable for a harness
on the LAN, **not** acceptable in a release: the UI milestone must pin the server key on first
connection and refuse a change (TOFU). Listed here so it cannot be "forgotten" out of the release.

**SFTP v3 mtimes are whole seconds** — `setMtime` rounds down, `FsStat.mtimeMillis` is a multiple of
1000. The per-side index and the 2 s slack added for SMB already cover this: a sync-over-SFTP test
with a local mtime of `1_700_000_000_000` converges on the second run.

**rename**: SFTP v3 has no replace flag, and servers differ — Apache MINA fails rather than doing a
bare POSIX overwrite. So `replace = false` checks existence first and refuses, and `replace = true`
sends `RenameFlags.OVERWRITE`. A race window in the check remains; no v3 server can close it.

**Tests run against a real SFTP server in-process**: Apache MINA sshd 2.20.1 on 127.0.0.1, rooted at
a temp dir (`VirtualFileSystemFactory`), password auth. No external sshd, no network beyond
loopback: 9 `SftpFsTest` + 2 `SftpSyncTest`, and the sync tests use the **unchanged**
`SyncExecutor`/`SyncPlanner` — the payoff of the `Fs` abstraction.

## 2026-12-14 — streaming from the share, no local copy, no HTTP bridge

**media3 1.11.1 with a custom `DataSource`**, not a localhost HTTP server and not sshfs. `FsDataSource`
is ~70 lines: media3 asks for bytes at an offset, `Fs.openRead(path, position)` supplies them from
`SmbFs` (or any other `Fs`). Seeking is the same call with a new position, because `openRead` already
took an offset since milestone 2. No port, no copy, no root, no extra moving part.

`runBlocking` around the suspend `Fs` calls is legitimate here only because media3 calls the
DataSource on its own loader thread (never the main thread); `isNetwork = true` sizes the read-ahead
buffer for a socket.

**Verified on the phone** (harness `StreamTestScreen`, tag `StreamTest`): a 20 s H.264/AAC clip was
uploaded to `/filemanager-test/video.mp4` (2 013 992 bytes), the local copy deleted, then played from
the share: `BUFFERING → READY → isPlaying=true`, position advancing 0 s → 8 s of 20 s, no crash,
local folder containing no video. The video existed only on the Samba share while it played.

Still to prove on device: **seeking** (needs a seek control or an `open(position)` log in
`FsDataSource`) and **SFTP playback** (the JVM tests cover SftpFs but not media3 over it).

## 2026-12-14 — the real app shell (milestone 5)

**One NavHost, real screens.** `FileManagerApp` (navigation-compose 2.10.2) with home → add storage →
browse ⇄ subfolders → play, add pair, pair runner. The three harnesses stay reachable only through
shell intent extras (`-e sync/-e stream/-e host`), so the launcher now opens the actual product.
Paths travel in routes as base64url — folder names with `/`, `%`, spaces or `?` can't break a route.

**Material 3 Expressive is a real dependency change, not just a claim**: material3 **1.5.0** pinned
explicitly over the BOM's 1.4.0 (both target Compose 1.12.0; 1.5.0 ships `FloatingToolbar`,
`ButtonGroup`, `ToggleButton`, `LoadingIndicator`, `SplitButton`, `MaterialShapes` and
`MotionScheme.expressive()`), which the theme passes to `MaterialTheme`. Dynamic wallpaper colours
on Android 12+. The layout is deliberately restrained (TopAppBar, cards, list/grid, snackbars) — the
expressive components go into the viewer and toolbars in later milestones as they earn their place.

**Storage + credentials are separated.** `AppStore` (SQLite `app.db`: `storage`, `sync_pair`) holds
configuration only; passwords live in `EncryptedSharedPreferences` (Keystore-backed AES-GCM master key)
keyed by storage id. Deleting a storage removes its password and evicts the cached session.

**`FsSessions`** keeps one live `Fs` per storage so folder navigation doesn't open a new SMB session
or SSH handshake per tap. Evicted on storage delete.

**What the browser does today:** breadcrumbs, in-folder filter, sort by name/size/modified/type with
direction, list ⇄ grid, multi-select (long-press) with delete (confirm dialog; folders recursive),
new folder (FAB), pull refresh via toolbar, retry on error. Media files open `PlayerScreen`
(PlayerView + `FsDataSourceFactory`, same no-copy streaming path proven in the harness); other file
types say "No viewer for .ext yet" — text/PDF/image viewers are milestone 6.

**Sync UI:** pairs are created/edited in AddPairScreen (storage, server folder, local folder under
app files, direction, propagate-deletes off by default). PairScreen runs the existing
`SyncExecutor` against `SqliteSyncIndex` and shows live progress, conflict notes and the final
report. No background scheduling yet (WorkManager is a later milestone, as scoped).

**Still not done from scope:** text/PDF/image viewers, background playback (MediaSessionService),
archives, SAF DocumentsProvider, USB OTG, FTP. SFTP browsing/playing is wired (FsFactory chooses by
kind) but only exercised in JVM tests so far.

## 2026-12-14 — viewers and real device storage (milestone 6)

**`MANAGE_EXTERNAL_STORAGE`** is declared for the shared-storage browser (Play requires the
declaration in the listing). `FsFactory.resolve()` maps route storage ids: `local` = shared storage
root (needs `Environment.isExternalStorageManager()`), `appfiles` = app external files dir, anything
else = a configured server. The browser shows a permission panel when shared access is missing and
re-checks on `ON_RESUME` after the user returns from Settings.

**Image viewer** (`ImageViewerScreen`): BitmapFactory with inSampleSize to 2048 px max,
pinch-zoom/pan via `detectTransformGestures`, works from any `Fs` (local, SMB, SFTP).

**Text editor** (`TextEditorScreen`): UTF-8 read (refuses >2 MB), Save writes `name.part` then
renames over the original — same atomic commit as sync — so a kill never leaves a half-written file.
Missing: encoding detection (non-UTF-8 shows replacement chars) and unsaved-changes prompt on back.

**PDF viewer** (`PdfViewerScreen`): platform `PdfRenderer` (no AGPL library). PdfRenderer needs a
seekable fd, so the document is copied once to app cache, rendered page by page in a LazyColumn,
and the cache copy is deleted on dispose. No zoom yet.

**Verified on the phone**: shared storage listed (DCIM, Download, Documents…), image and PDF opened
without crash, text editor loaded `hello.txt` (32 B), typed text shown as dirty (•), Save → 39 B,
file on disk contains the edit.

## 2026-12-14 — archives, "Open with", SAF provider, removable volumes (milestone 7)

**Archives** (`ArchiveScreen`, commons-compress 1.28.0): zip, tar, tar.gz/tgz, plain .gz. Listed and
extracted as streams through `Fs` — so it works on SMB/SFTP too, not only local disk. Extraction
writes via `Fs.openWrite` into a sibling folder named after the archive. Entry names are checked
before use (`safeRelative`): absolute paths and `..` segments are skipped and counted — a zip-slip
test with `../escape.txt` reported "skipped 1 unsafe entries" and wrote nothing outside the folder.
RAR and 7z remain out of scope (as agreed).

**Bug the phone caught:** `FsPath.under(parent)` means "this path under parent" and I called
`targetRoot.under(rel)`, so entries were written under `/sdcard/a.txt/Download/test/...` instead of
`/sdcard/Download/test/a.txt`. Directories existed, files didn't — the archive screen *reported*
success. Fixed to `rel.under(targetRoot)` in four places; re-verified on device with real contents.

**"Open with"** (`OpenWith.kt` + FileProvider `${applicationId}.fileprovider`): local files are
shared in place as `content://` URIs (no copy); remote files (SMB/SFTP) are copied to
`cacheDir/openwith` first (the other app cannot read our `Fs`), and that cache is cleared at next
app start. Reachable from the browser: long-press one file → the OpenInNew action → system chooser.
Verified on the phone: long-press `test.pdf` → chooser listed Firefox, Google PDF Viewer,
OpenDocument Reader, Termux.

**SAF `RemoteDocumentsProvider`** (authority `${applicationId}.documents`, `MANAGE_DOCUMENTS`,
`DOCUMENTS_PROVIDER` intent filter): roots for Internal storage (if granted), App files, each
configured SMB/SFTP storage, and removable volumes. Document ids are base64url of
`storageId\n/path`. Read-only: local files open a real `ParcelFileDescriptor`; remote files are
piped through a thread (`ParcelFileDescriptor.createPipe` + `runBlocking` copy). `dumpsys package`
confirms the provider is registered; **not yet exercised from another app's picker** (needs a UI
test in Files/DocumentsUI).

**Removable volumes / USB OTG**: `FsFactory.removableVolumes()` lists mounted `StorageVolume`s
(`isRemovable`), as storage id `volume:<uuid>`, shown on Home. **Untested — no OTG device was
attached to the phone.**

## 2026-12-14 — home redesign: storage ring + device media tiles; FTP dropped

**FTP backend dropped** (user decision): he covers every need with SMB, so milestone 8 is not built.

**Home** now opens on a storage-usage ring (`StatFs` on shared storage: used / total / free, ring
drawn with `Canvas` `drawArc`) and three tiles — **Videos**, **Photos**, **Music** — each showing a
count and total size, powered by `MediaIndex` over `MediaStore` (so it is device-wide, not just one
folder). Tapping a tile opens `MediaScreen`: the items newest-first with size, date, album/bucket and
duration, mapped back to (storageId, FsPath) so the existing image viewer / player routes open them.
Audio uses `IS_MUSIC != 0`. With All-files access granted MediaStore shows every app's media (phone
verified: 57 videos, 67 photos, 1 music track; tapping Photos listed real items). This is the
"total system usage + videos/photos/music" home he asked for.

**Still open:** FTP is out; background playback (MediaSessionService), WorkManager scheduling,
SSH host-key pinning, testing the SAF provider from a real picker, OTG.

## 2026-12-14 — global hidden-files toggle + background media playback

**Hidden files** (`Prefs.showHidden`, `SharedPreferences` "settings"): one global switch, off by
default, applied in the browser filter (`name.startsWith(".")` hidden unless the switch is on).
Toggle lives in the browser sort menu ("Show hidden files" with a check), persisted across app
restarts and every folder/storage. Verified on the phone: off → hidden dotfile absent, on → present,
still on after re-entering the folder and after force-stop + relaunch, off again hides it.

**Background playback** (`PlaybackService : MediaSessionService`, media3-session 1.11.1): the
player now lives in a foreground service with a `MediaSession`, so it keeps playing after the
screen is gone/locked. `PlayerScreen` holds only a `MediaController` + `PlayerView`; the media item
is an `sbfs://file?storage=…&path=<base64url>` URI, resolved by `FsUriDataSource` (resolves to
storage + FsPath on each open) so SMB/SFTP streams still play with no local copy. Manifest:
FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK, POST_NOTIFICATIONS (requested at runtime),
service with `foregroundServiceType="mediaPlayback"` and the MediaSessionService intent filter.
Verified on the phone: video playing → HOME → `dumpsys media_session` shows our session
`state=3` (PLAYING) with position advancing, PlaybackService running, notification record present;
MEDIA_PAUSE key → state=2 (PAUSED). Note: `onTaskRemoved` stops the service only when paused.

## 2026-12-14 — SSH host-key pinning (TOFU)

`HostKeyTrust` (core:sftp) is the decision point for a server's host key; `SftpFs` takes one
(default `HostKeyTrust.Promiscuous`, **tests only**). The app passes `PinnedHostKeys`
(SharedPreferences "ssh_host_keys", keyed by `host:port`): first connection pins the OpenSSH-style
`SHA256:<base64>` fingerprint; any later connection presenting a different key is refused and the
SSH handshake fails before auth. The pin is forgotten when the storage is deleted. JF:
`FsFactory.open(context, storage, pass)` now takes the Context it needs for the pin store.
Covered by a JVM test against the in-process sshd: the same server reports the same key twice and
a rejecting trust makes the connection throw. Not exercised against a real SFTP server on the
phone yet (no SFTP storage configured there).

## 2026-12-14 — WorkManager scheduled sync

- Pair schema v2: `auto_sync` (boolean) and `interval_minutes` (default 720), added by `ALTER TABLE`
  in AppStore's onUpgrade. PairScreen has the Scheduled sync switch, interval chips
  (15m/1h/6h/12h/1d) and a "Last run" line.
- `SyncScheduler` enqueues unique periodic work per pair (`sync-<pairId>`, UPDATE policy,
  UNMETERED network constraint = Wi-Fi only); cancel on pair delete (HomeScreen).
- `SyncWorker : CoroutineWorker` runs the same SyncExecutor + SqliteSyncIndex; writes a
  "Scheduled run <stamp>: ok/incomplete/failed" summary via SyncStatus (SharedPreferences
  "sync_status"); Result.retry() on failure. Manual "Sync now" also writes a "Manual run" line.
- Verified on the phone: created storage NAS (SMB 192.168.2.60/hdd320) and pair NAS/pairsync ⇄
  filemanager-test; toggled Scheduled sync + 15m; JobScheduler showed WorkManager's
  SystemJobService job; roughly 15 min later it fired by itself and SyncStatus read
  "Scheduled run 14 Dec 14:47: ok — 3 file(s), 421444392 bytes"; pairsync/ contained big.bin,
  the conflict copy and video.mp4. (Forcing job 0 by hand did not find it — the job id is not 0;
  no need, the periodic run happened on its own.)
- Note: the pair name became "NAS" because adb input text stops at a space — test artifact only.

## 2026-12-14 — OTG verified (user test), filesystem support is the ROM's

The user tested a USB OTG drive in the app: success. The phone's logcat shows the volume mounted
through **ntfs-3g** (`/dev/block/vold/public:8,97`, label "Linux-Ventoy") — this LineageOS/Xiaomi
kernel mounts NTFS; a Pixel only does exFAT/FAT32. So the filesystem list is not ours: the app
just uses `LocalFs(volume.directory)` under Android's FUSE view, and whatever vold mounts works.
Home now re-queries `FsFactory.removableVolumes()` on ON_RESUME (so a drive plugged in while the
app is open appears when you come back) and the card shows the mount path
(`Removable storage · /storage/XXXX-XXXX`) for confirmation. `RemovableVolume` gained a `path`
field. Note: an unsupported filesystem never reaches the app (Android offers to format it).

## 2026-12-14 — SAF DocumentsProvider tested from the real picker

Opened the system DocumentsUI (`ACTION_OPEN_DOCUMENT`) and drove it on the phone:
- The roots drawer showed our provider's roots: **App files** ("File Manager private folder"),
  **Internal storage** ("This device"), **Linux-Ventoy** ("Removable storage"), and the SMB
  **NAS** root.
- Tapping **NAS** listed the share (queryRoots/queryChildDocuments), `filemanager-test` showed
  `big.bin`, the conflict copy and `video.mp4` (queryDocument).
- **Correction:** the first "preview video.mp4 → MovieActivity started, so it works" was premature.
  The activity started but Gallery's MediaPlayer failed: `setDataSourceFD failed` /
  `prepareAsync called in state 1` — a **pipe file descriptor is not seekable**, and MediaPlayer
  needs seek. Fixed by replacing the pipe in `openDocument` with
  `StorageManager.openProxyFileDescriptor(MODE_READ_ONLY, FsProxyFileCallback, handler)`:
  `FsProxyFileCallback.onRead(offset, …)` serves seekable random reads from `Fs.openRead(path,
  offset)` (reopens the stream when the offset is not sequential) and `onGetSize` stats the file.
  Re-tested: no `setDataSourceFD` error; Gallery got `getMetadata`, requested audio focus, showed
  MovieActivity and stopped cleanly. (The one SecurityException in the log was the *old* gallery
  process from before the reinstall, not the new one.)
- Note: the OTG drive was still mounted during this test, which is why Linux-Ventoy appears as a
  root.
- Earlier `content query` on the provider URI from adb shell is refused (needs ACTION_OPEN_DOCUMENT),
  which is expected.

## 2026-12-14 — H.265 MKV with no audio; video kept playing after leaving the screen

**The MKV's audio is Dolby Digital Plus (E-AC3, 5.1 + Atmos)**: `ffprobe` on the file shows
`hevc Main 10` video + `eac3` audio (48 kHz, 6 ch) + 10 SubRip subtitle tracks. The phone exposes
**no AC3/E-AC3 decoder at all** (LineageOS media_codecs XML has none) — so the video plays on the
Qualcomm OMX HEVC decoder and the audio is simply undecodable in ExoPlayer (no bundled FFmpeg).
Handled honestly: on `onTracksChanged`, if an audio group exists and none is supported, the player
shows a notice with an **Open with** button (VLC decodes E-AC3 itself). Decoding E-AC3 in-app would
need the media3 FFmpeg extension (native build), not done.

**Leaving a video now stops it.** Playback lives in `PlaybackService` (MediaSessionService) so audio
keeps playing in the background, but for video that meant going back to the folder left it playing.
`PlayerScreen`'s dispose now calls `controller.stop()` when `isVideo(path.name)` (new
`VIDEO_EXTENSIONS` / `isVideo` predicate) — audio files still keep playing when you navigate away.

Verified on the phone: opening the MKV shows the notice + Open with, session state=3 while playing,
and state=0 after pressing back onto the list.

## 2026-12-14 — E-AC3/AC-3 audio in-app (FFmpeg extension) + resume markers

**FFmpeg decoder extension.** media3 does not ship the FFmpeg decoder on Maven, so the official
`libraries/decoder_ffmpeg` sources (tag 1.11.1, Apache-2.0) were copied into the app
(`androidx/media3/decoder/ffmpeg/*.java`, `app/src/main/jni/ffmpeg_jni.cc`, `CMakeLists.txt`);
FFmpeg 6.0 is built **statically for arm64-v8a** by `tools/build-ffmpeg.sh` with just the needed
decoders (ac3, eac3, dca, truehd, mlp, alac, flac, opus, vorbis) into
`app/src/main/jni/ffmpeg/android-libs/arm64-v8a` (gitignored). CMake (SDK 3.22.1, NDK 28.2) links it
into `libffmpegJNI.so` (~1.4 MB in the APK). `PlaybackService` uses
`DefaultRenderersFactory.setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)`, so MediaCodec is
still preferred and FFmpeg fills the gaps. Licensing: FFmpeg built without `--enable-gpl` is
LGPL-2.1+, compatible with the app's GPL-3.0 (recorded in PROVENANCE.md). The
`@MonotonicNonNull` Checker Framework annotation in FfmpegLibrary was dropped to avoid a build
dependency. Only arm64-v8a is built now — add ABIs in the script if needed.

**Resume markers.** `PlaybackPositions` (SharedPreferences `playback_positions`, key
`storageId|/fs/path`) saves the position (≥15 s, not within 30 s of the end) on pause, on leaving
PlayerScreen and on `STATE_ENDED` (clears it). On `STATE_READY` PlayerScreen seeks to a saved
position and shows "Resumed at mm:ss" for 4 s. MediaScreen rows show "· Resume mm:ss" (audio and
video, not images); it recomputes via a `resumeTick` bumped on `ON_RESUME` because the list stays
composed under the player and has no other state change on return.

**Verified on the phone:** `Loaded FfmpegAudioRenderer`, no decoder notice, E-AC3 MKV plays with
audio; position saved (24 535 ms), reopen resumed at 24 544 ms with "Resumed at 0:24"; Video list
row went from "Resume 0:24" to "Resume 0:43" after an 18 s watch.

## Open questions

1. **Sync semantics.** `SyncPlanner` supports UPLOAD / DOWNLOAD / TWO_WAY, and defaults to *not*
   propagating deletes (`propagateDeletes = false`). Which one the product offers by default is
   undecided.
2. **Distribution.** Play (all-files access needs a declaration), F-Droid, or sideload. Decides how
   much SAF has to be supported.
3. **Two-way conflicts.** Currently: keep both, never delete. Needs a UI story.

## 2026-12-14 — first device run (Redmi Note 9 Pro, LineageOS, Android 13 / SDK 33)

`SmbFs` verified end to end against Samba at `192.168.2.60` share `hdd320`, from the phone:
connect, list (27 entries), mkdir, write 34 B to `smoke-<ts>.part`, stat, rename `.part` → `.txt`,
setMtime, read back byte-identical, delete. smbj and Bouncy Castle need no extra setup on Android —
no `NoClassDefFoundError`, nothing R8-related (debug build, no shrinking).

What the run proved, and what it changed:

- **SMB2 index numbers come back as `fileId`** (12845059 in that run). That is what lets the sync
  engine tell a rename from delete+create.
- **Samba honours `setMtime` exactly** (asked `stamp-86400000`, got `stamp-86400000`). So the cheap
  (size, mtime) change detector stands, and the "mtime is unreliable" flag becomes per-share config
  for FAT/coarse-granularity shares only — not something every share needs.
- **Rename-on-an-open-handle works** with `AccessMask.DELETE`, so the `.part` → final commit path is
  usable on this server.
- **Streams are not dispatching for you.** The first run failed at `write` with
  `NetworkOnMainThreadException`: `openWrite` correctly did its own `withContext(IO)`, but the
  `write()` happened after it returned, on Compose's main dispatcher. `readAllBytes`/`writeAllBytes`
  now hop to IO themselves, and the `Fs` contract says a raw stream belongs to the caller and must
  be consumed on an IO thread. Every future viewer path (media3, PdfRenderer) inherits that rule.

The harness that did this is `app/…/ui/SmbTestScreen.kt`, opened by
`adb shell am start -e host … -e share … -e user …`; it touches only `<dir>/smoke-*`. It is
development scaffolding and should not ship in a release build.

## 2026-12-14 — subtitles, and why video no longer goes through the MediaSession

External sibling subtitles (`Name.srt`, `Name.en.srt`, `Name.pt-BR.srt`, `.vtt`) are discovered next
to the video by `externalSubtitles()` and attached as `MediaItem.SubtitleConfiguration`s, read
through the same `sbfs://` data source so they work on SMB/SFTP too. Preferred text languages are
en → el → es → pt → pt-BR. Embedded tracks are picked from the CC menu: named languages first,
unnamed `und` tracks numbered (`Subtitle 1…`).

**A MediaController gets no subtitle cues.** media3 1.11's `MediaSession` has no cue forwarding at
all (no cue/text classes in the session artifact), so `Player.Listener.onCues` never fires on the
controller and a `PlayerView` attached to it draws no captions, even though the text track shows
`isSelected = true`. Found by pausing a frame and diffing screenshots with the English track
selected vs `Off`: identical. Fix: **video plays on a local `ExoPlayer`** built in `PlayerScreen`
(same renderers + `FsUriDataSourceFactory`, released on leaving — video never plays off-screen
anyway), while **audio stays on the `MediaController`/`PlaybackService`** for background playback
and the media notification. No parser error was involved: the external English track was loaded
and selected all along.

**Correction (later same day):** the "439 rows redraw" first recorded here was not captions — in
that test the pause keyevent went to the audio session, the video kept playing, and the diff was
motion. Subtitles on the local ExoPlayer were re-verified properly: `Player.Listener.onCues` fires
with `n=1`, and a paused static frame (two screenshots identical) has ~4140 bright pixels in the
caption band with the English track selected and 0 with subtitles Off. A cue that started before a
seek/resume point is not shown until the next cue starts (standard text-renderer behaviour).

## 2026-12-14 — home-screen shortcuts to files

`HomeShortcut.pinFileShortcut` uses `ShortcutManagerCompat.requestPinShortcut` with
`shortcut_storage`/`shortcut_path` extras; `FileManagerApp` routes those to image/text/pdf/play/
archive, and `MainActivity` handles the extras on create and `onNewIntent`. The single-select
toolbar in the browser has an "Add to home screen" action. On LineageOS' Launcher3 the request puts
up a pin-confirmation overlay first ("Touch & hold the widget…" / Cancel / Add to home screen) —
the shortcut only exists after confirming. Verified on the phone: pin `hello.txt` → confirm → icon
on the home screen → tap → text editor opens the file.

## 2026-12-14 — video gestures, in-app sensor rotation, audio focus

Video (the local-ExoPlayer path) now draws its own control bar (`PlayerView.useController = !video`;
audio keeps the native controller): single tap toggles the controls (auto-hide 4 s while playing),
double tap pauses/resumes, a vertical swipe on the left half changes the **window** brightness
(`WindowManager.LayoutParams.screenBrightness`, reset to `BRIGHTNESS_OVERRIDE_NONE` when the player
is left — the system brightness setting is never touched), on the right half the media volume. A
centre chip shows `Brightness N%` / `Volume N%`. The bar has a Material3 Slider (seek verified
4:17 → 26:49) and play/pause. All verified on the phone in the sensor-rotated landscape.

- Testing note: two `adb shell input tap`s run back-to-back (~50 ms apart) are too fast for
  Compose's double-tap minimum and are ignored; two separate invocations ~120 ms apart register.
- Rotation: while the video PlayerScreen is composed the activity requests
  `SCREEN_ORIENTATION_SENSOR` and restores the activity's base orientation on dispose; the system
  auto-rotate setting is never written. Manifest configChanges extended with
  `screenLayout|smallestScreenSize` so rotation does not recreate the activity/player. An in-player
  "auto rotate" toggle was built and **removed**: switching it off (either UNSPECIFIED or LOCKED)
  made the platform adopt the landscape into the global `user_rotation` lock; simply leaving the
  screen restores cleanly (5/5 trials: player at 90°, `user_rotation` unchanged, back → portrait).
- Audio focus: both the local video ExoPlayer and PlaybackService's ExoPlayer are built with
  `setAudioAttributes(USAGE_MEDIA / CONTENT_TYPE_MOVIE|MUSIC, handleAudioFocus = true)` and
  `setHandleAudioBecomingNoisy(true)`, so a phone call or another player pauses us, a transient
  loss (call) resumes afterwards. Verified AudioFocusManager requested focus and our app is on the
  dumpsys audio focus stack; a real incoming call has not been placed.

## 2026-12-14 — fullscreen video, CC Off fix, photo paging + zoom

- **CC Off was a no-op**: clearing overrides let the preferred-language auto-selection pick English
  straight back (`✓ English` stayed). Off now also sets
  `setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)`; picking a track sets it false + an override.
- **Video is full screen**: no Scaffold top bar and system bars hidden (immersive, transient on an
  edge swipe, restored on leaving). Tapping shows overlay controls — top: back / title / CC, bottom:
  time + Slider + play/pause + **Fill screen**. Fill toggles PlayerView `resizeMode` FIT ↔ ZOOM
  (`RESIZE_MODE_ZOOM`); screenshot check: left bar strip mean 0.0 (FIT) → 66.3 (Fill).
  Controls auto-hide after 4 s while playing; audio keeps the native controller + top bar.
- **Volume swipe** was never broken in the maths: the old top bar swallowed touches over the top
  band. With the full-screen overlay the whole screen is the gesture area (verified 11 → 4 → 11
  starting at y=150).
- **Photo viewer**: `HorizontalPager` over the folder's images sorted by name, reversed so that, as
  the user asked, swipe **left = previous**, **right = next** (verified by the title bar). A swipe
  starting within the system's left edge-back zone (~22dp) closes the viewer — platform gesture, not
  ours. Pinch zoom: 0.5× fit (below fit) … max(8, 2/fit) past 1 bitmap px = 1 screen px, anchored on
  the pinch centroid, offset clamped to the image; paging is disabled while zoomed/panned.
  Double-tap zooms around the tap point (shared transform code): verified on the phone — fit→zoom
  155k px changed, pan without paging, second double-tap restores fit pixel-identically (diff 0).
  Two-finger pinch itself could not be injected from adb (`/dev/input` is root:input).
- Test boxes: photo paging verified on `/sdcard/DCIM/Camera` (30 jpgs); the MKV's single synthetic
  SRT cue spans 1 s–59 min, so resuming at 29:07 shows nothing until the cue is re-reached.

## 2026-12-14 — volume chip shows the real level; photos follow EXIF orientation

- **Volume chip was lying.** The phone's media stream moves in discrete steps (15 here) and the
  chip showed the continuous drag fraction (e.g. "22%") while the real level was 2/15 (13%), so it
  claimed changes that had not happened. `Context.setVolumeFraction()` now returns what
  `AudioManager` really took (the read-back index) and the chip displays that. Verified during a
  slow swipe: chip "Volume 13%" ↔ 3/15, "Volume 40%" ↔ 7/15.
- **Photos sideways.** Camera JPEGs are stored landscape (2688×1512) with EXIF orientation = 90;
  `BitmapFactory` ignores EXIF so portrait shots rendered landscape. `decodeSampled()` now reads
  `android.media.ExifInterface(InputStream)` and applies the orientation with a Matrix (all 8 EXIF
  cases). Verified: the camera photo now fills a portrait band (screenshot bbox w/h ≈ 0.53 instead
  of ~1.78); pagination and double-tap zoom re-verified on it.
- Test note: force-stopping the app while the video screen is in sensor-landscape lets the platform
  adopt `user_rotation=1`; later touch tests need `adb shell settings put system user_rotation 0`
  and a ~2 s wait, otherwise portrait coordinates miss.

## 2026-12-14 — volume did nothing on 5.1 video: DIRECT output ignores STREAM_MUSIC; downmix to stereo

Root cause: the MKV's EAC3 5.1 audio is decoded by the FFmpeg extension to 6-channel PCM, and on
this phone (Redmi Note 9 Pro / joyeuse) AudioTrack routes 6-channel PCM to a **DIRECT output
thread**. That path is not attenuated by the STREAM_MUSIC index: at volume 0 AudioFlinger's dB
table for the DIRECT thread reads `3:-inf` and the HAL logs `out_set_volume 0.0`, yet the HAL's
measured signal power on that thread stayed at −36…−42 dB (audible). The earlier "volume works"
checks only proved the index / HAL call changed — not the audible level. The user was right.

Fix: `playback/AudioRenderersFactory.kt` overrides `DefaultRenderersFactory.buildAudioSink` to
build a `DefaultAudioSink` with `StereoDownmixAudioProcessor` first in `setAudioProcessors(...)`
(the default chain keeps silence-skipping and Sonic). The processor feeds media3's
`ChannelMixingAudioProcessor` with `ChannelMixingMatrix.createForConstantPower(n, 2)` whenever the
decoded PCM has more than 2 channels, and returns `AudioFormat.NOT_SET` (inactive, untouched) for
mono/stereo. Both the video ExoPlayer and `PlaybackService` use the new factory.

Verified: the app's track is now on AudioOut_15 (**MIXER**), 2 channels; stream-3 dB is 0 at vol 15
and `-inf` at 0; measured HAL power drops ~20 dB at vol 8 (−21 dB stream) and returns at 15; the
right-half swipe walks 15 → 8 → 15. Trade-off: 5.1 is downmixed to stereo (phone output is stereo
anyway). A 5.1 track would still bypass volume on devices with the same DIRECT-output bug.

## 2026-12-14 — Apps screen: installed apps with sizes, APK / APK+ backups, in-app installer

- **AppsScreen** (Home → Installed apps): all apps (QUERY_ALL_PACKAGES) with icon, label, package,
  version and APK size (sum of `sourceDir` + `splitSourceDirs`). With usage access
  (`PACKAGE_USAGE_STATS` app-op, granted from Settings → Usage access; the screen shows an "Allow"
  card) rows also show the **total** size via `StorageStatsManager.queryStatsForUid(StorageManager.
  UUID_DEFAULT, uid)`. Search field; sort by name/size; user apps only by default, system-app
  toggle in the top bar.
- **Backups** go to `/sdcard/Download/AppBackups`: "Backup APK" copies the base `sourceDir`;
  "Backup APK+" (only on split apps) writes `<Label> <ver> (<pkg>).apks` — a zip holding `base.apk`
  plus every split file. Verified: 24 MB `.apk`, and a 3.7 MB `.apks` with base.apk +
  split_config.{arm64_v8a,el,en,xxhdpi}.apk (unzip -l). The screen lists backups with an Install button.
- **Installer** (`InstallerScreen`, route `install?storage=&path=`; opened from the browser for
  `.apk`/`.apks`, from the shortcut route, and from the Backups rows): `prepareInstall` copies /
  extracts into `cacheDir/install` and reads label/pkg/version via `getPackageArchiveInfo` for the
  preview; `installPrepared` creates ONE `PackageInstaller` session (per the Session docs a session
  may hold a base + any number of splits), `openWrite(name, 0, len)` per APK, then `commit` with a
  **MUTABLE** PendingIntent broadcast to the **explicit** `InstallResultReceiver`.
  - Gotcha: the first version used `Intent(ACTION).setPackage(pkg)` — that is an implicit broadcast
    and manifest receivers never get it (Android 8+), so the screen sat at "Installing…". Fix:
    `Intent(context, InstallResultReceiver::class.java)`.
  - `STATUS_PENDING_USER_ACTION` → the receiver launches `Intent.EXTRA_INTENT` (the system's
    "Do you want to update this app?" confirmation — unavoidable without root/installer of record);
    the final `STATUS_SUCCESS`/`STATUS_FAILURE` arrives later in the same receiver → "Installed ✓".
  - `REQUEST_INSTALL_PACKAGES`: if `canRequestPackageInstalls()` is false the screen shows an
    "Allow installs" button → `ACTION_MANAGE_UNKNOWN_APP_SOURCES`. (Tested granting via
    `appops set com.nikosm.filemanager REQUEST_INSTALL_PACKAGES allow`.)
  - Verified: `.apks` (Android Developer Verifier, base + 4 splits) → system Update dialog →
    Installed ✓; plain `.apk` (AEC3 Example) → system Update dialog → Play Protect's own
    "App scan recommended" dialog for an unseen app (Scan app → "This app looks safe" → Install) →
    Installed ✓.
- Manifest: QUERY_ALL_PACKAGES, REQUEST_INSTALL_PACKAGES, PACKAGE_USAGE_STATS (tools:ignore) and
  receiver `.apps.InstallResultReceiver` exported=false. `Ftp`-like leftovers: none.

## 2026-12-14 — SFTP on the phone (CT 113 on ziptie), and an Android BC-provider trap

Test server: ziptie CT 113 "sftp" (Debian 13, 192.168.2.36). Chrooted SFTP-only user `sftp` (home
`/files` inside the chroot; `/srv/sftp` root-owned 755, `/srv/sftp/files` sftp-owned), sshd drop-in
`/etc/ssh/sshd_config.d/10-sftp.conf` (`Match User sftp`: ChrootDirectory /srv/sftp, ForceCommand
internal-sftp, PasswordAuthentication yes, PermitTTY no, no forwarding). The password was generated on the
container (kept root-only in /root/sftp-pw.txt; never in the repo) and is saved on the phone in the
app's EncryptedSharedPreferences. Gotcha: `systemctl reload ssh` fails in this LXC ("Cannot bind
any address" on SIGHUP) — `systemctl restart ssh` works.

**Bug found on the phone:** first connect failed with `no such algorithm: X25519 for provider BC`.
sshj 0.50 does curve25519-sha256 (what every modern OpenSSH prefers) via the JCE "BC" provider.
It creates its BouncyCastleProvider reflectively but only calls `Security.addProvider` when the
name "BC" is free — and Android registers its own stripped BC as "BC" (no X25519), so sshj used
that one. Fix: `SftpFs.ensureBundledBouncyCastle()` before creating the SSHClient — if the "BC"
provider is not `org.bouncycastle.jce.provider.BouncyCastleProvider`, remove it and insert the
bundled bcprov-jdk18on 1.87 (now an explicit dependency of core:sftp). The in-process sshd tests
stay green.

Phone-verified against the real server: Add storage (SFTP, 192.168.2.36:22, user sftp) → "Connected
— root lists 1 entries" → root shows `files`, hello.txt opens in the text editor; editing + Save
wrote 11 B, server content matched and no `.part` was left; bg-test.mp4 played over SFTP (local
ExoPlayer, 0:20/0:20, frames rendered); sync pair "sftpsync" (Upload, app-files `sftpsync` →
server `files`) ran: "Planned 1 action(s), transferred 1 file(s), 28 B … Sync complete", and
sync-test.txt was on the server with the same content.

## 2026-12-14 — release build: R8, resource shrinking, signing, no harnesses (v1.0.0)

- **Harness screens out of release.** SmbTestScreen, SyncTestScreen and StreamTestScreen moved from
  `main` to `app/src/debug/java/…/ui/`. A `DevHarness(extras)` composable returns true when it drew
  one: the debug implementation opens them from the shell extras (`-e host/-e share/-e sync/-e stream`),
  the release one (`app/src/release/…/DevHarness.kt`) is `= false`, so the release APK contains none
  of that code. MainActivity is now `if (!DevHarness(extras)) FileManagerApp(…)`.
- **app/build.gradle.kts**: versionCode 2 / versionName 1.0.0; release has `isMinifyEnabled = true`,
  `isShrinkResources = true`, `proguardFiles(proguard-android-optimize.txt, proguard-rules.pro)`;
  `signingConfigs.release` reads keystore.properties at the repo root (storeFile=keystore/release.jks,
  storePassword, keyAlias=filemanager, keyPassword) — gitignored (added keystore.properties to
  .gitignore; *.jks already ignored). Without that file, or with `-PuseDebugSigning`, release falls back
  to the debug key — used to smoke-test the minified APK over the installed debug build without
  losing app data (same signature).
- Release keystore (keytool, RSA 4096, PKCS12, 10000 days, DN `CN=File Manager, O=nikosm, C=GR`,
  SHA-256 `0a075e829f557f3be2897052d3c99a92d5bdc70ec8fac0e73a74f80ca3c975f6`). passwords only in
  keystore.properties / keystore/release.jks (600/700). Back those two files up: losing them means
  a new signature and an uninstall to update.
- **proguard-rules.pro** and why each rule exists:
  - `-keep class androidx.media3.decoder.ffmpeg.**` — DefaultRenderersFactory loads FfmpegAudioRenderer
    / FfmpegVideoRenderer by class name; JNI bound by name. Release log shows "Loaded FfmpegAudioRenderer".
  - `-keep class org.bouncycastle.jce.provider.BouncyCastleProvider` + `org.bouncycastle.jcajce.provider.**`
    and `jce.provider.**` — sshj instantiates BC by name and the JCA looks up X25519 etc. by name.
    SFTP in the release build works (X25519 KEX).
  - `-keep class androidx.work.impl.WorkDatabase_Impl` + RoomDatabase subclasses' `<init>()` — R8
    renamed WorkManager's Room-generated database and the app crashed at startup
    (`NoSuchMethodException: androidx.work.impl.WorkDatabase_Impl.<init>` from InitializationProvider).
  - `-dontwarn` for commons-compress's optional zstd (`com.github.luben.zstd.**`), mbassy's optional
    javax.el, plus the usual javax.naming/security, slf4j, bouncycastle, hierynomus, schmizz warnings.
- Result: app-release.apk **~9.8 MB** (debug was ~87 MB). Smoke test of the minified build on the
  phone: start, Home, Apps screen (backups listed), SFTP zipsftp (root → files → hello.txt in the
  editor → bg-test.mp4 opens in the player), SMB NAS listing — no crash; the `-e host …` harness
  extra now opens the normal app.
- Final APK signed with the release key (apksigner: `CN=File Manager, O=nikosm, C=GR`, SHA-256
  `0a075e82…`), copied to `FileManager-1.0.0-release.apk` in the repo dir (gitignored *.apk).
  Installing it over the debug-signed build needs an uninstall (data such as saved passwords and
  pairs is lost); the phone currently runs the minified debug-signed build.
- Core JVM tests: 50 tests, 0 failures (fs, sync, sftp).

## 2026-12-14 — edit a storage in place; recover from a dead SMB/SFTP session (1.0.1)

- **Edit storage**: Home's storage card now has an Edit button (next to delete) → `AddStorageScreen`
  in edit mode (`addStorage?edit=<id>`): every field prefilled, the password field empty and
  "leave empty to keep the saved password"; Save keeps the same storage id, saves the new values (or
  the old password), evicts the cached FsSessions connection (so a changed host/port/password takes
  effect) and, for SFTP with a changed host/port, forgets the pinned host key. "Test connection"
  uses the typed password or the saved one. Verified on the test phone: rename NAS → NASX →
  open (lists files, saved password still works) → rename back to NAS.
- **"opening the SMB point works the first time but not the second time"**: reproduced with the
  test phone by toggling Wi-Fi between opens: `Could not read this folder — <class> has already been
  closed`. FsSessions keeps the SmbFs (and SftpFs) cached with its session; when the connection dies
  outside the app (Wi-Fi change, sleep, idle timeout) smbj/sshj never recover and Retry fails forever.
  Fix: `SmbFs.onShare` and `SftpFs.onSftp` now drop the cached session (`reset()`) and retry the call
  once on a fresh connection when the failure is not a protocol error (SMBApiException/SFTPException
  and FsException are real results and are never retried); `ensureDir` on SFTP goes through onSftp so
  it retries too. Verified: NAS → Home → Wi-Fi off/on → NAS lists the share again.
- Release APK 1.0.1 (versionCode 3), FileManager-1.0.1-release.apk; core tests green.

## 2026-12-14 — 12-channel (Atmos 7.1.4) PCM made playback fail; own downmix matrix (1.0.2)

On the daily driver (HyperOS / Android 16, Redmi Note 13 Pro) the 12.12.12 S01E01 MKV failed with
`ERROR_CODE_UNSPECIFIED: Unexpected runtime error`; logcat showed the cause:
`java.lang.UnsupportedOperationException: Default constant power channel mixing coefficients for
12->2 are not implemented.` That phone has a Dolby E-AC3 decoder (`c2.dolby.eac3.decoder`) which
decodes the Atmos JOC track to **12-channel PCM** (7.1.4) — unlike the test Redmi, whose FFmpeg
decoder gives 6 channels (5.1). Our StereoDownmixAudioProcessor called media3's
`ChannelMixingMatrix.createForConstantPower(n, 2)`, which only implements n = 1..6.

While checking the media3 source: its stereo coefficient tables are written "left row, right row"
(output-major) but `getMixingCoefficient(input, output)` reads `input * outputCount + output`
(row-major), so the 5.1/6→2 mix was transposed too (centre only on the left). Same in media3 main.

Fix: `stereoDownmixMatrix(n)` in playback/AudioRenderersFactory.kt builds the raw row-major matrix
itself (FL→L, FR→R, centre 0.7071 both, LFE 0.5 both, surrounds alternating 0.7071, heights 0.5;
layouts 3,4,5,6,7,8 and 12 (7.1.4 = 7.1 + TFL TFR TBL TBR), unknown counts alternate channels).
Verified on the daily driver with 1.0.2 (installed over adb — Install-via-USB is enabled now):
the same episode plays — AudioTrack 48000 Hz / 2 ch active, frames changing, no playback error.
Version 1.0.2 / code 4; APK FileManager-1.0.2-release.apk.

## 2026-12-14 — browser tabs + copy/paste between storages (1.0.3); two smbj 0.15 bugs

**Tabs.** `ui/BrowserTabs.kt`: `BrowserTabs` (remembered in FileManagerApp, survives navigating to
viewers but not process death) holds a list of (id, storageId, path) and one active id. Home's
storage cards call `tabs.open(id)` (reuses that storage's tab or adds one, at root); launcher
shortcuts open the parent folder in a tab. The nav route is now plain `browse` reading the active
tab. The tab strip (chip per tab labelled with the folder name, or the storage name at root; a
close button; "+" opens a picker of local, app files, volumes and saved storages) is passed to
BrowserScreen as a `tabStrip` slot rendered above the TopAppBar. The topBar Column takes
statusBarsPadding and the TopAppBar keeps only horizontal insets — without that the strip was drawn
under the status bar and "+" was untappable. Selection clears on folder/tab change; the filter
resets on a tab switch.

**Clipboard + copier.** `data/FileTransfer.kt`: `FileClipboard` is an in-memory list of
(storageId, path) shared by all tabs. The selection toolbar has Copy; the normal toolbar shows
"Paste N" while the clipboard is non-empty. `FileCopier` runs on its own scope (survives tab
switches and going back), resolves both sides through FsFactory (local ↔ SMB ↔ SFTP ↔ OTG),
pre-measures total bytes with listRecursive, copies folder trees through openRead/openWrite
(64 KB buffer, progress throttled to ~120 ms), writes "name.part" beside the target and renames it
into place (same commit rule as sync), removes the .part on failure, carries mtime over with
setMtime, refuses to copy a folder into itself, and uniquifies a taken name to "name (2).ext".
Progress banner above the list ("Copying X — done / total" + bar); on completion the listing
refreshes and the snackbar says "Copied N files (…)" (or the first failure). clear() must come
after showSnackbar: clearing changes the effect key and would cancel the message.
Not done yet: move/cut, cancel, overwrite choice — a taken name is always uniquified.

**Two pre-existing SmbFs bugs (smbj 0.15.0) found while verifying against Samba 4.22 on ziptie.**

- `DiskShare.list()` routes through smbj's client-side directory-lease cache when the server
  negotiates directory leasing (Samba 4.22 does); our own writes never invalidate it, so a folder
  just created or pasted did not appear in any listing (even after Refresh) until reconnecting.
  SmbFs.list now uses `listFresh`: openDirectory(FILE_LIST_DIRECTORY|FILE_READ_ATTRIBUTES|
  FILE_READ_EA, share ALL, FILE_OPEN) + dir.list(FileIdBothDirectoryInformation, "*") +
  closeSilently — the non-leased branch of DiskShare.list. For the same reason
  DiskShare.rmdir(path, true) (which enumerates via the leased list and keeps a cached directory
  handle open) left the top folder behind and made retries fail on a stale listing; SmbFs.delete
  now recurses itself with listFresh + rm / rmdir(remote, false).
- smbj's FileInputStream.close() and FileOutputStream.close() do not close the SMB File handle:
  every openRead/openWrite leaked an open handle until the whole session ended. A file copied in
  the session could not be deleted (the delete stayed pending until the app was killed) and its
  mtime only settled at session end. SmbFs wraps both streams in ClosingInputStream /
  ClosingOutputStream whose close() closes the File handle too (OffsetOutputStream already did).

Verified on the test Redmi (storage NAS = Samba 192.168.2.60 / hdd320 = ziptie /mnt/pve/hdd320):
local→SMB file copy; SMB→local copy (byte-identical, existing name became "hello (2).txt");
folder copy with a subfolder visible in-app; listing updates immediately after New folder and after
Paste; immediate file delete and recursive folder delete, checked server-side over ssh with the
app's session still open. Artifacts cleaned up. 50 core JVM tests green. Version 1.0.3 / code 5,
FileManager-1.0.3-release.apk (~9.9 MB).

## 2026-12-14 — Cut in the selection toolbar: Paste moves (1.0.4)

`FileClipboard.cut` (mutableState, reset by clear()) marks the clipboard as cut vs copy.
Selection toolbar now has Copy and Cut (ContentCut) next to Delete; the snackbar says
"Cut N item(s) — switch tab and Paste to move". Cut items are dimmed (alpha 0.4) in list and grid
in their own tab. Paste calls `FileCopier.start(..., move = FileClipboard.cut)`.

A move is a **copy followed by deleting the source entry** once every file of the entry has been
copied and renamed into place — never a rename shortcut, so it works across storages
(local ↔ SMB ↔ SFTP ↔ OTG) and a failed copy never loses the source. Errors deleting the source
are reported ("copied, but the original could not be removed (…)"). Moving an entry into the
folder it already is in is skipped (nothing to do, clipboard kept) and reported as
"Nothing to move — already in this folder". A fully successful move empties the clipboard
(`CopyProgress.clearClip`; the browser applies it before showing the snackbar); messages say
"Moved N files (…)" / "Move failed: …". Partial moves keep the clipboard.

Verified on the test Redmi: local Download → NAS filemanager-test (Cut, Paste) → "Moved 1 file
(39 B)", file on NAS, local source gone, Paste button gone; then NAS → Download the same way →
hello.txt back at /sdcard/Download with mtime 13:55 preserved, server folder back to its 3 files;
same-folder cut→paste shows "Nothing to move — already in this folder" without duplicating.
Still not done: cancel mid-move, overwrite prompt (always uniquifies), clipboard not persisted.
Version 1.0.4 / code 6; FileManager-1.0.4-release.apk (1.0.3 APK removed).

## 2026-12-14 — system Back climbs one folder at a time (1.0.5)

User: "when i'm inside a sub dir it takes me to the main screen, can you make it taking me on the
previous folder?" Cause: the browser keeps the current folder in tab state, not in the nav
back stack, so the system Back only hit the browser's single BackHandler (which handled selection
and otherwise fell through to NavHost → Home). BrowserScreen now has one BackHandler for every
state: selection → clear it; else `path.parent != null` → `onNavigate(parent)`; else `onExit()`
(NavHost pop → Home). The top-bar arrow already did the same, so both agree now; dialogs (New
folder / Delete / picker) still consume Back themselves. Verified on test Redmi (Download/test/sub):
Back 1→test, 2→Download, 3→Internal storage root, 4→Home. Version 1.0.5 / code 7;
FileManager-1.0.5-release.apk (1.0.4 APK removed).

## 2026-12-14 — Share via the system share sheet (1.0.6)

Selection toolbar gets a Share button (Icons.Filled.Share), for single and multiple selection.
Because six icons squeezed the "1 selected" title into two lines, the single-selection extras
Open with and Add to home screen moved into an overflow (MoreVert) dropdown; the toolbar is now
Share · Copy · Cut · Delete · More (More only for a single selection).

`ui/Share.kt`: `launchShare(context, storageId, paths): Result<Int>` — same rules as Open with:
a local file (localFileFor) is shared in place via FileProvider as a content:// URI, no copy;
a remote file (SMB/SFTP) is copied to `cacheDir/share/<name>` first (the receiving app cannot read
our Fs). One file → ACTION_SEND (EXTRA_STREAM + setType(mime)); several → ACTION_SEND_MULTIPLE
with an ArrayList of URIs, type = the common mime or "*/*". Read grants travel through ClipData
(newRawUri + items) plus FLAG_GRANT_READ_URI_PERMISSION. Name collisions inside one share become
"name (2).ext" (and are copied rather than using localFileFor). Folders are skipped with a
snackbar ("… folder(s) skipped — only files can be shared"; all folders → "Folders cannot be
shared"). `res/xml/file_paths.xml` gained `<cache-path name="share" path="share/" />`;
`clearShareCache()` is called in MainActivity.onCreate beside clearOpenWithCache.
Still: folders cannot be shared; big remote files are copied to cache first (no streaming share).

Verified on test Redmi (b63): hello.txt in Download → Share → chooser (hello.txt title, targets
incl. Quick Share/Telegram/VLC/Bluetooth/File Manager +); NAS filemanager-test video.mp4 (1.9 MB,
SMB) → Share → chooser; cache/share/video.mp4 = 2,013,992 B; picking a target (TikTok composer)
loaded the shared video from the content URI, Back went straight back to the app. Version 1.0.6 / code 8;
FileManager-1.0.6-release.apk (1.0.5 APK removed).

## 2026-12-14 — per-entry popup menu, compact Home bar, folder bookmarks (debug only, no release)

User: move the file options into a popup on the file (copy/cut/delete/share) leaving the top bar for
sort/view; fix the huge empty space above the files on Home; add bookmarks for folders/network
locations; do not build a release, test on the Redmi.

- `ui/BrowserScreen.kt`: long-press on an entry no longer enters selection mode; it opens
  `EntryActionMenu` (DropdownMenu anchored to the row/cell, list and grid): Open with (files),
  Share (files), Copy, Cut, Delete, then a divider, Select, Add to home screen. Share/Copy/Cut now
  have local helpers (`shareChosen`, `copyChosen(chosen, cut)`, `openWithEntry`, `addHomeEntry`).
  The top bar only becomes the selection toolbar through "Select" (multi-select kept for bulk
  actions, unchanged toolbar). Delete uses `pendingDelete: List<FsPath>?` (from the menu: one path;
  from selection: all); dialog and loop unchanged otherwise.
- `ui/HomeScreen.kt`: LargeTopAppBar → TopAppBar ("Files") — the expanded large bar was the huge
  empty gap above "On this device" (content moved up ~240 px on the Redmi). New "Bookmarks" section
  before "Storages": card per bookmark (Bookmark icon, name, "location:path", trash button), hint
  when empty. Tapping calls `onOpenBookmark` → `tabs.open(storageId, path)` + navigate("browse").
- Bookmarks are stored in `app.db` (DB version 3, table `bookmark(id, name, storage_id, path)` with
  path as `FsPath.toString()` i.e. "/a/b"); `Bookmark` model in Models.kt; AppStore
  bookmarks()/addBookmark()/deleteBookmark(); deleteStorage also removes its bookmarks.
  In the browser the ⋮ (Sort) menu gained "Bookmark this folder" / "Remove bookmark" for the
  current tab's storage+path (name = folder name, or the storage name at root).
- Verified on test Redmi (debug b64, no release built): Home title compact, Bookmarks section with
  hint; Download bookmarked from ⋮ (snackbar "Bookmarked this folder"), shows on Home as
  "Download · Internal storage:/Download"; tapping opens Download; NAS filemanager-test bookmarked
  too (NAS:/filemanager-test) and opens it; Remove bookmark on Home works; bookmark survives
  force-stop/relaunch; long-press hello.txt shows the popup (Open with, Share, Copy, Cut, Delete,
  Select, Add to home screen) with the top bar unchanged; Copy → Paste created hello (2).txt;
  Delete from the popup removed it; Select enters the selection toolbar and Back clears it.
  Version still 1.0.6 (no release APK built this time, per request).

## 2026-12-14 — entry gestures: hold icon = multi-select, hold name = menu (debug only)

User: "tapping and holding the file icon enables the multi selection, tapping on name enables the
menu you wrote." Confirmed via ask_user: hold icon → multi-select (then taps toggle), hold name /
text → the popup menu, plain tap anywhere still opens the file/folder.

- `ListEntry` / `GridEntry` in BrowserScreen take `onLongSelect` and `onLongMenu` instead of one
  onLongClick. Outer Row/Column is plain `clickable(onClick)`; the icon sits in a Box
  (40 dp list / 48 dp grid) with `combinedClickable(onClick, onLongClick = onLongSelect)`; the
  name (and in list also the details line) is `combinedClickable(onClick, onLongClick = onLongMenu)`.
  Call sites: `onLongSelect = { if (selected.isEmpty()) selected = setOf(entry.path) else toggle(entry) }`,
  `onLongMenu = { menuPath = entry.path }`.
- Verified Redmi (debug b65, list + grid): hold icon → "1 selected" + selection toolbar; hold name
  → popup (Open with, Share, Copy, Cut, Delete, Select, Add to home screen); plain tap on name
  still opens hello.txt in the text editor. List layout restored afterwards. No release built.

## 2026-12-14 — thumbnails, Trash can, media/Home menus, About (debug only)

User: photos/videos bring thumbnails (keep mini icons in a .folder or db); add a trash can; enable
the same menu (copy/paste etc) in main screen / photos and videos; add an About somewhere with
"first your name and mine second".

- **Thumbnails** (`ui/Thumbs.kt`): cached 256 px JPEGs in `filesDir/thumbs/<storage>/<sha256>.jpg`
  (hash of storageId + path + size + mtime), 128-entry LruCache in memory. Images: downsample while
  decoding via Fs stream, EXIF rotation (applyExifOrientation in ImageViewerScreen made non-private).
  Videos: MediaMetadataRetriever over `FsMediaDataSource` (256 KiB block cache, `fs.openRead(path,
  offset)`), works for SMB/SFTP without copying the file. Failure → null → plain kind icon.
  `rememberThumb(context, storageId, path, size, mtime)` produceState. Used by BrowserScreen's new
  `EntryGlyph` (list 38dp, grid 48dp) and MediaScreen's MediaRow (44dp).
- **Trash can** (`data/Trash.kt`, TrashEntry, AppStore DB v4 `trash` table, `Prefs.useTrash` default
  on, toggle "Move deleted items to Trash" in the browser ⋮ menu): Move = copy into
  `filesDir/trash/<uuid>` (dirs recursively via Fs) then delete original, DB row keeps name,
  storage, original path, size, date. Restore copies back to the original folder (uniquifies name
  if taken, "Restored X as Y"), Delete forever removes the copy, Empty trash clears all.
  Browser and MediaScreen delete dialogs: "Move N item(s) to Trash?" with Delete forever /
  Move to Trash (or plain Delete when the pref is off). `ui/TrashScreen.kt` via the Home top-bar
  Trash icon (Icons.Filled.DeleteSweep), route "trash"; `storageLabel()` helper in StorageLabel.kt.
- **MediaScreen** rewritten: hold icon starts multi-selection, hold name opens the entry popup
  (Open with, Share, Copy, Cut, Delete, Select, Add to home screen), selection toolbar (Share/Copy/
  Cut/Delete), Back clears selection / leaves, Copy/Cut fill the shared FileClipboard so a browser
  tab's Paste picks the item up, delete is trash-aware, rows show thumbnails.
- **HomeScreen**: TopAppBar actions Trash (DeleteSweep) and About (Info). Long-press any card
  (`combinedClickable`) opens an AlertDialog menu: Internal storage / App files / volumes → Open ·
  Paste here (or "Move here (Paste)" when cut) · …; saved storage → Open · Paste here · Edit storage
  · Delete storage; bookmark → Open · Remove bookmark; sync pair → Open · Delete sync pair.
  Paste here starts FileCopier into the storage root; Home has a snackbar host and the same
  LaunchedEffect(copyState) completion handling as the browser.
- **About** (Home top bar Info): "File Manager", version from packageManager, GPL-3.0 line,
  "Made by" with **Claude** first and **Nikos** second.
- Bugs hit: `return` inside non-inline `withContext {}` / `scope.launch {}` lambdas (use
  `return@withContext` / `return@launch`); `FileCopier`/Trash helpers must `reload++` BEFORE a
  suspending `snack.showSnackbar` (otherwise the list refreshed only after the snackbar closed).
- Verified Redmi debug b68 (no release built, version still 1.0.6): About dialog (Claude then
  Nikos); thumbs JPEGs in files/thumbs/local (14) and files/thumbs/<NAS-id> for SMB video.mp4;
  Trash: cut flow copy→paste hello (2).txt → Delete → "Move 1 item to Trash?" → Move to Trash →
  file in files/trash/<uuid>, listing updates immediately; Home → Trash shows name + origin + size
  + date → Restore → file back at /sdcard/Download (39 B) and Trash empty; re-trash → Delete
  forever → Trash is empty; Photos screen: hold name → popup, hold icon → "1 selected" toolbar,
  Copy from Photos → Home → Download bookmark → Paste → test-image (2).png (52.4 KB), trashed and
  Empty trash confirmed; Home long-press: Download bookmark → Open / Remove bookmark; NAS card →
  Open / Paste here / Edit storage / Delete storage. No crashes in logcat.

## 2026-12-14 — Rename, session persistence, incoming share, remote delete, details, media sort/albums, launcher shortcuts (debug only)

User decisions on the suggestion list: Rename yes; "Copy/transfer UX" explained (keep both/replace/skip
dialog, cancel on the progress banner, foreground-service transfer) — deferred; persistence yes;
remote storages delete permanently (no Trash); incoming share + archive opener yes; host-key
warning yes; global search (local + configured storages) yes — deferred; details yes; sort/filter/
album on Photos/Videos yes; sync polish yes but in a new dedicated section with settings — deferred;
launcher shortcuts yes; unified media over remote no (latency); workspace tabs yes (session restore);
app lock no.

- **Rename**: EntryActionMenu (browser + media) and MediaScreen menu got Rename (Icons.Filled.Edit)
  + Details (Info). BrowserScreen `renameTarget` dialog (prefilled name) → `fs.rename(from,
  parent.child(new), replace = false)`; MediaScreen renames via FsFactory.resolve. Failure →
  snackbar "Could not rename: …".
- **Details**: `ui/PropertiesDialog.kt` — PropertiesDialog(context, storageId, path, onDismiss):
  Name, Location (label:path), Type (MIME), Size (files: formatBytes; folders: listRecursive file
  count + total, "Measuring…" until ready), Modified, backend Id.
- **Remote storages have no Trash**: `BrowserScreen.canTrash = useTrash && (LOCAL || APP_FILES ||
  volume:)`; delete dialog for remote: "Delete N item(s)?" / "Remote storages have no Trash, so
  this cannot be undone." with a single Delete button → deletePermanently. MediaScreen:
  `canTrash = useTrash && targets.all { isLocalStorageId(...) }` (`isLocalStorageId` in
  StorageLabel.kt).
- **Session persistence** (`data/SessionStore.kt`, SharedPreferences "session", JSON state
  {tabs:[{s,p}], active, clip:[{s,p}], cut}): FileManagerApp restores tabs (BrowserTabs.restore —
  new method) + clipboard (FileClipboard.put(..., cut)) once on start; startDestination = "browse"
  if tabs were restored else "home"; every change to tabs/active/clipboard saved via LaunchedEffect
  on snapshots. leaveBrowser = popBackStack() else navigate("home") (browse can now be the start
  destination; used for onExit and when the last tab closes). Verified: Copy hello.txt → force-stop
  → relaunch opened on the Download tab with Paste 1 restored.
- **Incoming share / archive opener** (`ui/Incoming.kt`, MainActivity, manifest): MainActivity gets
  SEND + SEND_MULTIPLE (*/*) and VIEW (content/file + zip/x-zip-compressed/x-tar/gzip/x-gzip/
  x-7z-compressed/x-rar-compressed) intent filters; incomingFrom(intent) → Incoming(uris, archive);
  MainActivity passes it to FileManagerApp (openAsFolder extra for directory shortcuts too);
  onNewIntent = setIntent + recreate. SEND → saved with saveIncoming(context, uris, storageId,
  dir) into the last active tab's folder (or local Download): name from OpenableColumns.DISPLAY_NAME
  or lastPathSegment, uniquified "name (2).ext", .part + rename; Toast "Saved N file(s) to X";
  navigates to browse at that folder. VIEW archive → copyIncomingArchive to app-files
  incoming/<name> then navigate archive?storage=appfiles&path=… Verified via am start: SEND
  test-image.png → test-image (2).png in Download; VIEW slip.zip → ArchiveScreen listing
  ../escape.txt + ok.txt.
- **Launcher shortcuts**: `updateBookmarkShortcuts(context, bookmarks)` in HomeShortcut.kt —
  ShortcutManagerCompat.setDynamicShortcuts with up to min(max-1, 4) bookmarks (intent extras
  shortcut_storage/shortcut_path/shortcut_dir=true); HomeScreen LaunchedEffect(bookmarks) calls it.
  FileManagerApp shortcut effect: `tabs.open(openStorage, if (openAsFolder) p else p.parent)`.
- **MediaScreen sort & albums**: MediaSort enum (Newest first, Oldest first, Largest first, Name
  A–Z); album filter from MediaItem.bucket (FilterList button → All albums + bucket names); shown =
  filter + sort; empty text "Nothing in \"album\"". Verified Photos: Sort menu items, picked
  Largest first; Album menu All albums/Download/Screenshots/Viber.
- **Host-key warning**: `HostKeyChangedException` in core:sftp HostKeyTrust.kt (IOException
  "HOST_KEY_CHANGED: the server's host key changed"); SftpFs client() sets keyRejected when
  hostKeys.verify returns false and wraps the failure in
  FsException.Other(…, HostKeyChangedException). BrowserScreen error panel: if error contains
  HOST_KEY_CHANGED → "This server's host key changed" + explanation + "Trust the new key" button
  (PinnedHostKeys.forget + FsSessions.evict + reload) + Retry. (Not exercised on a live mismatch.)
- Gotchas: MainActivity already had onNewIntent (setIntent+recreate) — don't add a second; duplicate
  FsSessions import in BrowserScreen; EntryActionMenu call-site lines are at 36-space indent.
  Verified on test Redmi b73: Details dialog rows, Rename hello.txt→hello.txt_r→back with on-disk
  check (keyboard shifts the dialog; tap Rename button after dumping), NAS delete dialog wording
  (cancelled, server untouched), leaveBrowser from restored browse root → Home, no logcat crashes.
  Not done from this round: global search, sync section/settings, copy conflict/cancel/foreground
  service, workspace tab naming.

## 2026-12-14 — Copy/transfer UX: Cancel + Hide + background notification; global search (debug b75)

User: Copy/transfer UX = add a "cancel" and a "hide" so it runs in the background with a "running"
icon in the notification area; trash on remote fs = skipped (permanent delete, already done);
global search = agreed (local + remote).

- **TransferService** (`transfer/TransferService.kt`, foregroundServiceType="dataSync",
  FOREGROUND_SERVICE_DATA_SYNC permission added to the manifest; POST_NOTIFICATIONS was already
  declared and is now requested at startup on API 33+ via ActivityResultContracts in MainActivity):
  FileCopier.start() calls TransferService.start(app) → ContextCompat.startForegroundService;
  ServiceCompat.startForeground with type DATA_SYNC. The service collects FileCopier.state and
  mirrors it into notification id 4101, channel "transfers" (IMPORTANCE_LOW, silent, onlyAlertOnce):
  title "Copying/Moving <name>", text "done / total (pct%)", setProgress(100, pct, unknown when
  total == 0), ongoing, a "Cancel" action (PendingIntent.getService → ACTION_CANCEL →
  FileCopier.cancel()) and tap → MainActivity (SINGLE_TOP|CLEAR_TOP). On a finished state the
  notification becomes the summary (finished text, autoCancel, non-ongoing) and the service calls
  stopForeground(STOP_FOREGROUND_DETACH) + stopSelf(); on state == null (UI cleared after the
  snackbar) it stopForeground(REMOVE). Small icon res/drawable/ic_transfer.xml.
- **FileCopier**: `hidden: StateFlow<Boolean>` + `hide()` (banner hidden, copy continues; reset on
  start/clear); `cancel()` → job.cancel(); cancellation sets a finished state "Copy/Move cancelled"
  (failed=true) and rethrows; copyTree calls currentCoroutineContext().ensureActive() per buffer
  read and per directory child so a big file stops promptly; the .part cleanup on failure now runs
  in withContext(NonCancellable) (a cancelled coroutine's suspend delete would throw immediately).
  clear() also cancels the notification (TransferService.cancelNotification).
- **BrowserScreen progress banner**: shows only when !FileCopier.hidden; while running two text
  buttons Hide (FileCopier.hide) and Cancel (FileCopier.cancel).
- **SearchScreen** (`ui/SearchScreen.kt`, route "search", Home TopAppBar Search icon before Trash):
  OutlinedTextField in the TopAppBar; 350 ms debounce; the query runs concurrently over Internal
  storage, App files, removable volumes and every saved storage (FsFactory.resolve). searchWalk:
  BFS up to depth 8, 100 hits per storage, skips hidden folders unless the query starts with '.';
  each storage is wrapped in withTimeoutOrNull(20_000); status line per storage
  ("searching… / N found / N+ (timed out) / no matches / not available / error: …"), results
  stream into a LazyColumn (name + "Storage:/path"), Stop button and Back cancel (activeJob).
  Tapping a hit opens a browser tab at that folder (or the file's parent) via tabs.open + browse.
- Verified on test Redmi b75 (no release built): POST_NOTIFICATIONS granted; copy 200 MB big.bin
  within NAS → banner "Copying big.bin — 11.1 MB / 200.0 MB" with Hide/Cancel, notification
  (id 4101, channel transfers, ongoing, progress) and TransferService isForeground=true; Cancel →
  "Copy cancelled", service gone, server has no big (2).bin/.part left; second run → Hide → banner
  gone → Home button → background copy continued (notification 41.1 MB / 200.0 MB (20%)) and
  finished ("Copied 1 file (200.0 MB)"), service stopped, big (2).bin 209,715,200 B on ziptie with
  mtime preserved; returning showed it in the list and the notification was cleared. Global search
  "video": "Internal storage: 2 found · App files: 1 found · NAS: 1 found · zipsftp: no matches",
  results from App files/NAS/internal, tapping the NAS hit opened NAS filemanager-test. big (2).bin
  removed from ziptie afterwards. No logcat crashes.

## 2026-12-14 — version bump to 1.0.7 (code 9)

All work since 1.0.6 (Rename, Details, session persistence, incoming share/archive opener, remote
permanent delete, host-key warning, media sort+albums, bookmark launcher shortcuts, transfer
Cancel/Hide + TransferService background notification, global search) was debug-tested on the test
Redmi (b73/b75). Release 1.0.7 built from this state: FileManager-1.0.7-release.apk (1.0.6 APK
removed). Remaining: sync section + settings, workspace tab naming, copy conflict dialog.

## Release files live in Releases/

The user keeps release APKs in `/mnt/SSD1TB/Android_File_Manager/Releases/` — stage new builds
there (`Releases/FileManager-X.Y.Z-release.apk`), keep the old versions there, and don't leave a
second copy in the project root.

## 2026-12-15 — Gemini bug report triage and fixes (debug b81, still 1.0.7)

Report items and what was done (all verified by code reading; core tests extended 50 → 58):

1. **One-way sync deleted on the authoritative side** (SyncPlanner): confirmed. UPLOAD + local
   present/remote missing now Uploads (restores the remote copy); DOWNLOAD + remote present/local
   missing now Downloads. Propagate-deletes still works in its direction (UPLOAD: remote present,
   local missing, remote unchanged → DeleteRemote; DOWNLOAD mirror). 4 new planner tests.
2. **Share/Open-with crash on removable volumes**: added `<root-path name="root" path="." />` to
   file_paths.xml (volume paths under /storage/<uuid> are now inside a configured root).
3. **onNewIntent dropped later shares & recreate() tore down playback**: MainActivity no longer
   calls recreate(); it keeps a `mutableStateOf<LaunchRequest?>` (token, shortcut extras, incoming)
   updated in onCreate/onNewIntent; FileManagerApp effects keyed on `launchToken` with
   rememberSaveable handled-token (Long.MIN_VALUE init; onCreate token = intent hashCode, onNewIntent
   = incrementing 1L shl 40 + n). Verified: two ACTION_SENDs in a row → test-image (2).png, then
   test-image (3).png.
4. **SyncExecutor**: `.part` resume now requires a hidden sidecar `.<name>.part.meta` containing
   "<size>:<mtime>" of the source; mismatch/absent → part deleted and full copy (no stitching after
   source edits). isPartial filters .part.meta too. setMtime after rename is runCatching (best
   effort) so the index row is still written when a server refuses it. 3 new executor tests.
5. **Concurrency**: new `SyncGate` (per-pair Mutex, SyncScheduler.kt) used by SyncWorker and the
   PairScreen "Sync now" (which now runs on an app-wide syncScope, not rememberCoroutineScope, and
   opens its own remote Fs via FsFactory.open + closes it); AppStore.deleteStorage also deletes the
   storage's sync_pair rows and cancels their SyncScheduler work. NOTE: FsSessions still shares one
   connection per storage for browse/stream/thumbnail/search — a reset on error can still disturb
   concurrent streams (not fully addressed).
6. **PdfViewerScreen**: onDispose closes the PdfRenderer under synchronized(renderer) (same lock as
   PdfPage rendering); temp copy deleted on cancel/failure.
7. **AppStore/Thumbs**: one SQLite Helper and one EncryptedSharedPreferences per process (companion
   singletons); Thumbs reads small images (≤16 MB) once into memory (decodeImageBytes) instead of
   three stream opens; prune() deletes thumbs > 30 days or beyond 100 MB (throttled 60 s).
8. **Path/name validation**: `isValidEntryName` (Format.kt: non-empty, not "."/"..", no / or \)
   used by browser rename, new-folder enable, media rename; Incoming displayName replaces both
   separators/NUL and rejects "."/".."; AddPairScreen validates local folder (relative, no leading /,
   no \, not root) and remote path (FsPath.of succeeds) with inline errors; ArchiveScreen uses
   uniqueExtractName so extraction of an empty-stem archive or onto existing names never resolves to
   the parent or overwrites.
9. **TextEditorScreen**: verticalScroll + imePadding; failed save deletes <name>.part (NonCancellable);
   Back with unsaved edits asks "Discard changes?" (BackHandler + arrow button).
10. **FileCopier**: if dstFs.list(destDir) fails, names are probed with stat() (pathExists) instead of
    assuming empty; HomeScreen pasteInto says "A transfer is already running…" when busy.
11. **LocalFs.list**: entries whose attributes cannot be read (dangling symlink / vanished) are
    skipped via mapNotNull instead of failing the listing (new LocalFs test).
12. **SmbFs.openRead**: handle closed when skip-to-offset throws.
Lows: BrowserScreen rootLabel via storageLabel (volumes show their label); "Open with" hidden in the
selection More menu for folders; MediaScreen shares across storages in one chooser
(launchShareItems) and rescans MediaStore after local rename/delete/trash; AppsScreen refuses
backup without All-files access; InstallerScreen starts with event=null (no stale InstallBus flash),
tracks granted access on resume with a "Grant all files access" button when fs is null, and
installPrepared deletes cacheDir/install after commit; RemoteDocumentsProvider local modes
w/r/wa/wt/rw/rwt handled and FsProxyFileCallback maps failures to ErrnoException (ENOENT/EACCES/EIO);
HomeScreen MediaTile spacer uses height; PlayerScreen keepScreenOn = video && playing.

Tests: 58 core tests green (4 planner, 3 executor, 1 LocalFs added). Debug b81 installed on test
Redmi; double ACTION_SEND verified; hello.txt opens in editor; no logcat crashes. Release APK not
rebuilt for this round.

## 2026-12-15 — release 1.0.8 (code 10)

Gemini bug-report fixes (commit 718646b: one-way sync delete direction, onNewIntent share handling
without recreate, .part resume marker, setMtime best-effort, SyncGate + app-scope manual sync +
deleteStorage cleans pairs, PDF close lock/temp cleanup, shared AppStore/Thumbs read-once + prune,
name validation everywhere, archive no-overwrite, text editor scroll/part/discard, FileCopier list
fallback, symlink-safe LocalFs, SmbFs skip leak, SAF provider modes/errno, installer/apps fixes,
keepScreenOn) shipped in FileManager-1.0.8-release.apk (Releases/). 58 core tests green.
Also committed: Gradle wrapper update to 9.9.4 (user's IDE), todo.txt added to .gitignore.

## 2026-12-15 — browser: New file/New folder in the ⋮ menu, breadcrumb like the screenshot, no top-bar title (1.0.9, code 11)

User (with screenshot new-view.png = Home icon > Documents > test > test1):
1. While in a folder, the three-dots menu now starts with **New folder** (CreateNewFolder) and **New
   file** (InsertDriveFile), then a divider and the existing sort options / Show hidden / Bookmark /
   Trash toggle. New file opens a dialog prefilled "New file" with the note "An empty text file — no
   extension is added"; Create validates the name (isValidEntryName), refuses an existing file or
   folder, else writes an empty file (openWrite Truncate) and snackbars "Created <name>". The FAB
   stays as New folder.
2. Breadcrumbs restyled: leading Home icon button (→ storage root, content-desc = root label), then
   KeyboardArrowRight chevrons between segments; segments are labelLarge text, ancestors primary
   colour + clickable, the current folder shown as a secondaryContainer pill (at root: Home ›
   <storage name> pill). Horizontally scrollable and auto-scrolled to the end on path change
   (LaunchedEffect(path) { scroll.animateScrollTo(maxValue) }). Material core has no ChevronRight/or
   NoteAdd in our icons jar, so KeyboardArrowRight (AutoMirrored) + InsertDriveFile are used.
3. Top bar title removed: it now only shows "N selected" while selecting; the folder name lives in
   the breadcrumb (the tab chip still shows it too). Back / Paste / Search / layout / Sort(⋮) /
   Refresh unchanged.
Verified on test Redmi (debug b82): root shows Home › Internal storage pill; Download shows Home ›
Download pill; Download/test shows Home › Download › test; tapping Download chip navigates; ⋮ menu
lists New folder, New file, Name ↑…; New file created /sdcard/Download/New file (0 B, snackbar
"Created New file"), artifact removed; New folder opens the dialog; no logcat crashes.

## 2026-12-15 — PDF zoom + printing (1.0.10, code 12)

- **PDF viewer** rewritten (PdfViewerScreen.kt): LazyColumn of pages → HorizontalPager (one page at
  a time) with the photo viewer's gesture model per page — pinch to zoom (min fit 1×, max
  max(4, 2/fit)), double-tap toggles 2.5× around the tap point, pan clamped to the page while
  zoomed; pager swipe disabled while zoomed; zoom resets when another page becomes current. Page
  bitmaps render at renderWidth = min(max(screenWidth*2, 1200), 1400) px (up to 1400 so zooming in
  stays sharp) under synchronized(renderer); double-tap reset returns exactly to the fit view.
  Top bar: file name with a "page / total" subtitle (e.g. "1 / 1") and a Print action.
- **Printing** (ui/Print.kt): system PrintManager dialog (print service or "Save as PDF"):
  `isPrintable(name)` = pdf | image | text; `launchPrint(context, storageId, path)` — PDF streamed
  as-is by FsPdfPrintAdapter (background thread, runBlocking fs.openRead → FileOutputStream(dest fd));
  images decoded via decodeSampled (made `internal`) → one A4 page PDF (PdfDocument, page 595x842,
  margin 36, centred, aspect preserved) via BytesPrintAdapter; text → monospaced 9pt A4 pages
  (Paint.breakText wrapping, tabs → 4 spaces, footer name + "page / total"), same adapter.
  `launchPrintText(context, jobName, read)` for the editor buffer.
- Entry points: PDF viewer top bar Print icon; photo viewer top bar Print icon (current photo);
  text editor top bar Print icon (prints the unsaved buffer); browser entry popup (long-press name)
  "Print" for non-directory pdf/image/text entries; MediaScreen popup "Print" for printable items.
  Failure → Toast or snackbar "Print failed: …".
- Verified on test Redmi (debug b83): test.pdf → viewer shows "test.pdf / 1 / 1", Print icon; page
  contentDescription "Page 1"; double tap → screenshot diff (page fills width, 1,128,337 px changed
  below bar); second double tap → 0 changed px (exact reset). Print in PDF viewer → printspooler
  PrintActivity, "Page 1 of 1", printers Lexmark B2236dw + Save as PDF; Save to PDF → DocumentsUI
  picker → saved a 1002-byte file starting "%PDF-1.4" (landed in Fox/ because the picker row tapped
  was Fox, not Download; deleted). Text editor hello.txt → Print → spooler "Page 1 of 1"; photo
  viewer test-image.png → Print → spooler "Page 1 of 1"; long-press hello.txt popup lists Print.
  No logcat crashes.

## 2026-12-15 — sync pair editor; Home cards lose the trash icons, pair menu gets Edit (1.0.11, code 13)

- AddPairScreen is now the sync pair editor: `AddPairScreen(onDone, editId = null)`. With editId
  it loads store.pair(id), prefills name / storage radios / remote path / local folder / mode /
  propagate deletes, plus the scheduled-sync switch and interval chips (15m 1h 6h 12h 1d — new
  fields, also available when creating). Title "Edit sync pair" vs "New sync pair", button
  "Save changes" vs "Save pair"; the pair keeps its id on save so the sync index and WorkManager
  job stay attached; saving schedules or cancels SyncScheduler to match autoSync. "Pair not found"
  if editId is stale.
- Route: addPair → `addPair?edit={edit}` (navArgument default ""). HomeScreen got
  `onEditPair: (id) -> Unit` → nav.navigate("addPair?edit=$id"). PairScreen got `onEdit` param and
  an Edit (pencil) IconButton in its top bar → same editor; PairScreen reloads `pair` on
  ON_RESUME so returning from the editor shows the saved values.
- Home: removed the DeleteOutline (trash) icon buttons from the bookmark cards (Remove bookmark),
  storage cards (Delete storage) and sync pair cards (Delete pair) — all those actions already
  live in the long-press menu (HomeMenu dialog); the storage Edit pencil stayed. Pair long-press
  menu now: Open · Edit sync pair · Delete sync pair. Removed the DeleteOutline import.
- Verified on test Redmi (debug b84): Home shows no trash icons (only Edit storage on NAS);
  long-press NAS pair → Open / Edit sync pair / Delete sync pair; Edit opens prefilled (Name NAS,
  storage NAS radio, filemanager-test, pairsync, chips, Scheduled sync, Save changes); chose
  Upload + Save → Home shows "pairsync ⇄ NAS:/filemanager-test · upload only"; pair screen Edit
  icon → editor prefilled Upload → Two-way + Save → pair screen shows "Direction: two-way …"
  (resume refresh works); bookmark Download long-press → Open / Remove bookmark still there.
  No logcat crashes. (Test left the NAS pair back at two-way as it was.)

## 1.0.12 — Settings screen, accent/theme, Wi-Fi-only sync, workspace tab names

- Home top bar: the ⓘ About button became a ⋮ (MoreVert, "Menu") DropdownMenu with
  **Settings** · **About**. About still opens the existing dialog; Settings is a new route
  `settings` (`ui/SettingsScreen.kt`, `SettingsScreen(tabs, onBack, onOpenPair)`), HomeScreen got
  `onOpenSettings`.
- Settings sections: **Appearance** — Theme chips System / Light / Dark (`Prefs.themeMode`),
  "Wallpaper colours (Material You)" switch (`Prefs.dynamicColor`, Android 12+ only; disabled with a
  note below), and when it is off an "Accent colour" row of 8 round swatches (Violet #6750A4,
  Blue, Teal, Green, Amber, Red, Pink, Indigo → `Prefs.accentColor`). **Sync** — "Sync only on
  Wi-Fi" switch (`Prefs.syncWifiOnly`; changing it re-schedules every autoSync pair so the
  WorkManager constraint follows; SyncScheduler uses UNMETERED or CONNECTED), plus the list of
  sync pairs (name + "local ⇄ storage:/remote · mode · scheduled") that opens the pair screen.
  **Workspace tabs** — the open tabs with an Edit pencil → tab-name dialog.
  **Files** — Show hidden files, Move deleted items to Trash (the existing Prefs toggles).
- Theme: `ui/theme/Theme.kt` now collects the three Prefs flows; `dark` = mode or
  isSystemInDarkTheme; dynamic schemes when enabled and SDK ≥ S, otherwise `seedScheme(seed, dark)`
  builds light/dark schemes by lerping the seed toward white/black per role (primary,
  containers, secondary, tertiary, surfaceTint; on-colour by luminance). No new dependency.
- Tab names: `BrowseTab.name: String?`, `BrowserTabs.rename(id, name)` (blank → null =
  folder/storage default), `labelOf(tab)` returns name first. Tab chip long-press
  (combinedClickable) opens the "Tab name" AlertDialog (OutlinedTextField, Save / Reset / Cancel).
  Persisted in SessionStore: `Tab.name`, JSON key "n" (only written when set);
  `BrowserTabs.restore` takes `List<Triple<storageId, FsPath, String?>>`,
  FileManagerApp maps name through restore and save. Old sessions without "n" load fine.
- Prefs additions: theme_mode (default "system"), dynamic_color (true), accent_color ("#6750A4"),
  sync_wifi_only (true), with getters and setters that write SharedPreferences + the StateFlow.
- Verified on test Redmi (debug b85): Menu → Settings / About listed; Settings shows all sections
  and both pairs; Dark → theme_mode=dark and dark background sampled; wallpaper colours off →
  swatches appear → Red → accent_color=#B3261E, header rendered red; Wi-Fi-only off →
  sync_wifi_only=false; long-press Download tab chip → dialog → "MyDocs" → chip reads MyDocs,
  session XML has "n":"MyDocs"; force-stop + relaunch restores the MyDocs tab; reset everything
  to defaults (System, dynamic on, wifi_only on, tab name Reset). No crashes.
- Not done in this round: sync settings are global (Wi-Fi-only) rather than a per-pair default
  mode/interval; no custom colour picker beyond the 8 swatches.

## 1.0.13 — sync conflict policy, schedule slider, copy/paste conflict dialog

- **Sync conflict policy** (`core/sync`): `ConflictPolicy { NEWER, KEEP_BOTH, ASK }` on `SyncPair`
  (default KEEP_BOTH, so existing pairs behave as before), stored per pair in `sync_pair.conflict_policy`
  (AppStore DB v5; `PairConfig.conflictPolicy`, `PairsScreen`/`AddPairScreen` chips "Newer wins /
  Keep both / Ask me" with a hint line). `SyncExecutor` Conflict branch now switches on the policy:
  NEWER copies the side with the newer mtime over the other (near-tie within the 2 s planner slack →
  keep both, since nothing distinguishes them), KEEP_BOTH is the old rename+copy-both path (now a local
  `keepBoth()`), ASK changes nothing and reports `SyncReport.unresolved`. New listener callbacks
  `onConflictPending(path)` and `onConflictResolved(path, localWon)`; `onConflict(path, keptAs)` still
  means "kept both under that name". `SyncExecutor.resolve(pair, path, ConflictResolution, index,
  listener)` applies a manual KEEP_LOCAL / KEEP_REMOTE / KEEP_BOTH (same `.part` transfer + index
  snapshot rules) so the pair converges without another sync.
- **Pending conflicts**: DB table `sync_conflict(pair_id, path, detected_at)` (PK pair+path),
  `AppStore.conflicts(pairId)` / `replaceConflicts(pairId, paths: Collection<FsPath>)` /
  `deleteConflict` / `deleteConflictsForPair` (also called from `deletePair`). Both PairScreen's manual
  run and `SyncWorker` call `replaceConflicts(pair.id, report.unresolved)` after a run. PairScreen
  shows "Waiting for your decision (N)" with each path (no leading "/") and Keep local / Keep remote /
  Keep both TextButtons running `SyncExecutor.resolve` on `syncScope` under `SyncGate`; notes show the
  result and the row is removed. Home pair card subtitle appends " · N waiting" when pending > 0.
  ASK is a two-way-policy thing; UPLOAD/DOWNLOAD never plan conflicts.
- **Schedule slider**: `ui/SyncUi.kt` with `INTERVAL_OPTIONS` (15, 30 m, 1, 2, 3, 4, 6, 8, 12, 18 h, 1 d),
  `intervalText`, `IntervalSlider(minutes, onChange)` (discrete Material3 Slider; onChange fires on
  drag end), `ConflictPolicy.label()/hint()`. Replaces the interval FilterChips in both AddPairScreen
  and PairScreen. PairScreen summary line: "On conflict: … · Schedule: every N (or manual only)".
  WorkManager scheduling unchanged (minutes, UNMETERED or CONNECTED per Prefs.syncWifiOnly).
- **Copy/paste conflict dialog**: `FileCopier.start(..., onConflict: CopyConflict = KEEP_BOTH)` with
  `CopyConflict { KEEP_BOTH, REPLACE, SKIP }`. Clash = name already in target (listing, or stat probe
  when the folder could not be listed); SKIP leaves the entry and counts `conflictsSkipped` (reported
  in the finished message; a move with skipped entries keeps the clipboard); REPLACE writes over the
  same name (folder-over-folder tolerated in copyTree: createDirectory failure swallowed when the dst
  exists). BrowserScreen Paste first stats each clip entry in the target folder on IO; if any exist it
  opens the "Already exists" AlertDialog with the names and TextButtons Keep both (number the new
  copy) / Replace existing / Skip existing / Cancel, then starts the copier with that choice.
- Verified on Redmi (debug b86/b87, DB migrated v4→v5 keeping both pairs at KEEP_BOTH):
  slider drag 15 min → 2 h saved & rescheduled (interval_minutes=120), editor chips saved ASK then
  NEWER then restored to KEEP_BOTH and 15 min; ASK end-to-end against NAS:/filemanager-test with a
  test file changed on both sides (local via adb + ziptie shell): Sync now → "waiting 1", files
  untouched, Keep remote → local got remote content & note "Resolved … kept the server copy",
  pending row removed; second conflict Keep both → server copy renamed "(conflict …)" and both sides
  hold both files; NEWER with local newer → note "kept the newer local copy", server file overwritten,
  1 conflict, converges next run. Copy dialog: Paste hello.txt in Download → "Already exists";
  Keep both → hello (2).txt; Skip existing → "Copied 0 files (0 B) · 1 already existed, skipped";
  Replace existing → "Copied 1 file (39 B)", hello.txt mtime updated. Test files & hello (2).txt
  removed; pair left at 15 min / two-way / keep both / scheduled on. 62 core tests green
  (4 new: ASK + manual resolves, manual keep remote & keep both, NEWER local/remote/tie).
- Bug found while testing: `notes = notes + "a" + (if …) + " copy"` added three list elements to
  `List<String>` (chained + on a List); fixed by parenthesising the string
  concatenation. Gotcha: tests that edit both sides within the same millisecond fall inside the 2 s
  mtime slack and look like a one-sided change — set explicit mtimes in conflict tests.
- Not done: conflict count/notifications for background (scheduled) runs beyond SyncStatus text and
  the Home subtitle; no per-file preview in the copy dialog (names + folder only).

## 1.0.14 — visual folder picker for sync pair paths

- New `ui/FolderPicker.kt`:
  - `FolderPickerDialog(title, subtitle, open: suspend () -> Fs, start: FsPath, allowRoot,
    onDismiss, onPicked)`: an AlertDialog that lists only the folders of the current directory
    (`Fs.list` filtered by isDirectory, sorted by name), shows "/" + path, an Up button
    (`Icons.Filled.KeyboardArrowUp`), a "New folder" inline row (name field + Create →
    isValidEntryName + `createDirectory`, then steps into the new folder), a Retry for connect/list
    errors, and "Use this folder" (disabled while loading, on error, or at root when !allowRoot).
    The Fs from `open` is fetched once on Dispatchers.IO and closed on dispose via FsFactory.close.
  - `FolderField(label, value, placeholder, onClick)`: a read-only OutlinedTextField with a
    FolderOpen icon and an overlay Box(matchParentSize + clickable) so a tap anywhere opens the
    picker (a read-only TextField would otherwise swallow the click).
- `AddPairScreen`: the two free-text fields ("Folder on the server", "Local folder") became
  FolderFields; state `picker` (0 none, 1 server, 2 local) selects the dialog at the end of the
  screen. Server picker: `FsFactory.open(context, storage, store.<pw>(id))`, subtitle
  "name (url)", start = current remotePath or root, allowRoot = true; picked path stored as
  `toStr().removePrefix("/")` (root → "", shown as empty with placeholder in the field). Local
  picker: `FsFactory.localRoot(context)` (Android/data/.../files), allowRoot = false (a pair needs a
  subfolder), picked relative path stored in localFolder. Validation rules unchanged.
- Verified on Redmi (debug b88) with a new "picktest" pair on NAS: dialog opens at share root
  listing the real folders (.Trash-1000, filemanager-smoketest, filemanager-test, Files, lost+found,
  MotoGP, Movies…); opening filemanager-test shows "No folders here."; New folder "picktest" created
  it and stepped in, Up returned to /filemanager-test where picktest is listed; Use this folder on
  /filemanager-test/picktest saved as remotePath "filemanager-test/picktest"; local picker listed
  incoming/pairsync/sftpsync/sync-local under /, refused root (Use this folder did nothing), picked
  sync-local; Save pair → Home "sync-local ⇄ NAS:/filemanager-test/picktest · two-way", DB row as
  expected. Re-opened the editor: server picker starts at /filemanager-test/picktest and local
  picker at /sync-local (prefilled start). Deleted the test pair and rmdir'd the remote picktest
  folder; phone back to pairsync (15 min, two-way, KEEP_BOTH, scheduled) and sftpsync.
- Gotcha: the FolderField's value/label did not appear in the uiautomator dump (placeholder-only
  text fields are filtered/merged), so the picker's start path was used to verify the field value.
  Also the harness's heredoc placeholder replace only applies where tok() is called — a tail built
  with plain .replace('@@PW@@', …) left @@S@@ tokens in the file; fixed by re-replacing.
- Release: Releases/FileManager-1.0.14-release.apk 10,111,107 B md5 9e29fcebdca2578616350135bd1d1c1d
  (versionCode 16 / 1.0.14); 62 core tests still green (no core changes this round).

## 1.0.15 — the Main tab: the first tab of the strip is the Home screen

- `BrowserTabStrip(tabs, mainActive = false, onMain: (() -> Unit)? = null, onSelect: (() -> Unit)? = null,
  onCreated: (() -> Unit)? = null)`: a pinned "Main" chip (Home icon + label) is drawn first, before
  the scrollable tabs, whenever `mainActive || onMain != null`. It highlights with
  secondaryContainer when active. Tapping a tab chip / creating a tab from the "+" dialog now also
  invokes onSelect / onCreated so the caller can navigate.
- The tabs row is now a `LazyRow` (was Row + horizontalScroll) with
  `LaunchedEffect(tabs.activeId, tabs.tabs.size) { animateScrollToItem(activeIndex) }` so a newly
  created or selected tab is scrolled into view (with Main pinned first the third tab used to clip
  its close button).
- HomeScreen gets `tabStrip: @Composable () -> Unit = {}`; its Scaffold topBar is now
  `Column(Modifier.statusBarsPadding()) { tabStrip(); TopAppBar(windowInsets = WindowInsets.safeDrawing.only(Horizontal), …) }`
  (same pattern as BrowserScreen, so no double status-bar inset).
- FileManagerApp: `openMain = { if (!nav.popBackStack("home", inclusive = false)) nav.navigate("home") { launchSingleTop = true } }`;
  browse route → `BrowserTabStrip(tabs, onMain = { openMain() })`; home route →
  `BrowserTabStrip(tabs, mainActive = true, onSelect = { nav.navigate("browse") { launchSingleTop = true } },
  onCreated = same)`. No BrowserTabs/SessionStore data change: Main is a virtual pinned tab, not
  stored, and appears even with zero open tabs (fresh start on Home).
- Verified on Redmi (debug b89/b90): browser strip = Main | Internal storage | NAS (+ close, +);
  Main → Home with the strip on top and Main highlighted, "+" from Home → picker → App files →
  created + active + scrolled into view, close → back to previous tab; tab chip from Home → browse.
  Phone left on Home with the two original tabs (local /, NAS /), active local, no crashes.
- Release: Releases/FileManager-1.0.15-release.apk 10,127,491 B md5 5d67c337c6f8b15ad9c5857162c8107c
  (versionCode 17 / 1.0.15); 62 core tests green.

## 1.0.16 — the five review fixes (pending wipe, copy connections, IO→main state, Settings refresh, DB off main)

- **Pending conflicts no longer wiped by an aborted run**: PairScreen's manual run and SyncWorker
  call `store.replaceConflicts(...)` only when `report.aborted == null` (an aborted run has an
  empty unresolved list and says nothing about conflicts).
- **FileCopier private connections**: new `FsFactory.openPrivate(context, store, storageId)` —
  local root (LocalFs, nothing to close) or `FsFactory.open(...)` with the stored credential, never
  the shared FsSessions entry. FileCopier.start builds a private Fs per storage id on demand
  (`fsFor`, cached in a HashMap) for both source entries and the destination, and closes them all
  in a `finally`. The browser/Search/Thumbs keep using FsSessions as before; PairScreen and
  SyncWorker already used private connections.
- **PairScreen UI state written only on main**: `rememberCoroutineScope()` (`uiScope`) plus
  `postNote(line)` / `postProgress(line)` helpers; every SyncListener callback (onAction,
  onProgress, onConflict, onConflictPending, onConflictResolved — both the manual run and
  resolveConflict) now posts through them instead of assigning `notes`/`progress` on the IO thread.
  postProgress checks `running` so a late post cannot revive a stale progress line after the
  finally block. `store.conflicts(pairId)` reloads after runs/resolves moved to Dispatchers.IO.
- **Settings pair list refreshes**: `pairs` and `storages` come from `produceState` keyed on an
  ON_RESUME tick (lifecycle observer) on Dispatchers.IO; the storage name lookup uses the loaded
  storages list instead of `store.storage()` inside `remember`.
- **HomeScreen waiting counts off main / out of composition**: `waitingByPair` is a `produceState`
  keyed on (pairs, resumeTick) querying `store.conflicts(id).size` on IO; the pair card reads the
  map instead of calling the DB each recomposition.
- Verified on Redmi (debug b91): local copy hello.txt → Keep both → hello (2).txt created (then
  deleted); SMB copy video.mp4 in NAS:/filemanager-test → Keep both → video (2).mp4 created via the
  private connection (verified on ziptie, removed); pair screen Sync now → "Planned 0 … Sync
  complete" and last-run line updated (listener state updates work from the background);
  Settings → Sync pairs lists pairsync and sftpsync (async load); Back → Home with pair list; no
  crashes. 62 core tests green.
- Release: Releases/FileManager-1.0.16-release.apk 10,143,875 B md5 9db483f54334f8dc7b35bfed75f86580
  (versionCode 18 / 1.0.16).

## 1.0.17 — Cline/Gemini bug-report triage

Three items were real or worth hardening; the rest were checked and found not to apply.

- **SFTP host-key trust had an insecure default** (real, fixed): `SftpFs`'s `hostKeys` parameter
  defaulted to `HostKeyTrust.Promiscuous`. The app never used the default (FsFactory always passes
  `PinnedHostKeys.get(context)`), but a default that trusts anything is a footgun. The parameter is
  now required — every caller states its trust; the tests pass `HostKeyTrust.Promiscuous` explicitly
  (SftpFsTest.newFs, the two SftpSyncTest constructors). Class KDoc updated.
- **SmbFs share() leak** (claim mostly wrong, hardened anyway): every `Exception` path already
  closed `newClient` and the `when` always threw; only a `Throwable` (Error) could escape with the
  client open. Added `catch (t: Throwable) { runCatching { newClient.close() }; throw t }`.
- **keepBoth rename could pick an occupied name** (claim's impact was wrong — the per-action
  try/catch records a failure instead of aborting the plan — but the collision is real): new
  `SyncExecutor.freeConflictCopy(fs, root, path, stamp)` probes the remote and steps the stamp
  (`…000`, `…001`, …) until `" (conflict <stamp>)"` is free; used by the run's `keepBoth` and by
  `resolve(KEEP_BOTH)`. New test: `a kept conflict copy never picks a name that already exists`
  (fixed clock + pre-existing stale kept copy on both sides) → 63 core tests green.
- **TransferService watcher** (claim wrong: one watcher per instance, launched only while null and
  the scope is cancelled in onDestroy; an active watcher keeps collecting across a stopSelf): added
  a defensive `watching?.cancel()` before relaunching.
- **Not bugs / no change**:
  - POST_NOTIFICATIONS: MainActivity already requests it on start; without it Android hides the
    notification (OS behaviour) — the foreground service still keeps the transfer alive and the
    in-app banner shows progress while the app is visible. There is no API to show the notification
    without the permission.
  - FileCopier directory collisions: the top-level dstName (files AND directories) goes through the
    same `uniqueName` / stat-probe logic; folder-over-folder only merges in the explicit Replace
    case (by design).
  - SyncPlanner slack: not hardcoded — a constructor parameter (`mtimeSlackMillis`) defaulting to
    `DEFAULT_MTIME_SLACK_MILLIS`; the tradeoff is documented in the class KDoc and tests set it.
  - BouncyCastle provider swap: intentional and documented (Android's stripped "BC" lacks X25519;
    the bundled bcprov is installed under that name and proguard keeps it). Verified SFTP still
    connects on the Redmi with pinned host keys after the change.
  - SmbFs reset() logging: cosmetic, no logger in core modules.
- Release: Releases/FileManager-1.0.17-release.apk 10,143,871 B md5 b8350f11687f1c7f4597ced151d314d9
  (versionCode 19 / 1.0.17). Verified on Redmi (debug b92): app launches, SFTP pair "Sync now" →
  Planned 0 / Sync complete (connect + list through PinnedHostKeys), no crashes.

## 1.0.18 — photo swipe follows the Photos list across folders

- The viewer always had a HorizontalPager, but it only paged through images of the same folder
  sorted by name — a photo opened from Photos (a MediaStore list across Download, Viber,
  Screenshots, Camera, …) usually had a single page, so swiping did nothing.
- `ui/ImageViewerScreen.kt`:
  - `data class PhotoRef(storageId, path)` — one page; pages may live in different folders.
  - `object PhotoGallery { @Volatile var items: List<PhotoRef> }` — MediaScreen publishes the
    displayed list (after album filter + current sort) via
    `LaunchedEffect(kind, shown) { if (kind == IMAGE) PhotoGallery.items = shown.map { PhotoRef(...) } }`.
  - `ImageViewerScreen(storageId, path, onBack, fromGallery: Boolean = false)`: when fromGallery and
    the list holds this photo, `galleryPages` (snapshot via remember) is the page set and the
    sibling listing is skipped; otherwise it pages the folder's images as before. Per-page
    `FsFactory.resolve` by `ref.storageId`; missing storage shows "Storage not available" inside the
    page. Title/Print use the current page's ref. Ordering still reversed so swipe-left goes to the
    previous photo and swipe-right to the next one in the displayed order.
  - FileManagerApp: MediaScreen's onOpenImage navigates to `image?...&gallery=1`; route is
    `image?storage={storage}&path={path}&gallery={gallery}` with gallery arg default "0"
    (browser / incoming share → 0 → same-folder paging).
- Verified Redmi debug b93: Photos → test-image.png (Download) → swipe right → Viber
  IMG-c0869a9b…jpg → swipe right → Screenshots Screenshot_20261210-002439_Chrome.png → swipe left →
  back to IMG-c0869a9b… (cross-folder gallery order works both ways). Browser: Internal storage →
  DCIM/Camera → 2026-11-14-20-52-59-225.jpg → swipe right → 2026-11-17-17-49-59-356.jpg (same-folder
  paging intact). Phone left on Home, tabs local / + NAS /. 63 core tests green.
- Release: Releases/FileManager-1.0.18-release.apk 10,143,875 B md5 32ed8f1a264642e35f60d396fefc3851
  (versionCode 20 / 1.0.18).

## 1.0.19 — About: GitHub link + update check; SMB "Find shares"

- **About dialog** (HomeScreen): now also shows the update status, a
  `TextButton("GitHub — source code & releases")` (LocalUriHandler → UpdateChecker.REPO_URL) and,
  when a newer release exists, "Download APK" / "Release page" buttons. New `data/UpdateChecker.kt`:
  sealed `UpdateCheck { UpToDate(current, latest), Available(current, latest, pageUrl, apkUrl),
  Failed(message) }`; `check(context)` GETs
  `api.github.com/repos/nickthegreekk/android-file-manager/releases/latest` (HttpURLConnection,
  8 s timeouts, Accept: application/vnd.github+json, User-Agent AndroidFileManager) on IO, compares
  `compareVersions(tag, versionName)` (numeric dotted, leading v ignored, junk part = 0) and finds
  the first `.apk` asset's browser_download_url. Read-only: it never downloads or installs — the
  buttons open the browser. `currentVersion(context)` = packageInfo.versionName.
- **SMB share discovery** (smbj has no share enumeration): new `core/smb/SmbShares.kt` —
  `SmbShare(name, type, remark)` with `isDisk (type and 0xFF == 0)` / `isHidden (type < 0)`;
  `SmbShares.list(target, password): List<SmbShare>` opens a private SMBClient, connects `IPC$`
  (PipeShare), opens the `srvsvc` named pipe (Impersonation, FILE_READ_DATA|FILE_WRITE_DATA,
  share read/write, FILE_OPEN) and speaks DCE/RPC connection-oriented itself: `buildBindPdu(callId)`
  (SRVSVC 4b324fc8-1670-01d3-1278-5a47bf6ee188 v3.0, NDR32 8a885d04-… v2.0, 72 bytes),
  `checkBindAck` (ptype 0x0c, sec_addr padded, result 0), `buildShareEnumRequest(callId,
  containerRef, resumeRef)` (opnum 15 NetrShareEnum level 1, ServerName NULL, 60 bytes) and
  `parseShareEnumResponse`/`parseShareEnumStub` (Level, tag, container ptr, EntriesRead, Buffer,
  max_count, N× (netname ptr, type, remark ptr), then deferred UTF-16LE strings
  max/offset/actual + NUL trimmed + pad to 4, then TotalEntries, ResumeHandle ptr+value, ErrorCode).
  Wire format verified byte-for-byte against real Samba 4.22.11 PDUs captured with impacket against
  a throwaway smbd (127.0.0.1:14455, isolated /tmp config; production Samba untouched) — 6 new
  unit tests in `core/smb/src/test/.../SmbSharesTest.kt` with the captured bind/bind_ack/request/
  response hex vectors. `core/smb/build.gradle.kts` got `testImplementation(libs.junit)`.
- **AddStorageScreen**: Share field is now in a Row with an OutlinedButton "Find shares" (enabled
  when host, username, port valid; uses `pass.ifEmpty { savedSecret }` so edit mode works without
  retyping the password). Lists disk shares sorted hidden-last, shows remark, tap fills Share.
  Errors and "no shares" show in the result text; typing a share by hand still works.
- Verified on Redmi (debug b94) against the real NAS storage: About → "Up to date — v1.0.18 is the
  latest release", GitHub button opened Chrome; Edit storage NAS → Find shares → dialog
  "Shares on 192.168.2.60" listing hdd320 → picked, field filled, back without saving; no crashes.
- Release: Releases/FileManager-1.0.19-release.apk 10,160,259 B md5 723bad09a6efd7df1e9c983ae18f4336
  sha256 17eb1c34a80f170d1c0a15bd0a9c645f20799ea7d37de33947f327215d3350a6 (versionCode 21 / 1.0.19);
  69 core tests green (63 + 6 SmbShares).
- Gotcha: `pkill -f 'smbd.*smbtest'` over ssh matched its own shell command line and killed the
  tool session; the throwaway smbd did die. Use `ps | grep '[s]mbd ...'` and kill by pid instead.

## 1.0.20 — transfer speed in the progress banner and notification

- `CopyProgress` (data/FileTransfer.kt) gained `speedBytesPerSec: Long = 0L`. `CopyCounters.sample(now)`
  is called from `emit()`: bytes copied since the previous sample (samples at most every 250 ms)
  become an instantaneous rate, smoothed `(speed*2 + inst)/3`; 0 until the first sample. The value
  resets to 0 for a new run (new counters per `FileCopier.start`).
- `ui/Format.kt`: `formatSpeed(bytesPerSec)` = `"${formatBytes(bps)}/s"` or "" when 0/unknown.
- BrowserScreen transfer banner label: "Copying <name> — <done> / <total> · <speed>" (or
  "Copying <name>… · <speed>" before the total is known); the TransferService notification text:
  "<done> / <total> (<pct>%) · <speed>". HomeScreen has no running banner (it only shows the
  finished snackbar), so nothing to change there.
- Verified on Redmi (debug b95): SMB copy of big.bin (200 MiB) inside NAS:/filemanager-test with
  Keep both — banner read "… 10.1 MB / 200.0 MB · 4.5 MB/s", "33.1 MB … · 5.6 MB/s",
  "61.1 MB … · 5.1 MB/s", "173.1 MB … · 5.6 MB/s"; notification (dumpsys) read "87.1 MB / 200.0 MB
  (43%) · 5.5 MB/s" … "180.1 MB / 200.0 MB (90%) · 5.9 MB/s"; copy finished as big (2).bin
  (209,715,200 B, mtime preserved), removed from ziptie afterwards; no crashes.
- Release: Releases/FileManager-1.0.20-release.apk 10,160,259 B md5 1ab55f4d60ecefe58ad5388845931bff
  sha256 cf9f70b9c7ffc968e31cf004fb9ee3310b59d1969681a0260f0d05dc01e54301 (versionCode 22 /
  1.0.20); 69 core tests green.

## 1.0.21 — Compress (zip) in the hold-name menu; two-line transfer banner
- `data/Compressor.kt`: `Compressor.zip(context, storageId, src)` opens a private Fs
  (`FsFactory.openPrivate`) and delegates to `zipOn(fs, src)` (unit-testable): names the archive
  `<base>.zip` (file: name without last extension; folder: its name), uniquely (`<base> (2).zip`…)
  via stat probe; writes `.<archive>.part` and renames (replace=false) into place; `.part` removed
  in finally under NonCancellable; folder entries are relative to the parent ("test/sub/b.txt"),
  empty folder gets a "dir/" entry; ZipEntry.time = mtime; 64 KiB buffer; ensureActive per chunk.
- BrowserScreen: EntryActionMenu got "Compress (zip)" (Icons.Filled.Archive) between Cut and Rename,
  wired in both list and grid call sites to `compressEntry(path)` (screen scope; guards one at a
  time; shows a "Compressing <name>…" banner under the breadcrumbs; reload++ then snackbar
  "Compressed X → X.zip (N files, size)" or "Compress failed: …").
- Transfer banner: while running, line 1 = "Copying <name>" (maxLines 1, ellipsis), line 2 =
  "<done> / <total> · <speed>" (always visible; a long name can no longer hide the speed);
  finished text maxLines 2.
- `app/src/test/java/com/nikosm/filemanager/data/CompressorTest.kt` (first app-module unit test;
  `testImplementation(libs.junit)` added to app/build.gradle.kts): 3 tests — file zip (original kept,
  content equal, no .part), folder zip (entries, nested path, " (2)" name on second run, both
  archives valid), empty folder ("empty/"). All pass via `:app:testDebugUnitTest --tests
  *CompressorTest*`.
- Verified on Redmi (debug b96, after the phone was reconnected): hold video.mp4 name → menu shows
  Compress (zip) → snackbar "Compressed video.mp4 → video.zip (1 file, 1.9 MB)", video.zip in the
  listing, unzip on ziptie: valid, content sha256 equals the original, mtime preserved (removed).
  Local folder Download/test → Compress created "test (2).zip" (existing test.zip untouched),
  entries test/a.txt + test/sub/b.txt, valid (removed). Long-name copy Keep both of
  big (conflict 1797244262091).bin → banner line 1 "Copying big (conflict 1797244262091).bin",
  line 2 "10.1 MB / 200.0 MB · 4.6 MB/s" then "32.1 MB / 200.0 MB · 5.1 MB/s" (visible both polls);
  finished, removed from ziptie. 0 FATAL.
- Release: Releases/FileManager-1.0.21-release.apk 10,160,259 B md5 fd3408e0ece1dbb5fb3382335c38059e
  sha256 f1c4dbb7ae157ed5218dc8ea59279a138aa749f27c60eb1d3b74849852ce0de0 (versionCode 23 /
  1.0.21); 72 tests green (69 core + 3 app CompressorTest).

## 1.0.22 — conflicts with context + notification, shared-storage sync folders, compress selected / extract here, checksums, viewer share/delete, daily update check

- **Conflict context** (core + DB v6): `UnresolvedConflict(path, localSize, localMtimeMillis,
  remoteSize, remoteMtimeMillis)`; `SyncReport.unresolvedInfo` (new field, default empty) filled
  in the ASK branch from the planner's stats (existing `unresolved` kept). AppStore DB v5 → v6:
  `sync_conflict` gets `local_size, local_mtime, remote_size, remote_mtime` (ALTER in onUpgrade <6;
  CONFLICT_TABLE updated for new installs). `PendingConflict` carries the four fields;
  `replaceConflicts(pairId, Collection<UnresolvedConflict>)`; PairScreen + SyncWorker pass
  `report.unresolvedInfo`. PairScreen waiting list shows "Local: 35 B · 16 Dec 16:55" /
  "Server: 29 B · 16 Dec 16:55" under the path (hidden for old zero rows).
- **Conflict notification**: new `data/SyncNotify.kt` — channel "sync_conflicts", id 4300 +
  pairId.hashCode() & 0xFFFF, "Sync needs your decision" + "<pair>: N file(s) waiting — Keep local,
  Keep remote or Keep both", opens MainActivity, auto-cancel; respects POST_NOTIFICATIONS.
  SyncWorker notifies after a non-aborted run (count 0 → clear); PairScreen clears it when the
  pending list becomes empty after a run or a resolve.
- **Shared-storage local sync folders**: `FsFactory.localFolder(context, name)` treats a name
  starting with "/" as a folder under `Environment.getExternalStorageDirectory()` (needs All files
  access), anything else as before under the app's external files dir. New
  `FsFactory.sharedRoot(context)`. AddPairScreen: localFolder with leading "/" is valid and stays
  absolute; local FolderField opens a chooser dialog (App files (private) → picker at localRoot;
  Phone storage → `hasSharedAccess()` ? picker at sharedRoot : "All files access needed" dialog
  with Open settings), both allowRoot=false; picker writes "/…" for phone folders. PairScreen
  "Local folder: Phone storage/Download/x"; Home pair card "Phone/Download/x ⇄ …".
- **Compress selected…**: `Compressor.zip(context, storageId, sources: List<FsPath>,
  archiveName: String? = null)` → `zipManyOn(fs, sources, wantedName)` (zipOn(fs, src) kept):
  multiple files/folders into one archive; name from prompt (strips a trailing .zip, refuses
  empty / "/" / "\" / "." / ".."), default "archive" for several; unique name as before.
  BrowserScreen selection toolbar got Icons.Filled.Archive "Compress" → AlertDialog "Compress N
  items to zip" with "Archive name (.zip is added)" field → clears selection, compressEntries
  runs Compressor.zip and shows the snackbar. Hold-menu "Compress (zip)" still compresses one entry
  with the automatic name. Screen state `compressing` → `busy` (label shown in the banner under the
  breadcrumbs, used by both compress and extract).
- **Extract here**: `extractArchive` in ArchiveScreen.kt made internal; hold-name menu shows
  "Extract here" (Icons.Filled.Unarchive) for files where `isArchive(name)`; `extractEntry(path)`
  runs extractArchive on the browser's fs, reloads, snackbar with its message.
- **Checksums in Details**: new `data/Checksums.kt` — `Checksums.of(fs, path)` streams once and
  returns (SHA-256 hex, MD5 hex). PropertiesDialog (files only) got "Compute checksums" →
  spinner "Hashing the file…" → SHA-256 (chunked 32 chars per line) + MD5, Retry on error.
- **Viewer share/delete**: ImageViewerScreen top bar now Share (launchShare), Print, Delete;
  Delete → AlertDialog ("Move it to the Trash? …" when local & useTrash, else "Delete it
  permanently?") → Trash.move or private-Fs delete; on success removes the page from the pager's
  SnapshotStateList (pages.reversed().toMutableStateList(), pageCount follows ordered.size), moves
  to the remaining page or onBack when empty. PlayerScreen audio top bar got Share.
- **Daily update check**: UpdateChecker now caches the last good answer in SharedPreferences
  "update_check" (tag, page, apk, checked_at); `cached(context)`, `isDue(context)` (24 h),
  `checkIfDue(context)`; `check` saves successful results. HomeScreen runs
  `LaunchedEffect(resumeTick) { UpdateChecker.checkIfDue(context) }` silently; About starts from
  `cached(context)` and refreshes via checkIfDue.
- Tests: SyncExecutorTest ASK test asserts unresolvedInfo sizes (17/19 B) + mtimes; app
  CompressorTest +2 (multi-source named archive; .ZIP not doubled + bad names refused); new
  ChecksumsTest (2: SHA-256/MD5 of "hello", empty file). 69 core + 7 app = 76 green.
- Verified on Redmi (debug b98): DB v5→v6 (user_version 6, new columns, pairs intact);
  update_check.xml written by Home (tag v1.0.21); new pair sharedsync: Phone storage picker at "/",
  Download → New folder synctest → Use this folder → saved local_folder "/Download/synctest", card
  "Phone/Download/synctest ⇄ NAS:/filemanager-sharedtest · two-way"; file placed in
  /sdcard/Download/synctest → Sync now "transferred 1 file(s), 15 B · Sync complete", file on
  ziptie; edited both sides with policy Ask me → "Waiting for your decision (1)", "Local: 35 B ·
  16 Dec 16:55", "Server: 29 B · 16 Dec 16:55", DB row sizes/mtimes; Keep remote resolved, pending
  0; test pair deleted, synctest + filemanager-sharedtest removed. Multi-select a.txt + b.txt →
  toolbar Compress icon → dialog "Compress 2 items to zip" prefilled archive → typed "mypack" →
  "Compressed 2 items → mypack.zip (2 files, 18 B)", entries a.txt/b.txt content correct.
  Hold mypack.zip name → "Extract here" → folder mypack/a.txt + b.txt. Details of a.txt → Compute
  checksums → SHA-256 b6a98d9c… / MD5 9f9f90db… match host digests. pic.png in viewer → Share
  opened ChooserActivity; Delete → "Move it to the Trash?" → Move to Trash → back in browser,
  file gone, trash row ('pic.png', '/Download/synctest/pic.png'). 0 FATAL. Fixed after testing:
  toolbar Compress now clears `selected` on confirm (selection had stayed). Not exercised on
  device: the SyncNotify notification (needs a scheduled worker run) and the audio Share button.
- Release: Releases/FileManager-1.0.22-release.apk 10,193,027 B md5 505b554e938b70960f5d37b57737d4f3
  sha256 56ad8e31574f2f0e47a3f423717dc0869a6c32dc16eea106a9b580e2553cba55 (versionCode 24 / 1.0.22).

## Unreleased (debug b100/b101) — picture EXIF info; viewer actions moved to their own bar
- User: "add an option to display exif info in pictures? an extra icon (i) move all buttons
  share/print/delete in new bar below the name or in a menu button? idk where, don't publish yet."
- New `data/PhotoExif.kt` — `PhotoExif.read(fs, path): List<Pair<label, value>>` on Dispatchers.IO
  through [Fs] (works for SMB/SFTP): Dimensions always (BitmapFactory inJustDecodeBounds);
  android.media.ExifInterface(stream) for Date taken (DateTimeOriginal → DateTime, "2026:11:14
  20:53:02" → "14 Nov 2026, 20:53:02"), Camera (Make + Model unless Model starts with Make), Lens
  ("LensModel"), Exposure (raw fraction kept, decimal ≤1 s shown as 1/N s), Aperture (ƒ/x), ISO
  ("PhotographicSensitivity" → TAG_ISO_SPEED_RATINGS), Focal length (rational → decimal via
  rational()/trimNumber(), e.g. "5430/1000" → "5.43 mm (25 mm equivalent)"), Flash (bit 0),
  Location (getLatLong → "%.5f, %.5f"), Altitude (rational). Tags that android.media.ExifInterface
  lacked (LensModel, PhotographicSensitivity) are literal strings. Missing tags are simply omitted;
  a PNG yields Dimensions only.
- ImageViewerScreen: TopAppBar is now just Back · name · **(i) Info**; Share / Print / Delete moved
  to a Row bar directly under it (`fillMaxWidth().background(surfaceContainerLow)`, Share & Print on
  the left, Delete on the right). Info opens AlertDialog "Picture info": spinner "Reading…",
  label/value rows (96 dp label column, scrollable), or "Could not read the picture info: …";
  reloads when the page changes while open.
- Compile gotchas: `return` inside withContext needed return@withContext; `exif.getLatLong(float[])`
  (not .latLong); MaterialTheme/size imports added to ImageViewerScreen; a heredoc anchor using the
  redacted type token didn't match (use regex/plain anchors).
- Verified on Redmi: DCIM/Camera/2026-11-14-20-52-59-225.jpg viewer → top bar Back · name · Info;
  bar below Share/Print/.../Delete; Info → Picture info: Dimensions 4630 × 3472, Date taken 14 Nov
  2026, 20:53:02, Camera Xiaomi Redmi Note 9 Pro, Exposure 1/17 s, Aperture ƒ/1.89, ISO 1363, Focal
  length 5.43 mm (25 mm equivalent), Flash Fired — matches ImageMagick's EXIF values on the pulled
  file (raw 588/10000 s, 18900/10000, 5430/1000, 25 mm, Flash 9). Download/test-image.png (PNG):
  Picture info shows Dimensions 800 × 600 only. 0 FATAL. NOT released/pushed (user asked to hold).

## Unreleased (debug b102) — viewer adjustment: Info + ⋮ menu, smaller Picture info text
- Per user: the second action bar under the title is gone. TopAppBar keeps Back · name · **(i)
  Info** · **⋮ Menu** (Icons.Filled.MoreVert). The menu (DropdownMenu) holds Share, Print, Delete
  with leading icons; Delete opens the existing confirm dialog. Picture info dialog text uses
  bodySmall.copy(fontSize = 11.sp, lineHeight = 15.sp), label column 88 dp, row padding 2 dp,
  spinner 14 dp.
- Verified Redmi: viewer top bar shows Info [838..904] and Menu [970..1036]; menu lists
  Share/Print/Delete; Share from the menu opened ChooserActivity; Picture info still shows
  Dimensions 4630 × 3472 … Focal length 5.43 mm (25 mm equivalent) in the smaller font; 0 FATAL.

## Unreleased (debug b103) — slideshow in the photo viewer menu
- User: "add a button start a slideshow - no settings some x seconds flat, inside the menu (share/print...)".
- ImageViewerScreen: `private const val SLIDESHOW_INTERVAL_MS = 3_000L`; state `slideshow`;
  `LaunchedEffect(slideshow, pagerState.currentPage, ordered.size)`: when on and >1 page, delay 3 s
  then `animateScrollToPage(currentPage - 1, wrapping 0 → ordered.lastIndex)` — i.e. the same
  forward order as swiping right through the gallery list; any page change (manual swipe, delete)
  restarts the timer. While on, `LocalView.keepScreenOn = true` (DisposableEffect). Menu item at
  the top of the ⋮ DropdownMenu (Icons.Filled.Slideshow) reading "Slideshow" / "Stop slideshow",
  shown only when there is more than one photo (or the slideshow is running); tapping toggles.
- Verified Redmi b103: Photos → test-image.png → menu lists Slideshow, Share, Print, Delete;
  Slideshow → title advanced every ~3 s (test-image.png → IMG-c0869… → Screenshot_20261210… →
  IMG-0e7ee…, later 2026-12-05-20-42-38-054.jpg); menu then read "Stop slideshow"; after Stop the
  title stayed the same for 4.5 s. 0 FATAL. Not published (version still 1.0.22 / code 24).

## Unreleased (debug b104) — slideshow fix: clean page cut instead of a cancelled slide
- Bug: the slideshow effect was keyed on `pagerState.currentPage`, so as soon as
  `animateScrollToPage(next)` moved the pager far enough for `currentPage` to become `next`, the
  effect restarted and cancelled the animation half way — the viewer was left showing e.g. 8/10 of
  one photo, black gap, 2/10 of the next.
- Fix: `pagerState.scrollToPage(next)` (immediate, no animation) in the same keyed effect; the
  timer still restarts on every page change and the effect is never cancelled mid-move.
- Verified Redmi b104: slideshow on the Photos gallery (test-image.png → IMG-c0869… →
  Screenshot_20261210… → IMG-d69eb4… → IMG-0e7ee… → camera photos 2026-12-08… → screenshots), 12 UI
  polls ~2 s apart: every poll listed exactly one image node at full bounds [0,278][1080,2334];
  Stop slideshow works; 0 FATAL. Still unreleased (1.0.22 / code 24).

## Unreleased (debug b105) — subtitles: outlined text, no black box
- User: "while playing a video with subtitles there is a black bar behind the subtitles, can you
  make the font clear text with semi bold edges and remove the black background?"
- PlayerScreen: `private fun subtitleStyle(): CaptionStyleCompat` — foreground white,
  backgroundColor TRANSPARENT, windowColor TRANSPARENT, EDGE_TYPE_OUTLINE with edgeColor
  argb(200, 0, 0, 0) (semi-opaque dark outline = the semi-bold edge), typeface
  Typeface.create("sans-serif-medium", NORMAL). Applied as `subtitleView?.setStyle(subtitleStyle())`
  both in the PlayerView factory and the AndroidView update block.
- Gotcha: inserting the helper before `private fun SubtitleAction(` landed between the
  `@Composable` annotation and the function → compile error; moved `@Composable` down.
- Verified Redmi b105: paused frame of the NAS movie (Merry Christmas Aubrey Flint) — screenshot
  before: 56 rows in the subtitle band with >250 px pure-black runs (longest 675 px at y 837);
  after: 0 rows (longest 143 px), white text + outline visible; user checked the paused frame:
  "it looks good!". Still unreleased (1.0.22 / code 24).

## 1.0.23 (code 25) — release: EXIF picture info, viewer menu + slideshow, subtitle style
- Publishes the "unreleased" rounds above (commits 1d07a13, f73c76c, 23a15ee, 5dc8612, bf40190):
  photo viewer (i) Picture info dialog with EXIF (PhotoExif), top-bar ⋮ menu with Slideshow
  (flat 3 s, clean cut, Stop slideshow) / Share / Print / Delete, smaller Picture info text;
  video subtitles as outlined white medium-weight text without the black box.
- README updated (1.0.23 status, viewer + subtitle paragraphs). 76 tests green (69 core + 7 app).
- Release: Releases/FileManager-1.0.23-release.apk 10,209,411 B md5 e1d9a3080950676e704e336981a566c8
  sha256 3a68f286dfd8515793aa0b244537460bd0c62f2c8b13118833db43bbca19f097.

## Unreleased (debug b106) — New text file; app backup status marks
- Browser ⋮ menu: third create entry **New text file** (Icons.Filled.NoteAdd) after New folder /
  New file. Dialog prefilled "New text file.txt"; if the typed name has no extension a `.txt` is
  appended (a leading dot is treated as no extension). Creates the empty file (same exists check /
  Truncate open as New file), then opens it in the text editor via `onOpenText(path.child(target))`
  so the user can type right away. Verified on Redmi: menu shows the 3 entries, dialog prefilled,
  Create → editor titled "New text file.txt", typed "hello world txt", Save → "Saved 15 B",
  file on disk 15 B with that content. Test file deleted afterwards.
- Apps list backup marks (user: "no color marking = no backup, red = new version installed,
  gray = already backed-up"):
  - `AppBackup.kt`: `enum BackupStatus { NONE, BACKED_UP, OUTDATED }` and
    `backupStatusFor(app, backupNames)`: finds files ending ` (<package>).apk/.apks`; none → NONE;
    any whose name equals `backupFileName(app, "apk"/"apks")` (current label + versionName) →
    BACKED_UP; otherwise OUTDATED. Matching is by exact backup file name, so label sanitisation
    and blank versionName follow the same rules as backup writing.
  - `AppsScreen.kt`: 10 dp dot before the app title: gray `#9E9E9E` (backed up) or red
    `#E53935` (outdated), no dot for NONE; semantics contentDescription "Backed up" /
    "New version installed since backup". Legend row above "Installed apps": gray dot "Backed up",
    red dot "New version installed", "no mark: not backed up". `backupNames` derived from the
    `backups` state (reloaded on refresh++ after a backup and on ON_RESUME).
  - Explicit colours, not theme error/outline: in dark dynamic theme `error` renders as pale pink
    (242,184,181) and `outline` as purple-gray — measured in the screenshot. Explicit colours
    measured as (158,158,158) gray and (229,57,53) red.
  - Verified on Redmi: AEC3 Example and Android Developer Verifier dots "Backed up"; renaming the
    Verifier backup file to version 1.0.0 flips its dot red + "New version installed since
    backup" while AEC3 stays gray; original filename restored afterwards.
  - `app/src/test/.../apps/BackupStatusTest.kt`: 6 tests (none/other package, apk+apks match,
    older only, current wins over older, sanitised label, blank version). 82 tests total now.

## Unreleased (debug b107) — create menu moved onto the FAB (user correction)
- User: "a correction the 'new text file' goes on the floating folder on the lower right corner".
- BrowserScreen: the FAB (CreateNewFolder icon, bottom-right) now opens a DropdownMenu anchored
  to it with **New folder**, **New file**, **New text file** (in that order). The three create
  entries and their divider were removed from the ⋮ (MoreVert) menu, which now holds only the sort
  options and "Show hidden files". FAB hidden while a selection exists as before.
- Verified Redmi b107: tap FAB → menu appears above it (New folder / New file / New text file
  at y≈1721/1853/1985); New text file → dialog prefilled "New text file.txt" (Create/Cancel);
  ⋮ menu shows Name/Size/.../Show hidden files only.

## Unreleased (debug b108) — FAB loses New file; 4 view modes; top-bar order
- FAB create menu is now **New folder** + **New text file** only; "New file" entry, its state and
  its dialog were removed.
- Top bar (browser, not selecting): order left→right = [Paste] · Search · **View** · **Refresh** ·
  **⋮ More** — i.e. counting from the right the three-dots menu is first, then Refresh, then View.
  The MoreVert menu's contentDescription changed "Sort" → "More" (it also holds hidden/bookmark/
  trash toggles). It is now wrapped in a Box so the popup anchors to the button.
- View modes: `ViewMode { LIST, DETAIL, GRID3, GRID4 }` in data/Prefs.kt, labels "List",
  "Detail list", "Three icons", "Four icons". Persisted in SharedPreferences `settings` key
  `view_mode` (Prefs.viewMode StateFlow, Prefs.setViewMode), default DETAIL, shared by the browser
  and the Photos/Videos/Music screens. `ui/ViewModes.kt` has `viewModeIcon()` and the composable
  `ViewModeButton(current, onPick)` (top-bar icon = current mode's icon, desc "View"; dropdown
  with ✓ on the current mode).
  - Browser: LIST = CompactListEntry (30dp glyph + single-line name, no size/date);
    DETAIL = ListEntry (unchanged); GRID3/GRID4 = LazyVerticalGrid GridCells.Fixed(3/4) of
    GridEntry (was Adaptive 104dp).
  - MediaScreen: LIST = MediaCompactRow; DETAIL = MediaRow; GRID3/GRID4 = LazyVerticalGrid
    Fixed(3/4) of MediaTile (square thumbnail via rememberThumb with kind icon fallback + name
    labelSmall below). The item dropdown was extracted to MediaItemMenu and invoked via a local
    `showMenu` composable lambda; ViewModeButton added after Sort and Album in the top bar.
- Verified Redmi b108: top bar Search/View/Refresh/More at x 574/706/838/970; FAB menu has only
  New folder + New text file; browser List rows are compact full-width rows with no "Folder · date"
  line; Three icons gives 3 columns (x≈61/407/752), Four icons 4 columns (x≈61/320/579/838);
  Photos top bar shows Sort, Album, View and followed the shared pref (Three icons immediately);
  Photos Four icons x≈50/309/568/827, List rows single-line, Detail list back to meta lines;
  left on Detail list, settings.xml holds view_mode.

## 1.0.24 (code 26) — release: New text file on the FAB, app backup marks, 4 view modes
- Publishes 9ea081c (New text file + apps backup status dots), 15cfbe4 (create menu moved onto the
  FAB, New file later dropped), 7f15f29 (List / Detail list default / Three icons / Four icons
  view modes with a View top-bar button on browser + media screens; browser top bar order
  Search · View · Refresh · ⋮ More).
- README updated (1.0.24 status, browser/apps/media paragraphs, 82 tests). 82 tests green.
- Release: Releases/FileManager-1.0.24-release.apk 10,225,795 B md5 cc1239ab63b6f9ace7a254a25b2c9711
  sha256 cdb0b79d6375b1fd0d7eebe738968a9f49d1bd94e7fbb2c9233dace8e9deef3b.

## i18n (2026-12-17, unreleased) — el / es / pt / pt-BR via a runtime lookup map
- Translation source of truth: `docs/i18n/strings-{en,gr,es,pt,pt (BR)}.txt` (357 ids each; ids
  0089 volume: and 0325-0329 SQL fragments removed after the extraction). User translated the four
  languages.
- Wiring: **runtime map**, not Android resources — all UI text is hardcoded Kotlin literals across
  40 files (Compose, services, data-layer exceptions). `tools/gen_tr.py` turns the txt files into
  `app/.../i18n/Tr.kt` (`Tr.t("English")` → current language; pt-BR falls back to pt then English),
  `tools/apply_tr.py` wrapped 557 literals as `Tr.t("…")`.
- Language: `Prefs.language` ("system" | en | el | es | pt | pt_BR) + chips in Settings → Appearance;
  `Prefs.setLanguage` sets `Tr.language` and recreates the activity. "system" follows
  Locale.getDefault().
- Traps fixed: ViewMode.label and ACCENTS are computed (`get()`) so a language switch is not frozen at
  class init; `volume:` storage-id prefix and SQL fragments are NOT translatable (filters in both tools).
- Known gaps: strings inside Kotlin templates ("$count found", "error: …", "stopped") stay English;
  "Language" (0363) was added by the agent with its own translations.

## Vault + encrypted backup + SFTP key auth (unreleased) — design locked 2026-12-17
User decisions (answered point by point), then the implementation choices.

### Vault (one encrypted folder, `Internal storage/Vault`, self-contained)
- On disk: flat scrambled blobs + hidden `.vault/` metadata (meta, encrypted index, encrypted thumbs).
  Files AND subfolder names are scrambled/absent on disk — the tree lives only in the encrypted index.
  Only the outer folder name "Vault" is visible. One password, optional fingerprint.
- Password: ≥6 chars, ≥1 capital, symbols allowed, no max. No recovery. Creation screen warns that
  new fingerprint enrolment invalidates the biometric wrapper (password still works).
- KDF: PBKDF2-HMAC-SHA256, 600 000 iterations, 16-byte random salt (built-in, no new lib).
  AES-256-GCM chunked files (1 MiB chunks); random per-file key wrapped by a random 32-byte vault key;
  vault key wrapped by password-KEK and (optional) by an Android Keystore key requiring biometric auth.
  Password change = re-wrap the vault key only. Wrong-attempt lockout: 10th failure → 10 min, persisted
  in `.vault/meta` (plain), counted for password attempts.
- Lock: leaving the vault, closing its tab, switching tab/app, app background/ON_STOP. Viewing a
  file from inside the vault stays unlocked. No app-wide lock.
- Files: move in = encrypt → verify → delete original (+ clear MediaStore entries/thumbnails);
  move out = decrypt, then ask whether to delete the encrypted copy. Name conflict → ask.
  Share = decrypt to temp → share → delete temp. Text edit allowed (re-encrypt on save).
  Separate **encrypted vault Trash** (restorable entries in the index; blob stays encrypted; empty = delete blob).
  Search never enters the vault (even unlocked). Sync sees ciphertext only; newer index wins.
- Existing `Vault` at creation: metadata present → ask for its password and adopt it (reinstall case);
  plain folder → rename (`Vault (old)`) and create the new one.

### Encrypted backup (Settings → new "Security" section: Vault + Backup & restore)
- Export/import via SAF picker. Separate password, same rule, no recovery. File = header + salt + nonce +
  AES-256-GCM(PBKDF2(pw)) over versioned JSON. Payload: all Prefs, storages + SMB/SFTP passwords,
  SFTP private keys, sync pairs, bookmarks, SSH host-key pins; Trash and sync_conflict rows excluded.
  SSH host-key pins also moved into encrypted storage at rest. Import merges by id (backup wins on same id).
- Backup format is ready for SFTP keys (they are in the same payload list).

### SFTP key auth (ed25519)
- Storage gets an auth mode (password | key). Key mode: generate ed25519 in-app (show/copy public key
  line) or import an OpenSSH private key; private key stored in EncryptedSharedPreferences `secrets`
  (`key_<storageId>`), used by sshj publickey auth; included in the encrypted backup.

## 2026-12-17 — vault settings/trash/thumbs + encrypted backup + SFTP key auth implemented (debug on Redmi)

- **Vault settings** (`ui/VaultSettingsScreen.kt`, route `vaultSettings` from Settings → Security →
  "Vault settings"): change password (old/new/repeat, Kdf rule, WrongPasswordException → message),
  fingerprint on/off via `VaultBiometric.enroll` / `withoutBiometric` + `reset()`, vault trash (top-level
  trashed entries; Restore / Delete forever / Empty trash; `VaultManager.deleteForever` removes the
  subtree, blobs and thumbs), Lock vault now. Leaving any vault-context route (browse/image/text/pdf/
  play/archive/vault*) locks the vault (route observer in FileManagerApp).
- **Encrypted backup** (`backup/BackupManager.kt`, `ui/BackupScreen.kt`, Settings → Security → "Backup &
  restore"): SAF CreateDocument/OpenDocument. Format `FMBKUP01` | ver 1 | u32 iters (600 000) | 16 B salt |
  12 B nonce | AES-256-GCM(PBKDF2-SHA256(pw)); AAD = "filemanager-backup:" + header. JSON payload: prefs
  (settings SharedPreferences), storages + passwords, `secrets` (EncryptedSharedPreferences: pw_*, key_*),
  sync pairs, bookmarks, SSH host pins. Import merges by id only (no deletes), re-inits Prefs and
  reschedules autoSync pairs. Trash/conflicts are excluded. New `AppStore` helpers: `secretsSnapshot`,
  `putSecret`, `saveBookmark` (keeps id).
- **SFTP ed25519 key auth** (`core/sftp/SftpKey.kt`): generate unencrypted `openssh-key-v1` ed25519 keys
  with bundled BouncyCastle; parse/validate imported keys (seed→public derived check; encrypted keys
  rejected). `SftpFs(target, password, hostKeys, keyPem?)`: keyPem → temp file → `loadKeys` →
  `authPublickey`, else `authPassword`. `AppStore.sftpKey/setSftpKey` store `key_<id>` in `secrets`
  (deleteStorage removes it); `FsFactory.open(..., keyPem = null)` falls back to the stored key.
  AddStorageScreen: SFTP auth chips Password | Private key, monospace key field, Generate new key,
  selectable public line + Copy public key. Tests: `SftpKeyTest` (5) → 97 total.
  Trap: BC PKCS#8 v1 is 83 B with the public key appended — the seed is right after `04 22 04 20`,
  not the last 32 bytes.
- **Vault thumbnails** (`ui/Thumbs.kt`): cached as `.vault/thumbs/<sha256(storage|path|size|mtime)>.enc`
  = 12 B nonce + AES-GCM(JPEG q80) with the vault key; memory LRU stashed in `Thumbs.clearMemory()` on
  `VaultManager.lock()`. Locked vault → no thumbnails.
- **i18n**: 62 new strings ids 0364–0425 appended to `docs/i18n/strings-en.txt`; the other language
  files got blank ids for the user to translate. `apply_tr.py` wrapped biometric messages etc.
  Gotcha: `extract_strings.py` overwrites/renumbers and must skip the generated `Tr.kt` — merge new
  texts at max id+1 instead; `apply_tr.py` double-wraps `Tr.t(if …)` and wraps language names, fix by hand.

## 1.0.25 (code 27) — release: encrypted vault, encrypted backup, SFTP key auth, i18n
- Publishes (local commits) the vault (core:vault module, VaultFs, unlock/create UI + fingerprint,
  Vault settings/password/trash screens, locked-tab redirect, encrypted vault thumbnails, Add to
  vault picker from the vault FAB), the encrypted settings/credentials backup (BackupManager +
  BackupScreen), SFTP ed25519 key auth (SftpKey, sshj authPublickey, AddStorage key UI), the
  runtime translation map (El/Es/Pt/Pt-BR, Tr.kt, language chips) and the update-check cache fix.
- Verified on the Redmi Note 9 Pro (99a06cb7): vault create/unlock, add-from-storage, vault
  thumbs, password/trash screens, navigation fixes.
- README updated (1.0.25 status, Vault & encrypted backup section, Settings language/security,
  97 tests). 97 tests green.
- Release: Releases/FileManager-1.0.25-release.apk 11,246,656 B, versionCode 27 / 1.0.25,
  signed (CN=File Manager, O=nikosm, C=GR; cert SHA-256 0a075e829f557f3be2897052d3c99a92d5bdc70ec8fac0e73a74f80ca3c975f6),
  md5 753692abd38808f6193704d807b7ed5d, sha256 a80e70b27a68cb9e581b39568666a8f270666077891f261d96ff2a87461d6fde.
  Built locally, NOT pushed and NOT published (user: "build don't publish").
- Rebuilt after fix 1207329 (vault Main-chip bounce): same versionCode 27 / 1.0.25, new checksum
  md5 9c735fd2663defdd22ca3f00952bda30, sha256 2ec4be31aa267dca59902a259f02ec31e4748496ae844d24e976ad2dafc0adfe
  (11,246,656 B; supersedes the earlier 1.0.25 file).
- 1.0.25 rebuild #3 (commit 8486587): vault FAB menu = New folder / New text file / Add items (picker);
  inline UnlockSection on Vault settings / vault password / vault trash screens (no more "Open vault");
  entry menu "Move to vault" for all non-vault storages (queued via vaultMoveQueue; after unlock
  FileCopier move=true into vault root); strings 0432 "Add items", 0433 "Move to vault".
  Verified Redmi: Vault settings inline unlock shows Fingerprint unlock + Lock vault now; vault FAB
  menu 3 items, Add items → picker; Download/zz_move_test.txt → Move to vault → unlock → "Moved 1 file
  (15 B)", vault lists it, Download copy gone.
  Releases/FileManager-1.0.25-release.apk same code 27: md5 8ffdea5c67cce04abfa10d4e50d9dc9c,
  sha256 769846a12a11b87346fc654da605667e816b4db3a4d67de71e9e28c072f2dc40 (11,246,656 B).
- 1.0.25 rebuild #4 (commit 8a8594c): Add-to-vault picker single-tap: openEntry() with onAddToVault != null
  adds a file immediately (folders still navigate); long-press Select → Add to vault still works for
  several items. Verified Redmi: vault FAB → Add items → Internal storage → Download → tap
  zz_tap_test.txt → vault lists it, picker closed, Download copy kept. Release APK same code 27:
  md5 6109cdca1108240e400baab1ea51e57f, sha256 4ffa9e15149f9785bc4803a609b740034c7b9f78d9fb887a061b6ed81d5055f7.

## 2026-12-18 — after "Add to vault": ask whether to remove the original (not built yet)
- VaultAddScreen(onAdded) reports the ClipEntry list it started copying; BrowserScreen gets an
  optional onCopyFinished(CopyProgress) called in its copyState effect on finish (before snackbar);
  FileManagerApp keeps `vaultCopied` and on success (!cs.failed) shows an AlertDialog
  "Copied to vault" / "Copied to the vault. Remove the original (unencrypted) file?" Yes / No.
  Yes → deletes each source (FsFactory.openPrivate → stat → delete recursive=isDirectory) in
  Dispatchers.IO; No just closes. "Move to vault" (move=true) unchanged, no dialog.
- New strings 0434–0437 (title, question, Yes, No), blank in other languages. Compile + tests green.
  APK NOT rebuilt (user: "Don't rebuild yet").

## 2026-12-18 — vault round 2: move out of vault, delete confirmations, thumb pruning, space warning, idle auto-lock (NOT built)
- Move out of vault: vault EntryActionMenu gets "Move out of vault" (onMoveOutOfVault callback →
  FileManagerApp sets vaultOutPaths + storage chooser AlertDialog (Internal storage/App files/volumes/
  SMB-SFTP) → FolderPickerDialog (open = FsFactory.openPrivate, allowRoot) → FileCopier copy from
  STORAGE_VAULT to dest (move=false) and vaultExported = paths → onCopyFinished: if vaultExported and
  !cs.failed → AlertDialog "Copied out of vault" / "Copied out of the vault. Remove the encrypted copy?"
  Yes → VaultManager.fs(context).delete(path, recursive) (goes to vault trash) + vaultRefresh++
  (BrowserScreen new refreshKey param in the listing LaunchedEffect). No → keep.
- Vault trash confirmations: VaultTrashScreen confirmDelete (per entry) / confirmEmpty dialogs (Yes/No)
  "Delete forever?" / "Empty trash?" with "This permanently deletes ... cannot be undone." text.
- Orphan thumbs: Thumbs.vaultThumbName(path, size, mtime) public; VaultManager.saveIndex calls
  pruneThumbs(context, idx): keeps names for all entries (incl. trashed), deletes other files in
  .vault/thumbs (FsPath.of(idx.pathOf(e).joinToString("/")) — FsPath.toString is "/a/b").
- Password space warning: "Password has a space at the start or end" shown in CreateSection (p1),
  VaultPasswordScreen (newPw), UnlockSection (pw) when value != trim().
- Idle auto-lock: VAULT_IDLE_LOCK_MS = 3 min; FileManagerApp keeps lastTouch (mutableLongStateOf),
  NavHost modifier pointerInput updates it on every pointer event; LaunchedEffect(vaultUnlocked)
  polls 5 s and when now-lastTouch >= 3 min calls goHome() (route effect locks vault) and ends.
  Note: use goHome not lock() directly to avoid the browse-redirect race.
- Strings 0438..0446 added (Delete forever?, This permanently deletes the item. This cannot be undone.,
  Empty trash?, This permanently deletes everything in the vault trash. This cannot be undone.,
  Password has a space at the start or end, Move out of vault, Choose where to put the decrypted copy:,
  Copied out of vault, Copied out of the vault. Remove the encrypted copy?). compile+tests green.
  NOT built/installed (user still in "don't rebuild yet" mode).
- Rebuild after round 2 (commit b9e8952): Releases/FileManager-1.0.25-release.apk 11,263,040 B (code 27),
  md5 b31bf1d6a1d340b3675968e1bf13760d, sha256 fa34399165db8960dc5e0bae48906922bea47259809e7635bcdee55209a32b6f.
  Debug build installed on Redmi (99a06cb7) too. Not published / not pushed.
- 2026-12-18 translations in (commit 39ba1a2, ids 0364-0446 in el/es/pt/pt_BR; Tr.kt EL 437 / ES 432 / PT 432 /
  PT_BR 430 pairs). Rebuilt debug (installed on Redmi) + release: Releases/FileManager-1.0.25-release.apk
  11,295,808 B (code 27), md5 4646edfad07a43e648d70450015a1378,
  sha256 f9e48725c882174c9568b9e5d27311071976576d217586e223b14d32b822fa16. Not published/pushed.
- 2026-12-18 PUBLISHED v1.0.25: README vault section updated (commit 0d353bb), tag v1.0.25 (annotated, tagger Nikos),
  main 0d353bb pushed via Desktop script; GitHub release "v1.0.25 — Android File Manager" (id 487540880,
  https://github.com/nickthegreekk/android-file-manager/releases/tag/v1.0.25) with asset
  FileManager-1.0.25-release.apk 11,295,808 B (md5 4646edfad07a43e648d70450015a1378,
  sha256 f9e48725c882174c9568b9e5d27311071976576d217586e223b14d32b822fa16), uploaded via GitHub API.

## Unreleased (debug b111) — triage of the pasted "Bugs and Logic Errors Scan Report"
Verdicts after reading the code (fixed / dismissed, with reasons):
1. TransferService.kt `Dispatchers.Main.immediate` — **not a bug** (dismissed): the scope only
   collects `FileCopier.state` (a StateFlow) and rebuilds the notification; all copying runs in
   FileCopier's own scope on IO threads. Left unchanged.
2. SyncExecutor only first unreadable dir — **real, reporting gap** (FIXED): runs already aborted
   safely, but only one gap was listed. Now `gaps = localWalk.failures + remoteWalk.failures`;
   `failures` lists every gap on both sides, `aborted` still names the first. New test
   `every unreadable directory is reported, on both sides` (SyncExecutorTest now 19 tests).
3. TextEditor UTF-8 only — **real** (FIXED): invalid UTF-8 became U+FFFD and a save would have
   corrupted such files. New `data/TextCodec.kt`: decode honours UTF-8 / UTF-16 LE / UTF-16 BE
   byte-order marks, tries strict UTF-8, else falls back to ISO-8859-1; encode writes back the
   same encoding incl. the BOM, and a Latin-1 file that gained non-Latin-1 characters is saved as
   UTF-8 (the editor's `encoding` state follows). TextEditorScreen load/save use it. 5 new
   TextCodecTest tests (plain UTF-8, UTF-8 BOM kept, UTF-16 LE/BE round trip, Latin-1 not
   replaced, Latin-1 → UTF-8 upgrade).
4. Print.kt text read — **same fix**: `TextCodec.decode(fs.openRead(path)...).text`.
5. SqliteSyncIndex onUpgrade — VERSION is 2 and v1→v2 is handled; nothing exists to migrate for
   v3 yet. Added a comment where a future step goes and `onDowngrade` drops/recreates the table
   (the index is rebuildable).
6. VaultManager.atomicWrite — **hardened**: stream + `fd.sync()`, `Files.move(..., ATOMIC_MOVE,
   REPLACE_EXISTING)` with the direct-write fallback, and the `.tmp` file is always deleted in
   `finally`.
7. "FileCopier.kt:368 emits every 120 ms" — no such file; the code is `data/FileTransfer.kt:368`.
   8 tiny StateFlow updates per second (speed sampling is separately gated ≥250 ms) is not a
   problem. Left unchanged.
8. UTF-8 for paths (FsMediaUri, FileManagerApp) — correct on Android. Unchanged.
9. freeConflictCopy "infinite loop" — advances the stamp by 1 ms per try and only continues while
   a name exists (stat errors propagate); would need every consecutive millisecond stamp taken.
   Left unchanged.
10. SyncWorker password lookup — false: secrets are in EncryptedSharedPreferences under
    `pw_<storageId>` and the id is the app-generated storage id; any characters are a valid
    SharedPreferences key. Unchanged.
- Test count correction: README said 97 (stale count; notes said 82 — both had skipped `core:vault`'s 10 tests); full suite is
  now **103 tests (85 core + 18 app), all green** (modules: fs, sync, sftp, smb, vault, app).
  README updated to 103.
- b111 installed on the Redmi. On-device test (2026-12-17, after the user asked to test it):
  closed the vault Unlock dialog with Cancel, pushed three files into Download —
  - latin1-test.txt (ISO-8859-1 bytes, 18 B: "café naïve résumé\n") → editor showed the text
    correctly (no replacement chars); appended "Xok" and saved → 21 B on disk, still Latin-1
    (é = 0xE9, not valid UTF-8).
  - utf16-test.txt (FF FE + UTF-16LE "hello UTF-16 ✓\n", 32 B) → editor showed the text; appended
    "Z", saved → 34 B, BOM FF FE kept, decodes to "hello UTF-16 ✓\nZ".
  - bom-test.txt (EF BB BF + "bom utf8 ✓\n", 16 B) → editor showed the text with no stray BOM;
    appended "B", saved → 17 B, BOM still first (efbbbf...).
  - Entry menu → Print on the BOM file opened the Android print dialog (Save as PDF, Page 1 of 1),
    so the Print.kt TextCodec.decode path works too.
  Test files deleted from Download afterwards.

## Unreleased (release build 1.0.25/fix) — Photos/Videos sort by capture date, not copy date
- User (daily driver duchamp 8HHIR4CEKFOJDAO7): copied older pics/videos; Photos → Newest first
  listed them by the copied date. Cause: MediaIndex.list read DATE_MODIFIED only.
- Device findings: MediaStore DATE_TAKEN is populated for most copied photos/videos (e.g.
  PXL_20240816 → 1723804853330); NULL for 38 images (WhatsApp, screenshots, downloads, some camera
  JPGs) and 47 videos (YouTube downloads + 2024-09-04-145502939.mp4). The NULL camera JPG had EXIF
  DateTime 2024:01:20 12:33:08 (no DateTimeOriginal). One old video has mvhd creation 0 and no
  metadata date at all → its name carries 2024-09-04.
- New data/MediaDates.kt (pure JVM): fromExif ("yyyy:MM:dd HH:mm:ss", local), fromVideoTag
  ("yyyyMMdd'T'HHmmss.SSS'Z'" / ISO, UTC), fromName (first plausible 20xx date in the name,
  optional HHmmss time: IMG_20240120_123308, Screenshot_20251219-171926, 20250106_165933,
  2024-09-04-145502939, IMG-20260115-WA0000, PXL_20240816_104053330 → date-only when the digits
  after are 9-long ms). Dates before 1980 are rejected: the retriever reports 19700101T000000.000Z
  when the video creation time is 0 — first test on the daily driver showed Velkira rows with an
  empty date ("60.4 MB ·  · bucket · 4:16") because formatDate(0)=="".
- MediaIndex.list: columns now include DATE_TAKEN (index 5; DURATION moves to 6). dateMillis =
  DATE_TAKEN>0 ?: for IMAGE: ExifInterface(path) DATETIME_ORIGINAL then DATETIME;
  for VIDEO: MediaMetadataRetriever METADATA_KEY_DATE; then MediaDates.fromName(name); last resort
  DATE_MODIFIED*1000. AUDIO skips the file reads.
- MediaDatesTest (4 tests: exif local, video tag UTC incl. 1970 rejection, camera/screenshot/
  messenger name patterns, garbage names, pre-1980). Full suite 107 tests (all modules incl.
  :core:vault:test) green. README: media line + 108 tests.
- Daily driver (release-signed build with keystore.properties, installed -r over 1.0.25 code 27 —
  same version, same key), UI is Greek: Photos list top = Dec 18 items then PXL_20261218 09:58…
  scrolling found PXL_20241012 → 12 Οκτ 2024 11:25, IMG_20240904_113303 (NULL taken, EXIF) →
  4 Σεπ 2024 11:33, PXL_20240816 → 16 Αυγ 2024 13:40, IMG_20240120_123350/123308 (EXIF) →
  20 Ιαν 2024 12:33. Videos after the 1970 fix: Velkira-OMFG rows show dates again; scroll found
  2024-09-04-145502939.mp4 → 4 Σεπ 2024, 00:00 (name), bottom of list. Daily driver now runs this
  unreleased build (same version string 1.0.25).

## Unreleased (debug b114) — polish: unified Settings, Language/Theme dropdowns, collapsible Home sections
- User: "settings are a bit here and there; security differs visually from the rest; language could
  be a drop down list; main screen could benefit from collapsing menus (storages with 5 network
  locations, sync pairs, bookmarks) with a down arrow; generally not the same look everywhere."
- New ui/SectionUi.kt: shared `SectionTitle(text)` (labelLarge primary, padding start 20 / end 16 /
  top 20 / bottom 6) used by Home, Settings and Apps (replaces Home SectionLabel, Settings
  SettingsHeader, Apps AppsLabel).
- SettingsScreen rewritten around three helpers: `SettingsCard { }` (Card, horizontal 16 / vertical
  4 margins — the same card look as Home cards), `SettingsRow` (titleMedium + optional bodySmall
  desc + trailing control; clickable when onClick), `SettingsDivider` (inset 16), `SettingsNote`
  (bodySmall note row). Section order: Appearance (Language dropdown, Theme dropdown, Wallpaper
  colours switch, Accent colour swatches when Material You is off), Files (2 switches), Sync
  (Wi-Fi switch), Sync pairs (nav rows with chevron / empty note), Workspace tabs (hint note, tab
  rows with edit button), Security (Change vault password, Vault settings, Vault trash, Backup &
  restore — now plain SettingsNavRow rows in the same card style, no more separate cards).
  Language and Theme are `SettingsDropdownRow`: value + ExpandMore/Less on the right, DropdownMenu
  with "  ✓" on the current choice; Language still calls Prefs.setLanguage + activity recreate.
- HomeScreen: Bookmarks / Storages / Sync pairs sections are collapsible via `CollapsibleHeader`
  (clickable row: title, count when > 0, ExpandMore/Less chevron; disabled when empty), state
  `bookmarksOpen/storagesOpen/pairsOpen` rememberSaveable default false. Empty sections keep their
  Hint + Add button; non-empty ones show items and Add button only when expanded. "On this device"
  unchanged.
- Verified Redmi b114: Home collapsed shows Bookmarks 1 / Storages 2 / Sync pairs 2 with chevrons;
  tapping headers expands (zipsftp + Add storage; pairsync, sftpsync + New sync pair; Download
  bookmark) and tapping again collapses. Settings: sections as card groups, Language dropdown
  lists System ✓/English/Ελληνικά/Español/Português/Português (BR) and Back closes it staying on
  Settings; Theme dropdown Dark applied then System restored; Vault settings row opens the inline
  unlock screen and Back returns to Settings.

## Unreleased (debug b115) — Storage analysis screen behind the Home Storage card
- User: on Home "Storage" and "Internal storage" open the same thing; make Storage useful like the
  other app's Storage Analysis screen on the phone: a pie of what consumes space + bigger files per
  category (Videos, Music, files …) with the More button going to that category, biggest first.
- New data/StorageAnalyzer.kt: StorageCategory { VIDEOS("Videos"), PHOTOS("Photos"), MUSIC("Music"),
  DOCUMENTS, ARCHIVES, APKS("APK files"), OTHER } (label = Tr.t(labelEn) getter); StorageFile(name,
  size, storageId, path, category) with `folder` ("/Movies", fixed from "//Movies" — FsPath.toString
  already starts with "/"); StorageAnalysis(used/total/free, categories, topByCategory, largeBytes,
  largeCount, largeTop). Reads MediaStore.Files.getContentUri(VOLUME_EXTERNAL) (DISPLAY_NAME, SIZE,
  DATA), skips size<=0 and /Android/data|obb/, maps paths with MediaIndex.locate (now public): one
  pass gives category totals/counts, top 3 per category, files >= 10 MB (total + top 4); used/free
  from StatFs. categoryFiles()/largeFiles() re-query and sort by size desc. Extensions: videos /
  images / audio / documents (incl. subtitles, code) / archives / apk|apks|xapk|apkm / other.
- New ui/StorageScreen.kt: StorageScreen (top bar "Storage analysis"): overview card with Canvas
  donut (stroke arcs per category + "Apps & system" grey slice for used minus listed files, centre
  %) and used/free text; "Storage" card listing slices with colour dot + size + chevron (category
  rows tap → category screen; Apps & system not clickable); per category a section title
  "Videos · 4.3 GB" + TopFilesCard (top 3: name, folder, size) with a "More" TextButton; "Large
  files · X" section ("Files larger than 10 MB", top 4, More). StorageFilesScreen(category?): full
  list biggest first (category or large files when null), header "size · count", row tap opens
  the containing folder in the browser tab.
- HomeScreen: StorageUsageCard onClick now onOpenStorageAnalysis (new param); long-press paste
  target unchanged; Internal storage card still opens the browser. FileManagerApp: routes
  "storage" and "storageFiles?category={category}" (Navigation arguments; import StorageCategory).
- i18n: new ids 0447-0454 (Storage analysis, Documents, Archives, Other, APK files, Large files,
  Files larger than 10 MB, Apps & system) added to en/gr/es/pt/pt-BR + regenerated Tr.kt
  (EL 445, ES 440, PT 440, PT_BR 438).
- Tests: StorageAnalyzerTest (2 tests: extension → category incl. uppercase + tar.gz, unknown /
  no extension → OTHER). Full suite 109 green. README count 109.
- Verified Redmi b115: Storage card → analysis: donut 23%, "24.6 GB used of 104.7 GB / 80.1 GB
  free", categories (Videos 4.3 GB, APK files 260.1 MB, Archives 86.9 MB, Photos 85.5 MB, Music
  17.9 MB, Other 4.3 MB, Documents 1.8 MB, Apps & system 19.8 GB), folders "/Movies" etc.;
  Videos row → "4.3 GB · 59" sorted 1.7 GB, 646 MB, 279.7 MB, 189.3 MB, 144.7 MB…; More on another
  card → Other list 4.2 MB, 138.1 KB, 12 KB…; tapping a file row opened Movies folder in browser;
  back stack browser root → category list → Storage analysis. Large files section "4.6 GB ·
  Files larger than 10 MB". (Vault blobs show under Other — they do consume shared storage.)

## Unreleased (debug b116) — menu consistency: one ⋮ overflow menu everywhere
- User: "next is menu consistency, pick the one inside the ⋮ and bring it everywhere."
- New ui/MoreMenu.kt: `MoreMenu { close -> ... }` = the single overflow pattern (⋮ MoreVert button,
  contentDescription Tr.t("More"), DropdownMenu anchored to it, content gets a close lambda) plus
  building blocks `MenuHeading(text)` (labelMedium primary heading inside the menu),
  `CheckMenuItem(text, checked, icon?, onClick)` (✓ suffix on the current choice),
  `ToggleMenuItem(text, checked, icon?, onClick)` (check icon "On" at the trailing side when on),
  `ActionMenuItem(text, icon?, onClick)`.
- Screens changed to put options/secondary actions into the ⋮:
  - MediaScreen (Photos/Videos/Music): the three icon buttons (Sort, Album, View) became the
    browser's arrangement: ViewModeButton + MoreMenu. The menu has heading "Sort" + the 4 sort
    options with ✓, divider, heading "Album" + "All albums" ✓ + every album ✓.
  - AppsScreen: the two tinted toggle icons (sort by size, show system apps) became one MoreMenu:
    heading "Sort", "Sorted by name" ✓ / "Sorted by size" ✓ (check mark on current), divider,
    toggle "Show system apps" with trailing check.
  - TrashScreen: Empty trash icon → ⋮ item "Empty trash" (DeleteSweep icon).
  - PairScreen: Edit icon → ⋮ item "Edit sync pair".
  - PdfViewerScreen: Print icon → ⋮ item "Print".
  - TextEditorScreen: order now Save (text button) then ⋮ with "Print".
  - PlayerScreen (audio top bar): Subtitles menu button stays + Share moved into ⋮.
  - ImageViewerScreen: existing ⋮ (Slideshow/Share/Print/Delete) rebuilt on MoreMenu (desc
    "Menu" → "More"), (i) Info button stays to its left.
  - BrowserScreen and HomeScreen overflows rebuilt on MoreMenu; browser menu gains the "Sort"
    heading above its sort options (incl. ↑/↓ direction arrows). Other primary actions unchanged
    (Browser: Paste/Search/View/Refresh then ⋮; Home: Search/Trash then ⋮; Archive "Extract here",
    Search "Stop" text buttons; selection-mode icons unchanged).
- Verified Redmi b116: Home Search/Trash/More, ⋮ = Settings/About; Photos top bar View + More, ⋮ =
  Sort heading (Newest first ✓, Oldest first, Largest first, Name A–Z), Album heading (All albums
  ✓, Camera, … Screenshots) — picking Oldest first re-sorted and Newest first restored it; Apps
  top bar only ⋮ (Sorted by name ✓, Sorted by size → TikTok 541 MB first, Show system apps toggle
  60 ↔ 276 apps); Browser Search/View/Refresh/More, ⋮ = Sort heading, Name ↑, Size, Date, Type,
  Show hidden files, Remove bookmark, Move deleted items to Trash; Editor = Save + ⋮(Print);
  Trash = ⋮(Empty trash); Viewer = Info + ⋮(Slideshow, Share, Print, Delete). 109 tests green.

## Unreleased (debug b117) — normalized empty / loading / error states and selection toolbars
- New ui/StateUi.kt:
  - `LoadingState(modifier, color)` — centred CircularProgressIndicator, fills the parent;
  - `EmptyState(title, modifier = fillMaxSize, hint?, icon?, color)` — centred icon (40dp) +
    bodyLarge title + optional bodySmall hint, all onSurfaceVariant;
  - `ErrorState(title?, message?, modifier = fillMaxSize, color, titleColor, onRetry?, actions?)` —
    ErrorOutline icon + titleMedium title + bodySmall message + Retry button (or custom actions);
  - `SelectionNavIcon(selecting, onBack, onCloseSelection)` — Back arrow / ✕ Close (desc Close
    while selecting);
  - `SelectionTitle(count)` — "$count selected" using the new translated word "selected";
  - `SelectionActions(onShare, onCopy, onCut, onDelete, more?)` — Share · Copy · Cut · Delete then
    the shared MoreMenu (⋮ rightmost) for screen extras.
- Screens converted: Browser (loading, error incl. host-key-changed via ErrorState actions,
  empty/no-match with FolderOpen/SearchOff icons; selection bar = SelectionActions + ⋮ holding
  Add to vault, Compress (zip), Open with / Add to home screen), Media (Photos/Videos/Music:
  loading, error, empty with kind icon; selection = SelectionTitle/NavIcon/SelectionActions, no
  dots icons), Trash (loading/empty with DeleteSweep), Vault trash (empty inside its scroll
  column), Archive (loading/error "Could not open that archive"/empty FolderZip), Search (new
  empty state with Search icon + hint; spinner while searching with no hits yet; No matches with
  SearchOff), Apps (spinner row 120dp tall / No apps with Apps icon), Storage analysis + Storage
  files (added try/catch + error + Retry on both, LoadingState, No files empty state), PdfViewer
  (white spinner / ErrorState / Empty PDF), ImageViewer (white spinner, ErrorState), TextEditor
  (LoadingState / ErrorState with Retry via reload counter), FolderPicker (error via ErrorState
  with Retry, "No folders here." via EmptyState).
- i18n: new ids 0455 "selected" (gr επιλεγμένα, es seleccionados, pt/pt_BR selecionados),
  0456 "No files" (Δεν υπάρχουν αρχεία / No hay archivos / Nenhum arquivo), 0457 "Could not load"
  (Δεν ήταν δυνατή η φόρτωση / No se pudo cargar / Não foi possível carregar); Tr.kt regenerated.
- Verified Redmi b117: browser long-press icon → Close (desc) · "1 selected" · Share Copy Cut
  Delete More; ⋮ = Compress (zip), Add to home screen (folder selected); Media → "1 selected" ·
  Share/Copy/Cut/Delete only (View/More gone); empty folder empty-test → centred "This folder is
  empty"; 7-byte broken.zip → "Empty archive" (EmptyState; invalid tiny zip reads as empty);
  Search screen → "Search all storages" + hint EmptyState. Test files removed. 109 tests green.

## Unreleased (debug b118) — performance polish: capture-date cache, header-only EXIF, bounded thumbnails
- New data/LruMap.kt: internal LruMap<K,V>(max) (access-order LinkedHashMap, evicts eldest);
  LruMapTest (1 test).
- MediaIndex: capture dates read out of files (EXIF / video metadata / name) cached in
  captureCache = LruMap<CaptureKey(data, size, modifiedSeconds), Long>(4096) (0 = none found),
  synchronized; cachedCaptureDate() returns the cached value or computes+stores it. list() uses
  the cached path for DATE_TAKEN-less items, so reopening Photos/Videos reads no file metadata
  again; a replaced/edited file (new size/mtime) misses the key and is read fresh.
- New data/ExifHead.kt: suspend ExifHead.read(fs, path, size) reads at most 256 KB from the stream
  and parses ExifInterface(ByteArrayInputStream) — ExifInterface(InputStream) used to pull the
  whole photo (expensive over SMB/SFTP). Used by Thumbs.imageThumb's large-image orientation pass
  (was a third full stream pass) and by PhotoExif.read (picture info).
- Thumbs.kt: Semaphore(4) gate around thumbnail generation (cache-miss path) + re-check of the
  disk cache after acquiring the permit; prune() moved inside withContext(Dispatchers.IO) (it
  walked the cache directory on the caller's thread = main once per 60 s); decodeCached() helper.
- Verified Redmi b118: Photos first and second open list identical dates; Picture info on PNG
  (Dimensions) and a Camera JPEG (Date taken, Camera, Exposure via ExifHead). 110 tests green.

## Unreleased (debug b119) — robustness sweep: vault lock during transfers, timeouts, memoized listings, rotation/back checks
- Vault auto-lock during an operation: FileCopier exposes `vaultTransfer: StateFlow<Boolean>`
  (true while the running copy/move reads from or writes to the vault; set in start(), cleared
  in the job's finally). FileManagerApp: all VaultManager.lock() calls (leaving the vault route,
  tab switch away from the vault, vault tab onExit) go through `lockVault()`: while a vault
  transfer is running the lock is only remembered (pendingVaultLock) and applied by a
  LaunchedEffect as soon as vaultTransfer turns false — locking mid-transfer used to make
  FileCopier's VaultFs calls throw "vault locked" and fail the copy, leaving .part cleanup.
  The 3-minute idle loop also skips (continues) while a vault transfer is running, so the timer
  does not restart and the vault locks right after the transfer ends if it was already idle.
- SMB timeouts: SmbFs creates SMBClient(SmbConfig.builder().withTimeout(15s).withSoTimeout(30s));
  SftpFs sets SSHClient connectTimeout=15000 ms, timeout (SO_TIMEOUT)=30000 ms. New
  FsException.Timeout(path) ("connection timed out: <path>") + Throwable.isTimeout() helper in
  core/fs (walks causes for SocketTimeoutException / TimeoutException). SmbFs/SftpFs map timeouts
  to it and do NOT retry on a fresh connection when the first attempt timed out (the retry used to
  double the wait); other transport failures still retry once. FsErrorTest 2 tests.
- Large listings: BrowserScreen's filtered/sorted `shown` and MediaScreen's `albums`/`shown` were
  recomputed on every recomposition (selection taps etc.); now `remember(entries, showHidden,
  query, sort, ascending)` and `remember(current, album, sortBy)`.
- Orientation: MainActivity declares configChanges orientation|screenSize|screenLayout|
  smallestScreenSize|keyboardHidden, so rotation keeps Compose state (no recreation). Verified
  Redmi b119: Storage analysis open, user_rotation 1 → landscape still on the same screen with
  data (Storage analysis title + Internal storage card); restored user_rotation 0 and
  accelerometer_rotation 1.
- Back: verified on Redmi b119: Browser Download → back → parent (Internal storage root);
  selection mode → back clears selection (stays in folder); root → back → Home; Home → back leaves
  the app (top activity becomes the previous app). BackHandlers already present: Browser (climb/
  exit), Media (clear selection/back), VaultScreen (Home), VaultAddScreen (onDone), TextEditor
  (dirty → discard dialog). AlertDialogs/DropdownMenus dismiss with back via their own
  onDismissRequest. Manifest keeps android:enableOnBackInvokedCallback="true".
- Very large listing: created /sdcard/Download/bigfolder with 2000 files on the Redmi, opened it in
  the browser: entries visible in ~2.25 s including ~2 s of uiautomator-dump latency; sorted list
  shown (f1, f10, …). Folder removed afterwards.
- Not device-tested: real SMB/SFTP timeout and the idle-lock-during-transfer path (would need an
  unreachable server / a 3-minute idle vault copy); covered by code review + FsErrorTest.

## 1.0.26 (code 28) — release: storage analysis, consistent ⋮ menu, unified states, polish & robustness
- Publishes the whole post-1.0.25 polish series (9 local commits):
  - 996cfae: sync listing gaps all reported; TextCodec (UTF-8/UTF-16 BOM/Latin-1) for editor + print;
    vault meta atomic write hardened; sync index recreated on unknown schema.
  - f1841b4: Photos/Videos/Music sort by capture date (DATE_TAKEN → EXIF / video metadata / file
    name → modified) instead of copy date.
  - f0a7657: Settings rebuilt as titled cards (Language & Theme dropdowns, switches, nav rows);
    Home Bookmarks / Storages / Sync pairs collapsible with counts; shared SectionTitle.
  - b4bd955: Storage analysis screen behind the Home Storage card (donut, categories, biggest files
    per category + More, large files >10 MB, category lists biggest-first).
  - aa5bd39: one ⋮ overflow menu everywhere (shared MoreMenu + MenuHeading / CheckMenuItem /
    ToggleMenuItem / ActionMenuItem); media Sort+Album, app sort/system toggles, trash, pair, pdf,
    editor print, player share, viewer, browser, home on it.
  - a78b1ec: normalized loading / empty / error states (StateUi.kt: LoadingState, EmptyState,
    ErrorState with Retry) and selection toolbar (SelectionTitle / SelectionNavIcon /
    SelectionActions) across all screens.
  - c02da60: performance — capture-date cache per path+size+mtime (LruMap), EXIF read from the
    first 256 KB (ExifHead, thumbs + PhotoExif), thumbnails limited to 4 concurrent, prune on IO.
  - 0679d5b: robustness — vault lock deferred while a vault copy/move runs (FileCopier.vaultTransfer,
    pendingVaultLock), SMB 15s/30s + SFTP 15s/30s timeouts with FsException.Timeout (no retry on
    timeout), memoized browser/media listing sorts.
  - docs commits 5ae11e7, README updates.
- New translated strings through 0457 (selected, No files, Could not load added with the rest).
  112 tests green (core fs/sync/sftp/smb/vault + app). README updated to 1.0.26, 112 tests.
- Release: Releases/FileManager-1.0.26-release.apk 11,328,576 B md5 4c1907843ee7d468a0ccbcfa58e6b8c1
  sha256 b635bc3c7fbe42e6684207efc573f88b89c11017383a08b3c8943a0b45e4732c (signed with the release
  key, cert 0a075e82…).

## Unreleased (after 1.0.26) — triage of the second scan report (Gemini/Cline)
1. SmbFs share() close-masks-error — dismissed: `runCatching { newClient.close() }` swallows any
   close failure and the original mapped error is rethrown; `catch (t: Throwable)` covers Errors too.
   `client`/`diskShare` are only assigned on success, so a failed attempt caches nothing.
2. SftpFs host-key `keyRejected` state — dismissed: `keyRejected` is a local per attempt; on any
   failure `newSsh.close()` runs and `ssh`/`sftp` stay null, so the next call makes a fresh
   connection and verifies again (still rejected → same HostKeyChanged error).
3. VaultFs orphan blobs — dismissed: the new blob is the file's blob and is registered in the index
   on close(); only an old blob with the same name is replaced/deleted. If close() fails the new
   blob is deleted. (Vault trash keeps blobs by design until purged.)
4. Incoming saveIncoming .part+rename — dismissed: rename is the atomic commit (same `.part` rule as
   everywhere); a crash leaves only the temp `.part`, the target is never half-written; the catch
   deletes the `.part`. No separate compensation is needed.
5. FileCopier.cancel() with SupervisorJob — wrong premise: cancelling the launched job cancels that
   coroutine regardless of SupervisorJob (SupervisorJob only stops child-failure propagation). The
   copy loop calls currentCoroutineContext().ensureActive() per chunk and removes the `.part` under
   NonCancellable.
6. SmbFs onShare timeout — premise outdated (timeouts no longer reset+retry since 1.0.26) but the
   core concern was real: on timeout the cached session was NOT dropped, so a half-dead session
   stayed cached and Retry reused it. FIXED: SmbFs.onShare and SftpFs.onSftp now call reset() on a
   timeout before throwing FsException.Timeout (both the first attempt and the one retry), so the
   next attempt dials a fresh connection; still no immediate retry (avoids doubling the wait).
7. TransferService scope.cancel()/SupervisorJob — wrong premise: scope.cancel() cancels the
   SupervisorJob and all its children (watching), and onStartCommand cancels the previous watcher.
8. TransferService.notify() silently returns without POST_NOTIFICATIONS — intended: MainActivity
   requests POST_NOTIFICATIONS at launch; without it the foreground service still starts and the
   in-app transfer banner (with Cancel) still works. No change.
- Build + 112 tests green. Not published (version stays 1.0.26).

### 1.0.26 rebuild (same versionCode 28) — timeout-session reset fix included
- Rebuilt the 1.0.26 release APK on top of the timeout-reset fix (c555f2e, SmbFs/SftpFs drop the
  cached session on timeout so Retry reconnects). Version unchanged (1.0.26 / 28).
- Rebuilt APK: Releases/FileManager-1.0.26-release.apk 11,328,576 B md5 f2f5a0a3303eba3b8a94964636cf0d56
  sha256 dedf457cd4005a01155a38cb7e503196d39a1532ae20e59c83ef471755b23052 (release key, cert
  0a075e82…), replacing the earlier 1.0.26 build (md5 4c190784…) on the GitHub release. Tag v1.0.26
  moved to this rebuild.

## Unreleased (after 1.0.26) — Immich read-only integration (email + password)
- User: "is it difficult to integrate an immich account login?" → email/password auth, read-only
  view-only first; test server 192.168.2.45:2283 (LAN) and 100.124.12.59:2283 (Tailscale), nothing
  hardcoded in the app. Stayed on the current Immich (no v4 update).
- API facts (probed the server + immich main OpenAPI): POST /api/auth/login {email,password} →
  accessToken; GET /api/timeline/buckets?size=MONTH → [{timeBucket, count}]; GET
  /api/timeline/bucket?size=MONTH&timeBucket=… → columnar TimeBucketAssetResponseDto (arrays
  id[], isImage[], fileCreatedAt[] — NO file names; timestamps zone-less "2026-07-30T10:34:12.832"
  = UTC); GET /api/assets/{id}/thumbnail?size=thumbnail; GET /api/assets/{id}/original (Range ok);
  old array / {assets:[…]} shapes still parsed. Login validation is zod (v2-era server).
- data/ImmichApi.kt: session in AppStore EncryptedSharedPreferences via new AppStore.secret(key) /
  removeSecret(key): immich_server/email/password/access_token/name. normalizeServer adds http://
  when missing. login() → POST auth/login, saves secrets; 401 on any later call → relogin() once
  with saved email/password and repeat; connect 15 s / read 20 s; netMessage → "Connection timed
  out" / "Cannot find the server" / "Cannot connect to the server" (Tr); errorMessage from JSON
  message. buckets(), bucketAssets() (parseBucket: columnar → ImmichAsset with synthesized names
  IMG_yyyyMMdd_HHmmss.jpg / VID_…mp4 from fileCreatedAt, legacy array & {assets} accepted),
  thumbnail(), originalSize() via Range bytes=0-0 Content-Range, openOriginal(offset) with Range +
  200-skip fallback (FilterInputStream disconnects on close). parseIso accepts epoch ms/s, offset
  ISO and zone-less LocalDateTime as UTC.
- data/ImmichFs.kt: read-only Fs for storage id "immich": "/" = month buckets (cache of bucket
  name→timeBucket), bucket = assets (ImmichFs.uniqueNames + remember path→asset), stat size from
  listing or lazily originalSize, openRead streams original at offset; write ops →
  FsException.Unsupported. FsFactory.resolve/openPrivate return ImmichFs while signed in → the
  existing ImageViewer (decodeSampled via fs, PhotoExif EXIF, share, print), siblings swipe list,
  and PlayerScreen (FsUriDataSource stat + openRead Range) all work on Immich assets.
- ui/ImmichScreen.kt: login form (Server address, Email, Password, Sign in button with spinner,
  error line) → library: account line "Name · server", per-month blocks (month label + count,
  lazy per-bucket load with small error+Retry), 3-column thumbnail grid via ImmichApi.thumbnail
  (memory LRU 160 + filesDir/immich_thumbs cache + Semaphore(4)), video badge; tap photo →
  image?storage=immich&path=…, video → play?storage=immich&path=…; Refresh + ⋮ Sign out.
  ErrorState/LoadingState/EmptyState reused. Home card "Immich" after Vault; route "immich".
- AndroidManifest: android:usesCleartextTraffic="true" (proper attribute inside <application> —
  the first edit mistakenly put it after the tag's '>'; verified in the APK with aapt2).
- i18n: ids 0458-0468 (Immich, Server address, Email, Sign in, Sign out, login intro, card
  subtitle, Connection timed out, Cannot connect to the server, Cannot find the server, No photos
  or videos on this server) added en/gr/es/pt/pt-BR; gen_tr regenerated.
- Device (Redmi): dummy credentials → "Incorrect email or password" (server reachable);
  user signed in on the phone → "Nick · http://192.168.2.45:2283"; month headers with counts;
  thumbnails render; tapping IMG_20261218_151852.jpg opened the viewer with the picture drawn,
  Picture info showed Dimensions/Date taken/Camera/Exposure/Aperture/ISO; swipe → next photo
  IMG_20261218_095850.jpg; VID_20261020_095531.mp4 opened the landscape player (ExoPlayer init,
  frame drawn, no errors in logcat). 112 tests still green (no new unit tests).
- Known limits for now: asset names are synthesized from the timestamp (bucket DTO has no
  names); read-only (delete from the viewer ends in a "Delete failed: … unsupported" toast);
  no albums / search / upload; grid fixed at 3 columns; sign-out not exercised on the device.

## 1.0.27 (code 29) — release: read-only Immich integration (email + password)
- Publishes 381ef6f (unreleased section above): ImmichApi + ImmichFs + ImmichScreen, Home Immich
  card, immich route, manifest usesCleartextTraffic, strings 0458-0468. README status 1.0.27 and
  new "Immich (read-only)" section. 112 tests green.
- Release: Releases/FileManager-1.0.27-release.apk 11,377,760 B md5 8185645be0a0fb7970ccfdcffa3b8fc7
  sha256 c0fe9bd17a7a5ce9bcaa9bc62906d22a52e883743935f55a6888d083a0f28181 (release key, cert
  0a075e82…).

## Unreleased (after 1.0.27) — System storage, Video/Audio info, Select all

**System storage (root option).** Android's SELinux policy denies an app the listing of "/" itself
(access denied, no root in this app), while /system, /vendor, /product, /system_ext, /odm, /etc and
/mnt are readable. So a new read-only storage id `system` is rooted at "/" and LocalFs gained an
optional `rootEntries` list: the listing of the root shows those seven real directories (stat from
"/", paths are real, everything below navigates normally; /system/vendor etc. follow the symlinks).
Home gets a "System storage" card and Storage analysis a "System storage" card (used of total of the
system partition via StatFs(Environment.getRootDirectory())) that opens the same root browser.
Writes are hidden for this storage: no FAB, no Paste, selection toolbar drops Cut/Delete
(SelectionActions canModify = false), entry menu drops Cut/Compress/Extract/Rename/Delete; Copy,
Share, Open with, Print, Details stay. StorageLabel("system") = "System storage".
Files: LocalFs.kt (rootEntries, default null), FsFactory.kt (STORAGE_SYSTEM, SYSTEM_ROOT_ENTRIES,
localFs()), StorageLabel.kt, StorageAnalyzer.kt (systemUsedBytes/systemTotalBytes),
StorageScreen.kt (onOpenSystem), HomeScreen.kt, FileManagerApp.kt, StateUi.kt, BrowserScreen.kt.
Cost: a fixed short list at "/" rather than a real listing; the literal root stays unlistable
without root (out of scope).

**Video info / Audio info (like Picture info).** PlayerScreen gets an Info (i) button: in the audio
Scaffold top bar before the CC button, and in the video controls overlay row before CC. The dialog
(title "Video info" or "Audio info") lists Size, Duration, Resolution, Video codec (+ codecs
string), Frame rate, Video bitrate, Audio codec, Channels (Mono/Stereo/N channels), Sample rate,
Audio bitrate, Container (MP4/MKV/WebM/MOV/3GP/MP3/FLAC/Ogg/WAV), Total bitrate = size*8/duration
(always computable, covers MKV where the player reports no track bitrate). Track formats come from
the player's selected tracks (MediaInfo.selection on the main thread at tap time), the file size
from Fs.stat on IO — works for SMB/SFTP/Immich too since it is the same Fs. Known: .mov with
Dolby Vision showed codecs "dvhe.08.04"; mapped video/dolby-vision to "Dolby Vision". MKV from
ExoPlayer had no frame-rate/track-bitrate rows (Total bitrate still shown).
Files: data/MediaInfo.kt (new), ui/PlayerScreen.kt (openInfo, MediaInfoDialog). 3 unit tests.

**Select all.** Browser: in the normal ⋮ menu (after Show hidden files) and at the top of the
selection ⋮ menu, selects all currently shown entries (respects search/hidden filter): sets
selected = shown paths. Media screen: same in the normal ⋮ menu (after the album list) and in the
selection ⋮ menu (SelectionActions more), selects shown items (album filter applied). Device
checked on Redmi: browser 18 selected at internal root; Videos 58 selected.

**i18n** strings 0469-0490 (22 strings) in en/gr/es/pt/pt-BR; tools/gen_tr.py run.
**Tests** 116 green (112 + 3 MediaInfoTest + 1 LocalFsTest virtual-root).

## Unreleased (after 1.0.27) — optional root mode (su / Magisk) for System storage

User: "yes and while you're doing that i'll add magisk on redmi note 9 pro."
- Settings gets a "Root" section with a "Root access" switch (off by default, persisted as
  Prefs.rootEnabled / settings key root_enabled). Turning it on asks for confirmation (dialog
  warns about banking apps / Play Integrity and that root is only requested when System storage is
  opened); Enable runs `su -c "id -u"` — prints "Root granted" and keeps the switch on only when
  the output is 0, otherwise "Root granted"/"Root shell not available"/"Root not granted" toast and
  the switch stays off.
- core/fs: RootShell.kt (ShellResult, RootShell interface, SuRootShell = ProcessBuilder("su","-c",
  script)) and RootFs.kt — an Fs over the real filesystem through the root shell: stat/list via
  toybox `stat -L -c '%s|%Y|%i'`, list NUL-separated records over `for f in * .*` (hidden files and
  dirs, symlinks followed, dangling skipped), openRead `cat` / `tail -c +N` for offsets, openWrite
  `cat >` / `cat >>` / Resume checks size then `truncate -s offset` + `cat >>` (resume = truncate to
  offset, O(1)), mkdir -p, delete rm/rmdir/rm -rf, rename mv -f (existence pre-check when replace
  is false), setMtime `touch -d @epoch`. Errors mapped from stderr to FsException (no such file →
  NotFound, permission denied → AccessDenied, else Other with the stderr line, e.g. "Read-only file
  system"). Streams: RootInputStream/RootOutputStream wrap the su process pipes, surface a failed
  exit as FsException at EOF / on close, and destroy the process when closed early.
  Device toybox 0.8.6 quirks checked on the Redmi: `dd oflag=seek_bytes` unsupported (hence
  truncate+append), `stat -c`, `tail -c +N`, `truncate -s`, `touch -d @epoch`, `mv -n`, `rm --` all
  work. SELinux still denies listing "/" without root.
- FsFactory: systemFs() = RootFs(SuRootShell) when Prefs.rootEnabled.value else the read-only
  LocalFs virtual root; used by resolve() and openPrivate() (transfers / compressor go through
  openPrivate). BrowserScreen: collect rootEnabled, key `fs` remember on it, readOnlyStorage =
  system && !rootEnabled (so with root the FAB / Paste / Cut / Delete / Rename / Compress come back;
  writes to a read-only partition fail with the shell's "Read-only file system" message).
- Strings 0491–0498 (Root, Root access, desc, Enable root access?, warning, Enable, Root granted,
  Root not granted, Root shell not available) ×5 langs.
- Tests: RootFsTest (5, running the scripts through the host /bin/sh): roundtrip + listing order +
  offset read, names with quotes/spaces, append + resume + resume-too-far, rename no-clobber /
  replace, delete recursive/non-recursive + setMtime + NotFound. 121 tests green.
- Device: debug installed on Redmi; Settings → Root → switch shows the confirmation; Enable with no
  su installed closes with the switch staying off (root_enabled false in prefs), no crash. Root-on
  path awaits Magisk install by the user.

### Root mode verified on the Redmi (Magisk 31.1, LineageOS 13)
- Magisk 31.1: su lives at /product/bin/su (on the app PATH: /product/bin first). A fresh install
  did NOT prompt when the app ran su -c: `su -c "id -u"` (also from adb shell / run-as) returned
  "Permission denied" (exit 13) immediately, Magisk Logs empty, Superuser list empty. Granting is
  manual in Magisk 31: Superuser tab -> FAB "Grant Superuser" -> app picker (filter) -> tap the app
  row; the row then shows in the Superuser list (detail screen has "Revoke"). (An off-target tap
  granted Gboard; revoked it via the Revoke dialog OK.) After granting File Manager,
  run-as com.nikosm.filemanager su -c 'id -u' returned 0.
- App flow: Settings -> Root -> switch -> Enable with Permission denied now shows the hint
  "Root not granted — grant this app in the Magisk app (Superuser → Grant Superuser), then enable
  again" (new id 0500) and leaves the switch off. After the manual grant: Enable -> probe 0 ->
  root_enabled=true in prefs.
- With root on, System storage listed the real root via RootFs: data, data_mirror, debug_ramdisk,
  dev, etc, linkerconfig, lost+found, metadata, mnt, odm, odm_dlkm, oem, proc, product, sdcard,
  storage, sys, system… and the FAB/New folder came back.
- Write test: /data -> /data/local/tmp -> FAB New folder -> "afm_app_test" created (root:root
  drwxr-xr-x) and shown in the listing; the same via CLI from the app uid also worked. Test folders
  removed afterwards through su rm -rf.
- Read-only test: /system -> New folder -> "afm_sys_test" -> snackbar "Could not create folder:
  /system/afm_sys_test: mkdir: '/system/afm_sys_test': Read-only file system". (First in-app attempt
  missed Create because the keyboard shifted the dialog; tap positions must be re-read after the
  keyboard opens.)
- i18n: ids are 0491-0499 (9 rows, not 8); a first edit wrongly overwrote 0492/0494. Fixed:
  0492 Root access, 0493 new desc (with the Magisk manual-grant note), 0494 Enable root access?,
  0495 new warning (same note + then try again), 0499 Root shell not available, 0500 hint above;
  Tr.kt regenerated. 121 tests green.

## Unreleased (after 1.0.27) — vault fingerprint unlock survives sensor lockouts / invalidated Keystore key

User report (daily driver, 2026-12-21): "many failed attempts (dust in the sensor or misaligned) caused
the app to revoke the fingerprint on vault". Diagnosis on the device: `/sdcard/Vault/.vault/meta`
(timestamp 07:19) has NO biometricNonce/biometricWrap — `VaultBiometric.unlock()` writes
`withoutBiometric()` + `reset()` when the Keystore key is missing or `KeyPermanentlyInvalidatedException`
is thrown at `cipher.init`. Also the "Unlock with fingerprint" button required
`VaultBiometric.isAvailable(context)` (canAuthenticate == SUCCESS), which is false during a sensor
lockout (BIOMETRIC_ERROR_HW_UNAVAILABLE) — so the button vanished, looking like a revoke.
Fix:
- `VaultMeta` gains `biometricWanted: Boolean` (encoded as "biometricWanted"; decode falls back to
  `hasBiometric()` for metas written before the flag). `withBiometric()` sets it; `withoutBiometric()`
  (user switch off) clears wrap + wish; new `resetBiometric()` drops the dead wrap but keeps the wish.
- `VaultBiometric.unlock()`: missing key or KeyPermanentlyInvalidatedException (init, doFinal) →
  `resetBiometric()` + `reset()` + message "Fingerprint unlock was reset — unlock with the password
  and verify your fingerprint to turn it on again" (replaces "Fingerprint changed — unlock with the
  password", id 0425). `enroll()` uses `encryptCipher()` which replaces an invalidated old key;
  `.withBiometric()` keeps biometricWanted=true.
- `UnlockSection`: fingerprint button shown whenever `meta.hasBiometric()` (no isAvailable check) so
  a lockout shows the prompt's own "too many attempts" message instead of hiding the button; meta is
  state and re-read on unlock error. After a successful password unlock, if
  `biometricWanted && !hasBiometric()` → `VaultBiometric.enroll()` once (BiometricPrompt) to re-wrap
  the vault key; cancel/err just opens the vault and retries on the next password unlock.
- `VaultSettingsScreen`: status() distinguishes ERROR_NONE_ENROLLED ("No fingerprint is set up on this
  phone.") from other non-success (new 0501 "Fingerprint sensor is temporarily unavailable — try
  again later."); note (0502) when wanted && !bioOn: "Fingerprint unlock was reset — it will be
  enabled again after the next password unlock."
- i18n: 0425 reworded, 0501 + 0502 added, ×5 langs. Test: VaultCryptoTest
  biometricWishSurvivesKeyInvalidation + roundtrip assertions. 122 tests green.
- Installed the release-signed build (same cert 0a075e82…, product versionName still 1.0.27) on the
  daily driver over 1.0.27; the existing meta predates the flag, so the user must unlock with the
  password and turn fingerprint unlock on once in Vault settings.

## 1.0.28 (code 30) — release: System storage (+ optional root), Video/Audio info, Select all, vault fingerprint reset fix

Ships the four unreleased commits after 1.0.27: System storage (virtual root view, read-only;
de48776), optional root mode via su/Magisk with the Settings toggle + Magisk 31 manual-grant
guidance (938f8fd, c28a0d3) and the vault fingerprint fix (4641b1a; biometricWanted flag, button
visible during lockout, auto re-enroll after password unlock). README status 1.0.28 + sections for
System storage/root, Video/Audio info, Select all, vault fingerprint behaviour, Root settings row,
Known limits updated. 122 tests green. Version 1.0.28 (30).

## Unreleased (after 1.0.28) — Open with chooser + remembered app per extension; more text extensions

User: "Can the app 'Remember open with' by extension? On unknown files is a 'list' possible installed
apps to open the file with? can i read a .bat or .py file with our text editor instead of the toast
'no viewer for .bat yet'?"
- TEXT_EXTENSIONS extended (bat, cmd, ps1, psm1, vbs, reg, cfg, c, h, cpp, hpp, cs, rs, go, php, rb,
  pl, lua, r, sql, srt, ass, ssa, vtt, tex, env, mk, cmake, kts, jsx, tsx, dart, swift, scala,
  groovy, proto, diff, patch, rst, vue, desktop, htm, bash) so .bat/.py/etc open in the text editor
  on tap; fileIcon uses the extension sets (new AUDIO_EXTENSIONS); StorageAnalyzer DOC list matches.
  FormatTest (scriptsAndConfigsOpenAsText) added. 123 tests green.
- OpenWith.kt rewritten: OpenWithApp(component, label); openWithApps(context, name) = PM
  queryIntentActivities(ACTION_VIEW, mimeTypeOf(name)) minus this app, deduped, sorted by label;
  openWithIcon bitmap; prepareOpenWithFile (local in place, remote → cacheDir/openwith copy);
  launchOpenWithApp (explicit ComponentName, FLAG_GRANT_READ_URI_PERMISSION) kept; old
  launchOpenWith (system chooser) still used by MediaScreen/PlayerScreen.
- New OpenWithDialog.kt: OpenWithRequest(path, apps). Dialog "Open with" shows file name, a "Text
  editor" row when the file has no built-in viewer, one row per app (icon + label), a "Remember
  for .ext" switch (default on) + note, Cancel.
- Prefs: open_with_<ext> (component flattenToString) + open_with_label_<ext>;
  openWithDefault/openWithDefaultLabel/setOpenWithDefault(null = forget).
- BrowserScreen: unknown extension tap → openWithEntry(entry) (no more "No viewer for .ext yet"
  snackbar): uses the remembered app for the ext if it still handles the file (stale/uninstalled
  default is forgotten), else shows the dialog. Entry menu: "Open with <label>" + "Open with…"
  when a default exists, otherwise "Open with…"; both wired to openWithEntry(ask=true/false).
  Picking an app with the switch on saves it for the extension; switching it off forgets any
  existing default (and opens the picked app once). Selection ⋮ "Open with" uses the same path.
- i18n 0503–0507 (Open with…, Text editor, Remember for, note, No app…) ×5 langs.
- Device-verified on Redmi: .bat opened in text editor with content; .xyz showed chooser with Text
  editor row → opened editor; PNG menu "Open with…" listed Gallery×2, OpenDocument Reader,
  PhotoEditor, Termux with Remember for .png; picking Termux stored pref + opened Termux; menu then
  "Open with Termux" + "Open with…"; tapping "Open with Termux" opened Termux directly; switch off +
  Gallery opened Gallery, pref removed, menu back to "Open with…". Test files removed afterwards.
  Release APK built (unreleased; version still 1.0.28). /tmp/ui.sh + /tmp/tap.py had been wiped and
  were recreated (tap.py now honours DEV env).

## Unreleased (after 1.0.28) — wide archive support: 7z, rar, tar + all compressors, single-file streams

User: "pls add a decompress option for 7z, z, tar,zip,rar the known and not so known ones too".
- New engine ui/Archives.kt (replaces the small engine in ArchiveScreen.kt): a suffix table (longest
  suffix wins) resolves container + outer compressor + stem:
  zip/jar/war; tar (+ .gz/.tgz, .bz2/.tbz2/.tbz/.tb2, .xz/.txz, .lzma/.tlz, .zst/.tzst, .lz4,
  Z/.taz, br); 7z; rar; ar/.deb; cpio; arj; single-file gz, bz2, xz, lzma, zst, lz4, br, Z.
  isArchive() = specOf != null (drives tap, "Extract here", share routing).
- Streaming containers via commons-compress (ZipArchiveInputStream, TarArchiveInputStream,
  ArArchiveInputStream, CpioArchiveInputStream, ArjArchiveInputStream); decompressors
  Gzip/BZip2(concat)/XZ(xz dep)/LZMA/Z/ZSTD/LZ4 framed/Brotli(brotli dec dep).
  7z via SevenZFile.builder().setFile (xz dep for LZMA2); rar via junrar 8.1.2 Archive
  (RAR4 + RAR5, getInputStream per header). 7z/rar need random access → archive copied to a cache
  temp file (copyToTemp) then deleted.
- Zip-slip protection kept (safeRelative); "." / "./" tar entries ignored (benignRootEntry) and not
  counted as skipped; tar symlinks/hard links and unreadable arj entries skipped; zip encryption
  flag and rar isEncrypted and message-based password detection → "This archive is password-protected
  — passwords are not supported." (id 0508 ×5). New signatures: listArchive(fs, path, cacheDir),
  extractArchive(fs, path, cacheDir, onProgress) (BrowserScreen + ArchiveScreen pass context.cacheDir).
- Dependencies added: xz 1.13, junrar 8.1.2, brotli dec 0.1.2 (catalog entries, app implementation).
  commons-compress 1.28 already pulls commons-io 2.20 + commons-codec.
- zstd: zstd-jni has no Android binaries (glibc linux only) and aircompressor 2.0.3's
  ZstdInputStream crashed on device with NoSuchFieldError sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET
  (Android's Unsafe lacks it). Solution: vendored libzstd 1.5.7 decompress-only sources in
  app/src/main/jni/zstd (common + decompress), app/src/main/jni/zstd_jni.c (ZSTD_DStream
  create/free/decompressStream step) → CMake target zstdJNI (static zstdd, ZSTD_DISABLE_ASM) →
  libzstdJNI.so in the APK; ui/ZstdDecoder.kt = ZstdDecoder object + ZstdInputStream (concatenated
  frames, truncated-stream errors). Archives.kt zstdStream var lets host unit tests swap in
  aircompressor's stream (aircompressor now testImplementation only).
- Tests: ArchiveTest (5 tests): name classification (31 names + negatives), zip + zip-slip +
  no-overwrite "(2)", tar/tar.gz/tar.bz2/tar.xz/tar.lzma/tar.lz4/tar.zst, single gz/bz2/xz/lzma/lz4/
  zst, 7z roundtrip. Total 128 tests green.
- Device-verified on Redmi (debug): t.7z listed (9 entries) and extracted into t/; zip, tar.gz,
  tar.xz, tar.bz2, tar.lz4, tar.zst, gz/bz2/xz/lz4/zst/br single files, rar4 (sample, 0-byte entry)
  and rar5 (sample payload.bin, sha256 == host 7z output) all extracted; summaries correct ("t (N)").
  Test archives removed from the Redmi afterwards.

## Unreleased (after 1.0.28) — player: "Open with…" fallback on playback errors

User: "could i play a 3gp file (just as an example) in the app? if not will the app show me to play
it vlc if it's installed?"
- 3gp is already in MEDIA_EXTENSIONS / VIDEO_EXTENSIONS → opens in the built-in ExoPlayer (media3's
  3GP/MP4 extractor). Device check Redmi (ffmpeg-made files): H.263+AAC 3gp and H.264+AAC 3gp both
  played (0:03, landscape player).
- PlayerScreen: playback errors were text only. Now the error overlay is a centred Column with the
  error text plus an **"Open with…"** OutlinedButton → same in-app OpenWithDialog (app list with
  remember-for-.ext; no Text editor row). Picking an app → Prefs.setOpenWithDefault (if remember) +
  launchOpenWithApp. The audio "no decoder" notice's Open with button uses the same dialog.
- Device check: broken.mp4 → "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED: Source error" + Open with…
  → dialog listed Gallery, Termux, VLC + Remember for .mp4 → VLC launched; valid h263.3gp via
  long-press → Open with… → VLC opened in VideoPlayerActivity. Test files and the .mp4 pref removed.
- No new strings (reused Open with… / Open with). Tests unchanged at 128 green.

## Unreleased (after 1.0.28) — general rule: unsupported file → offer another installed app

User: "the general idea is this if the file is not suppported in the app we look if some other app
can do it."
- New composable OpenWithFallbackButton(storageId, path, label = "Open with…", dark, textButton,
  onFailed) in OpenWithDialog.kt: an OutlinedButton (or TextButton in a notice row) that opens the
  in-app OpenWithDialog for the file; picking an app remembers it for the extension if the switch
  is on (Prefs.setOpenWithDefault) and launches it (launchOpenWithApp).
- Used on every built-in viewer failure state:
  PlayerScreen error overlay (dark) + the audio-no-decoder notice (textButton "Open with");
  ImageViewerScreen ZoomableImage decode error (dark; storageId passed to ZoomableImage);
  PdfViewerScreen load/render error (dark); ArchiveScreen "Could not open that archive";
  TextEditorScreen read error (Row: Retry + Open with…). Removed PlayerScreen's local copy.
- Broken .zip used to show "Empty archive": openStreamArchive now checks the PK signature for ZIP
  (Not a zip archive → error state → fallback button).
- Device checks on Redmi: broken.png → "Could not decode this image" + Open with… → chooser
  (Gallery×2, OpenDocument Reader, PhotoEditor, Termux; Remember for .png); broken.pdf → "Not a
  readable PDF…" + Open with…; broken.zip → "Not a zip archive" + Open with…; broken.mp4 → error +
  Open with… → VLC. Test files removed.
- Tests 128 green.

## 1.0.29 (code 31) — release: Open with chooser + remembered app per extension, wide archive support, viewer failure fallback

Ships the six unreleased commits after 1.0.28:
- d1163b1 Open with chooser (installed apps for the file's MIME, Remember for .ext, Text editor row
  for unknown files), .bat/.cmd/.ps1/.reg/.py and other script/config extensions are text, document
  icon + Storage analysis Documents.
- 8fd100a wide archive engine: zip/jar/war, tar (+ gz/tgz, bz2/tbz2/tbz, xz/txz, lzma/tlz,
  zst/tzst, lz4, Z/taz, br), 7z, rar (RAR4/RAR5 via junrar), ar/deb, cpio, arj, single-file
  gz/bz2/xz/lzma/zst/lz4/br/Z; bundled libzstd 1.5.7 decompress-only JNI (libzstdJNI.so) for zstd
  (aircompressor crashes on Android: sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET); xz/junrar/brotli deps.
- 132939a player "Open with…" on playback errors + audio-no-decoder notice.
- c482cb8 OpenWithFallbackButton on every viewer failure (player, image, PDF, archive, editor),
  ZIP PK signature check (broken zip = "Not a zip archive" not "Empty archive").
README status 1.0.29 (code 31) + new "Open with (other apps)" section; archives section already
updated. Version 1.0.29 (31). Tests 128 green.

## Unreleased (after 1.0.29) — installer shows the already-installed version and dates

User: "On installing an apk file within our app can display the installed version if the app is
already installed? eg 'installed version is 1.0.1 installed on 25/12/26'".
- AppInstaller.kt: InstalledPackageInfo(versionName, firstInstallTime, lastUpdateTime) +
  installedPackageInfo(context, packageName) via PackageManager.getPackageInfo (null when
  NameNotFoundException).
- InstallerScreen: after prepareInstall loads `installed`; below the APK/package/version line:
  "Installed version <ver> · installed on <firstInstallTime> · updated on <lastUpdateTime>" (the
  updated part only when lastUpdateTime > firstInstallTime + 60 s), or "Not installed on this
  phone". Refreshed when InstallEvent.Finished arrives (after a successful install the version and
  dates update).
- Strings 0509–0512 (Installed version, installed on, updated on, Not installed on this phone) ×5
  langs. Redmi check: opening own debug APK showed "Installed version 1.0.29 · installed on 14 Dec
  2026, 12:01 · updated on 23 Dec 2026, 09:40". 128 tests green. Version still 1.0.29 (unreleased).

## Unreleased (after 1.0.29) — code review of the recent features: four logic fixes

User: "nothing more, can you check for bugs and logic errors?"
- OpenWithFallbackButton (player/image/PDF/archive/editor fallback): picking an app with the
  "Remember for .ext" switch OFF now forgets an existing remembered default, like the browser's
  Open with dialog already did.
- RAR extraction: symlink entries (Unix S_IFLNK in FileHeader.fileAttr: 0xA000 mask) are skipped
  and counted, instead of being written as empty files (tar links were already skipped). Device
  check on junrar's rar5-links sample: "Extracted 5 file(s), 4.8 KB …, skipped 2 unsafe entries".
  Note: junrar 8 gives 0-byte streams for RAR hard links (no API to detect them) → they still
  become empty files; documented limitation.
- ZstdInputStream: a truncated or 0-byte .zst could end silently (EOF) when the stream ended right
  after a read returned data; it now tracks the zstd frame hint and throws "zstd: truncated
  stream" when input ends mid-frame. Device check: 12-byte truncated zst → "ERROR zstd: truncated
  stream".
- installedPackageInfo(): catches any exception (not just NameNotFoundException) → null.
- Reviewed and found OK: archive suffix resolution (longest-first), zip PK check + mark/reset,
  single-file extraction naming/uniqueness, zip-slip / benign "./" handling, 7z temp file cleanup,
  password error mapping, openWithApps dedupe/self-exclusion, launchOpenWithApp explicit intent +
  URI grant, openWithEntry stale-default forgetting, InstallerScreen refresh on Finished, player
  error overlay, vault resetBiometric/enroll flow, RootFs quoting/parsing. 128 tests green.

## Unreleased (after 1.0.29) — non-text guard in the editor (encrypted/binary ".json" crash report)

User: "whenever i try to read an encrypted json file the app crashes (a backup export of my other
app)".
- Could not reproduce a crash on the Redmi (Android 13, debug): 4 KB random bytes named .json,
  UTF-16LE-BOM + random, Latin-1 0x80 run, base64 JSON — all opened with the app alive (the
  uiautomator dump crashes on U+0000, the app does not). Root cause on the daily driver (Android
  16) not known yet — stack trace requested.
- TextCodec.looksBinary(text): NUL character, or > 3 % C0 control chars (tab/newline/CR/FF
  excluded) in the first 8192 chars → binary. TextEditorScreen: binary content is NOT put in the
  editor; shows ErrorState "This does not look like a text file" / "It may be an encrypted or
  binary file. You can still try to view it as text." with buttons "Show as text" (forceText →
  view raw anyway) and Open with…. Strings 0513–0515 ×5. Test binaryContentIsDetected (129 tests).
- Redmi check: random bin.json → notice shown; Show as text → editor with the bytes, app alive.

## Unreleased (after 1.0.29) — editor: large text opens in a read-only paged viewer (ANR on 1.34 MB JSON)

User: "whenever i try to read an encrypted json file the app crashes" then placed the file:
voice_assistant_backup_1798012389463.json, 1,340,682 B, valid UTF-8 JSON (encrypted/salt/iv/
iterations/ciphertext, 100% printable → the binary guard does not apply).
- Reproduced on the Redmi: opening it in the single BasicTextField caused an ANR ("Input
  dispatching timed out ... waited 5006ms"), which on the daily driver looks like a crash.
- Fix: TextEditorScreen has MAX_EDIT_CHARS = 100_000: longer text is shown by PagedTextView —
  a read-only LazyColumn of 2000-char chunks (chunkText prefers a line break in the second half,
  hard-splits very long lines), with the note "Read-only view (file is too large to edit)" and
  Save disabled; Print still uses the full text. MAX_EDIT_BYTES 2 MB error stays for larger files.
  String 0516 ×5. Tests chunkTextSplitsOnLineBreaksAndKeepsTheText / chunkTextHardSplitsALongLine
  → 131 tests green.
- Redmi check: va_backup.json → read-only banner, chunks render (ciphertext in dump), scrolling
  works, no ANR. Test file removed from the phone.

## 1.0.30 (code 32) — release: installer installed-version line, review fixes, editor binary guard & large-text viewer

Ships the four unreleased commits after 1.0.29:
- bca1fd9 installer screen shows the already-installed version with install/update dates.
- a84eaac review fixes: OpenWithFallbackButton switch-off forgets the default; RAR symlinks skipped;
  zstd truncated-stream error; installedPackageInfo tolerates lookup failures.
- 2184f0c TextCodec.looksBinary + editor non-text notice (Show as text / Open with…).
- 0a08426 editor read-only paged viewer for text over 100,000 chars (PagedTextView, 2000-char
  chunks) — fixes the ANR/crash opening a 1.34 MB encrypted JSON backup.
README status 1.0.30 (code 32) + Apps installer line + Text editor bullet (`Strings 0509–0516 ×5
languages). 131 tests green.

## Unreleased (after 1.0.30) — backup restore always failed: AAD included the nonce

User: "restoring a backup file on my other device fails with 'wrong password or not a backup
file', pixel 6a is attached."
- File: /sdcard/Download/Telegram/filemanager-backup-20261223-1024.fmbk (2492 B) — header valid:
  FMBKUP01, v1, 600000 iterations, salt, nonce, 2451 B ciphertext. So the file is fine.
- Bug in BackupManager.restoreBytes: after reading the nonce it computed
  `header = bytes[0..p)` (41 bytes: magic+ver+iters+salt+NONCE) and authenticated
  AAD_PREFIX + that, while export signed AAD_PREFIX + header BEFORE the nonce (29 bytes). Tag
  mismatch on every restore, on every device, with the right password → BadBackup → "Wrong
  password or not a backup file". Restore had no unit test, hence unnoticed.
- Fix: pure BackupManager.encryptBytes(plain, password, iterations) / decryptBytes(bytes,
  password); decrypt uses headerEnd = after salt: AAD = AAD_PREFIX + bytes[0..headerEnd), nonce
  read from headerEnd, ct after nonce. export/restoreBytes call them. BackupCodecTest (3 tests:
  round-trip, wrong password, tampered header/salt/nonce/ciphertext/short/empty) → 134 tests green.
  Fixed release (same versionCode 32 / 1.0.30 label) installed over 1.0.30 on the Pixel 6a
  (2026-12-23 10:29). User asked to retry restore with their password.

## Unreleased (after 1.0.30) — batch: save-to chooser, scroll memory, content sniffing, nested/entry archives, thumbs DB, editor options

User batch (six requests):
1. **Shared file save destination**: `ACTION_SEND`/`SEND_MULTIPLE` used to save into the active tab
   folder or Download. Now `incomingPending`/`incomingStorage` state shows a "Save to…" dialog:
   pick a storage (same list as vault move-out), then `FolderPickerDialog` (start `/`, can create
   a folder), then `saveIncoming(...)`; toast "Saved N file(s) to <folder>". Dismissing saves nothing.
2. **Scroll position**: `BrowserScreen` kept no LazyList/LazyGrid state; loading swaps the list out
   and going into a subfolder and back re-composed it at the top. Fix: `listStates`/`gridStates`
   maps keyed by path string (per storage) hold `LazyListState()`/`LazyGridState()` passed to the
   LazyColumn/LazyVerticalGrid, plus a `loadedPath` guard so the LazyColumn is never composed with
   the previous folder's entries under the new path (that clamped the remembered scroll to 0).
   Verified on the Redmi: scrolled m2 to d30..d40, entered d30, Back -> d30..d40 again.
3. **Content sniffing** (`ui/Sniff.kt`): `Sniff.kindOf(head)` (512 bytes; tar `ustar` at 257) for
   archives (7z, rar, zip, gzip, bzip2, xz, zstd, lz4, Z, tar, ar, cpio, arj), images
   (jpeg/png/gif/bmp/tiff/ico/webp/heif-avif), video (ftyp brands except audio/image ones,
   moov/mdat/wide, matroska/webm, flv, mpeg-ps/video, asf, mpeg-ts, avi), audio (flac, ogg, ID3,
   mp3 frame, amr, aiff, au, wav, M4A/M4B brands), PDF, UTF-16 BOM text, UTF-8 non-binary text.
   - `Archives.kt` `specFor(fs, path)` reads the head and overrides a name-only spec when the magic
     differs (renamed `.z` 7z, no-extension archive), and peeks through single compressors to
     recognise tar-inside-gz/xz/zst/... as TAR+comp. Name-matched specs keep their stem; sniffed
     ones drop only the last extension.
   - `BrowserScreen.dispatchOpen(name, path, kind)`: ext-based first, sniff only when the extension
     is unknown (apk stays apk). `PlayerScreen(forceVideo)` + route `play?...&video=1` tells the
     player an extensionless video is video; MediaScreen/Immich/shortcut routes pass the hint.
4. **Archive entries / nested archives**: `ArchiveScreen(storageId, path, onBack, onOpenKind)`;
   tapping a file row calls `extractEntryTo(fs, path, cacheDir, entryName, File)` (new in
   Archives.kt: zip/tar/stream containers, 7z, rar, SINGLE) into `FsFactory.tempRoot(context)`
   (cacheDir/archive_tmp, exposed as `FsFactory.STORAGE_TEMP = "temp"`, label "Temporary files"),
   sniffs the extracted file (name + bytes: archive/text/image/pdf/video/audio) and navigates via
   `onOpenKind(kind, "temp", path)` to archive/text/image/pdf/play viewers. Temp files are
   overwritten by name and cleared with the cache. Verified: outer.zip -> inner.zip (nested
   archive screen) -> pic.png (image viewer), notes.txt from .z -> editor.
5. **Thumbnails in SQLite** (`data/ThumbDb.kt`): `databases/thumbs.db`, table
   `thumbs(key TEXT PRIMARY KEY, data BLOB, bytes INTEGER, used INTEGER)`, auto_vacuum FULL,
   user_version 1, serialized by a lock; get touches `used` (throttled 60 s), broken blobs are
   deleted, prune drops rows unused >30 days or LRU beyond 100 MB. `Thumbs.kt` regular image/video
   thumbnails and `ImmichThumbs` (key `immich:<assetId>`) use it; vault thumbnails stay encrypted
   files in `.vault/thumbs`. On first prune the legacy `files/thumbs` and `files/immich_thumbs`
   folders are deleted. Verified on Redmi: 12 rows (123 KB) after browsing DCIM/Camera; old dirs gone.
6. **Text editor options** (`Prefs.editorTextSize/editorWrap/editorLineNumbers` = 14 sp/true/false):
   editor now holds a `TextFieldValue` (selection needed for find). Menu: Find in text, Wrap lines,
   Line numbers, Text size (Small 12, Medium 14, Large 18, Extra large 22). Find bar: field, n/m
   count, previous/next, close; `findMatches` (case-insensitive, non-overlapping) + a
   `VisualTransformation` highlighting all matches (current one orange); jump sets the selection
   and scrolls via `TextLayoutResult` line top / bounding box (both vertical and horizontal scroll
   when wrap is off). Wrap off uses horizontalScroll on the field (unbounded width = no wrap).
   Line numbers: gutter canvas drawing each logical line's number at its visual line baseline
   (`getLineForOffset`/`getLineBaseline`), so wrapped lines get no number of their own.
   Strings 0517-0531 x5 languages. `EditorFindTest`.
Tests: 141 (app 47, fs 21, sync 39, sftp 17, smb 6, vault 11) all green. Device: Redmi debug build
checked for all six items (share save into Download, renamed 7z, extensionless mp4/mkv/mpeg, nested
zip, archive entry open, editor options + find 1/22, scroll; thumbs.db rows).

## 1.0.31 (code 33) — release: backup restore fix + the six-item batch

Ships the seven unreleased commits after 1.0.30:
- 0801de7 backup restore AAD fix (restore authenticated the nonce in the header; now headerEnd = after salt like export; BackupCodecTest).
- 6290a69 shared files choose storage+folder ("Save to…"); per-folder scroll state; thumbnails in SQLite (ThumbDb, databases/thumbs.db).
- 14bac4a content sniffing (Sniff.kt; archives specFor by bytes, tar inside plain gz; extensionless media/text; player video hint) and archive entries opened from temp + nested archives (STORAGE_TEMP, extractEntryTo).
- e4b1122 text editor: text size, wrap, line numbers, find in text (Prevs 0517-0531).
- 09b320d scroll restore fix (loadedPath guard — stale entries clamped scroll to 0).
- 2e1dea9 README + DECISIONS for the batch.
Version 1.0.31 (code 33). 141 tests green (app 47, fs 21, sync 39, sftp 17, smb 6, vault 11).

## Unreleased (after 1.0.31) — batch 2: pull-to-refresh, office docs, parallel app backup, scroll restore across screens, cache cleanup, nested extract target, editor replace/undo, installer key check, vault auto-lock, video PiP

User batch ("go slow, test then continue"), each committed and checked on the Redmi debug build:
- ee300a3 **Pull to refresh** on the browser folder list: material3 PullToRefreshBox around the
  list; refreshFromPull() re-lists without setting loading (no spinner swap, no scroll clamp);
  EmptyState wrapped in a verticalScroll+BoxWithConstraints so an empty folder accepts the pull;
  string 0532.
- 1b59822 **Office documents**: OFFICE_EXTENSIONS/isOfficeDoc in Format.kt (doc, docx, docm, dot,
  dotx, xls, xlsx, xlsm, xlt, xltx, ppt, pptx, pptm, pot, potx, pps, ppsx, odt, ods, odp, odg,
  odf, odm, rtf); BrowserScreen.openEntry routes them to openWithEntry BEFORE sniffing (they are
  ZIPs and would have opened in the archive viewer); OFFICE_MIME table in OpenWith.kt checked
  before MimeTypeMap (devices without ODF/OOXML types); openWithApps dedupes per package (an app
  with several matching aliases shows once); remembered default falls back to the same package
  when the activity alias changes (ODR STRICT_CATCH ↔ CATCH_ALL) and refreshes the stored
  component; showOpenAsText off for office docs; fileIcon Description; FormatTest
  officeDocumentsAreRecognisedAndNotArchives.
- 5f207a6 **App backup in parallel**: AppsScreen busy = SnapshotStateList of packageNames,
  Semaphore(4) gate, one coroutine per app, doneNames summary → one snackbar ("Saved backups to
  Download/AppBackups (N)") or the single Saved message; failures name the app; string 0533.
- 54af423 **Scroll restore across a file visit**: new ui/BrowserScroll.kt (object, map key
  storage|path → Pos(index, offset) for list and grid separately, forget(), saves drop 0/0);
  BrowserScreen creates LazyListState/LazyGridState from the saved Pos when the remember map has
  no state for the path, keeps it updated with snapshotFlow and DisposableEffect onDispose;
  BrowserScrollTest.
- 7f72f35 **Media screens scroll restore**: MediaScreen list/grid states keyed
  "media|kind|sort|album" in BrowserScroll, same snapshotFlow/onDispose saving.
- c693cd3 **Cache**: FsFactory.clearTempRoot() called from MainActivity.onCreate next to
  clearOpenWithCache/clearShareCache; ThumbDb.totalBytes()/clear(); Settings → Cache card shows
  thumbnails DB + archive_tmp size with a Clear button (ThumbDb.clear, clearTempRoot,
  Thumbs.clearMemory, toast "Cache cleared (freed)"); strings 0534-0536.
- 74bed75 **Nested Extract here**: extractArchive(fs, path, cacheDir, destFs = fs,
  destParent = null, onProgress) writes via destFs into destParent; ArchiveScreen(extractTo:
  Pair<sid, folder>?) uses it (resolves destFs) and disables Extract here for temp without a
  target; archive route has xstorage/xpath args; FileManagerApp passes the outer archive's folder
  when opening an archive from another archive; unit test extractArchiveIntoAnotherFolder.
- a735b7a **Editor Replace + Undo/Redo**: replaceWith field row (Replace / Replace all), replace
  adds an undo snapshot, re-finds next match, "Replaced N" snackbar; undoStack/redoStack of
  TextFieldValue (cap 100), typing burst (<700 ms, ±1 char) coalesced, top-bar Undo/Redo
  IconButtons (AutoMirrored Undo/Redo), programmatic edits reset burst; strings 0537-0542.
- eceec54 + c75f253 **Installer key check**: ApkFileInfo.signerDigest (SHA-256 of base APK signing
  cert via getPackageArchiveInfo GET_SIGNING_CERTIFICATES), SignatureMatch {MATCH, DIFFERENT,
  UNKNOWN}, signatureMatch() compares with getPackageInfo(pkg, GET_SIGNING_CERTIFICATES),
  isSignatureMismatchMessage() catches UPDATE_INCOMPATIBLE / "signatures do not match",
  uninstallApp() (packageInstaller.uninstall else app details page). InstallerScreen shows the
  different-key notice + "Uninstall the installed app" button, maps mismatch failures, and
  refreshes installed + signature on ON_RESUME; strings 0543-0544. (Device: uninstall call threw
  and fell back to the app info page; acceptable.)
- 4bfc4ef **Vault auto-lock**: Prefs vault_lock_minutes (default 3; choices 0,1,3,5,10; setter
  validates), VAULT_IDLE_LOCK_MS const removed, FileManagerApp idle loop keyed on
  (vaultUnlocked, vaultLockMinutes), 0 = never; dropdown in Settings → Security ("Vault auto-lock")
  and in Vault settings (vaultLockLabel()); strings 0545-0551.
- 0e2f68d **Video PiP**: manifest supportsPictureInPicture; VideoPip object + MainActivity
  onUserLeaveHint → tryEnter(); PlayerScreen builds PictureInPictureParams with aspect ratio from
  ExoPlayer.videoSize (clamped 0.42..2.39, fallback 16:9), registers the action while video &&
  playing, PiP button in the video controls (Icons.Filled.PictureInPictureAlt), inPip from
  LocalConfiguration + isInPictureInPictureMode hides controls/notices, disables gesture
  pointerInputs, keys the full-screen bars effect on (video, inPip); string 0552.
Tests: 144 (app 50, fs 21, sync 39, sftp 17, smb 6, vault 11) green. README sections updated.
Version still 1.0.31 (code 33) / unreleased; next release 1.0.32.

## 1.0.32 (code 34) — release: batch 2

Ships the batch-2 commits after 1.0.31: ee300a3 pull-to-refresh, 1b59822 office docs via office apps,
5f207a6 parallel app backup, 54af423 + 7f72f35 scroll restore across file visits and media lists,
c693cd3 cache cleanup + Clear cache, 74bed75 nested Extract here target, a735b7a editor Replace/Undo/Redo,
eceec54 + c75f253 installer signature check, 4bfc4ef vault auto-lock time, 0e2f68d video Picture-in-Picture,
6ca40d1 docs. Version 1.0.32 (code 34), 144 tests green.

## Unreleased (after 1.0.32, next 1.0.33) — LibreOffice content:// filter, new text file keeps the typed name, third-party review fixes

- 2a98937 **Open with + LibreOffice**: LibreOffice's VIEW filter declares only Scheme "content"; a
  type-only query missed it. openWithApps now queries both the type-only intent and a placeholder
  `content://…` URI with the type, unions and dedupes per package. Daily driver: docx chooser lists
  Προβολή LibreOffice, launching it comes to the front. (Fixed release-signed test build installed
  over 1.0.32 on the daily driver; not published yet.)
- **New text file** dialog: name used exactly as typed (no ".txt" appended); hint updated ("Opened
  in the editor right away — add an extension like .txt if you want one", id 0558).
- Review fixes (Gemini list), group A (ae197fe):
  - MainActivity.onStop locks the vault only when no vault transfer is running (FileCopier.vaultTransfer).
  - VaultFs: openWrite refuses to replace a folder, commits the index before dropping the old blob,
    rolls back the index on a failed save; createDirectory/delete/rename/setMtime snapshot + rollback;
    rename refuses moving a folder into itself/its subtree; all mutations under VaultManager.indexLock;
    setMtime withContext(IO). VaultIndex methods @Synchronized + replaceWith().
  - VaultManager: changePassword checks the lockout and counts wrong attempts + registerSuccess;
    VaultMeta.rewrapPassword generates a fresh salt (test: newVaultWrapUnwrapAndChangePassword asserts
    salt changed); atomicWrite falls back to non-ATOMIC move then fsynced in-place write; pruneThumbs
    throttled to 5 s and builds FsPath from segments (no backslash split); lock() clears the openwith
    plaintext cache (appContext remembered in create/unlock); deleteForever/emptyTrash save the index
    first and delete blobs only after; rollback on failure.
  - FileCopier: `finished` SharedFlow (publishFinal on success/error/cancel); FileManagerApp collects
    it app-wide to raise askRemoveOriginals/askRemoveEncrypted (Handler moved off BrowserScreen's
    onCopyFinished); both delete handlers collect failures and Toast "Could not remove: …" (0553),
    "Vault is locked" (0554).
  - Installer: InstallEvent.Finished.uninstall flag (EXTRA_UNINSTALL in the uninstall PendingIntent),
    "Uninstalled ✓"/"Uninstall failed" (0555/0556) instead of "Installed ✓", Install button stays after
    uninstall; InstallConfirm holder + "Continue" button (0557) when the receiver could not start the
    confirm dialog (background activity launch); .apks entries with duplicate basenames get unique names.
  - SmbFs: rename tries DELETE+GENERIC_READ, falls back to DELETE only (directories); handle.close() in
    rename and OffsetOutputStream.close() instead of closeNoWait().
  - UpdateChecker: literal "Accept" header (was Tr.t("Accept")). Sniff: <12-byte ftyp → VIDEO (no
    IndexOutOfBounds; SniffTest). MainActivity launch token saved in savedInstanceState (not intent.hashCode()).
- Review fixes, group B (d79ca0f):
  - Trash: restore listing failure propagates (no empty-set overwrite), copyToFs rename replace=false;
    partial move returns failure "Moved N item(s), then failed: …".
  - HomeScreen pasteInto now runs the same clash check as the browser and shows the conflict dialog
    (Keep both / Replace / Skip).
  - Archives: uniqueExtractName propagates list errors; copyStream is suspend + ensureActive() each
    chunk; normalizedEntry strips "./" on both sides in extractEntryTo; extractArchive writes .part
    then renames (SINGLE + every entry), cleans the part on error/cancel.
  - ArchiveScreen: temp entry goes into a per-entry-name subfolder `e<hash>/<name>` (no basename
    collisions; "."/".." rejected).
  - OpenWith: cache copies are `<stem>-<sha256[:10]><ext>` (unique per storage+path) written via .part
    + rename; cleared on vault lock and by Settings → Cache (size includes the folder).
  - BrowserScreen refreshFromPull: result applied only if path/listKey are still the same
    (rememberUpdatedState).
  - TextEditor: highlightTransformation takes the match index (recomputed from the laid-out text),
    matchIdx clamped when matches shrink, undo/redo cleared on reload, Print only when loaded and not
    binary.
- Review fixes, group C:
  - ImageViewer: ZoomableImage remembers keyed by (storageId, path); decodeSampled reads files up
    to 16 MB once and decodes from memory (decodeSampledBytes); MediaScannerConnection.scanFile after
    deleting a local photo.
  - AppBackup: backupApk/backupApkPlus write .part + rename, empty apkPaths guard.
  - BackupManager: export openOutputStream(uri, "wt"); prefs restore only when the value type matches
    the setting already on the phone (samePrefType), Long→Int when needed.
  - ImmichApi: freshToken() under authLock (concurrent 401s share one login); parseBucket columnar
    reads originalFileName when present.
  - RootFs: stat treats dangling symlinks as present (`! -e && ! -L`); RootInputStream.close destroys
    then waitFor(2s).
  - SftpFs: keyPem type fixed (single nullable); key file chmod before writing the key.
  - FileTransfer: FileClipboard.remove(entry) after each moved source (partial moves keep only what
    stayed); REPLACE deletes an existing target first (file↔folder swap); listRecursive failures
    reported as entry errors.
  - Thumbs: vault thumbnails sealed with AAD "fmvault:thumb:v1" (old unauth files still decode once);
    single-read threshold lowered to 4 MB.
  - SettingsScreen: syncWifiOnly reschedule reads store.pairs() on IO. HomeScreen: StatFs moved to
    produceState(IO); bookmark location handles Vault / System / Immich.
- Not changed (noted): StorageAnalyzer still classifies .ts as video (TS files vs TypeScript),
  AppStore naming cosmetics, remaining hardcoded English snackbars in Browser/Apps/Player.
Tests: 144 green (app 50, fs 21, sync 39, sftp 17, smb 6, vault 11). Device smoke test not possible
after the changes (no phone attached when finishing; group A was compile+unit tested only).

## 1.0.33 (code 35) — release: LibreOffice open-with fix, new text file keeps the typed name, review fixes

Ships the commits after 1.0.32: 2a98937 (Open with queries content:// filters too — LibreOffice),
new text file dialog uses the typed name exactly (hint 0558), ae197fe + d79ca0f + 5825a4a
(third-party review fixes: vault background-lock guard, transactional VaultFs writes + rename cycle
check + index lock, password-change lockout + fresh salt, FileCopier finished events + app-level
vault prompts + delete error Toasts, installer uninstall result flag + Continue fallback + unique
.apks names, SmbFs directory rename + close(), Accept header, ftyp guard, stable launch token,
Trash restore safety, Home paste clash dialog, archives .part/rename + cancellation + ./ entries +
temp subfolders, Open with cache naming/cleanup, refresh race guard, editor highlight index/undo
reset/Print guard, ImageViewer keys/single read/MediaScanner, AppBackup .part, BackupManager "wt"
+ pref type check, ImmichApi relogin lock + names, RootFs symlink/waitFor, SftpFs keyPem/perms,
FileTransfer clipboard/REPLACE/walk failures, Thumbs vault AAD + 4 MB, Settings/Home threading,
new text file name), 0303cb4 docs. Version 1.0.33 (code 35), 144 tests green.

## Unreleased (after 1.0.33, next 1.0.34) — follow-up review fixes

Second review pass on the 1.0.33 batch:
- FileTransfer REPLACE: no pre-delete of the destination. Replacing a same-type file relies on copyTree's
  .part→rename; a type swap (folder ↔ file) renames the old target aside (".<name>.afm-old" unique) and
  renames it back if the copy fails, deleting the aside only after success. Same-folder Copy with
  REPLACE/SKIP skips (it would target the source itself); only Keep both (numbered copy) proceeds.
- Vault deferred background lock: VaultManager.lockOnBackground() (MainActivity.onStop) locks now or
  sets lockWhenIdle when a vault transfer is running; FileCopier's finally calls
  VaultManager.onVaultTransferFinished() which locks then; MainActivity.onResume cancels the pending
  background lock; create/unlock reset it.
- FileClipboard.remove(entry) posted to the main looper (Compose snapshot state must not be mutated
  from Dispatchers.IO).
- BackupManager pref restore stores by the existing setting type: Int/Long/Double widen/cast to
  Long/Float/Int as needed (no ClassCastException on getLong/getFloat).
- Installer confirm: needsContinue always true while a confirmation is pending (BAL may be suppressed
  silently); EXTRA_CONFIRM_PENDING removed; Finished (install or uninstall) always clears
  InstallConfirm.pending/needsContinue.
- VaultManager.lock(): clearOpenWithCache moved out of indexLock onto a background thread; whitespace
  typo HashSet<… >() fixed.
Tests: 144 green. Not published; version still 1.0.33 (code 35).

### Remaining low-priority items (same unreleased batch, after 09df17c)
- `.ts`: removed from Format TEXT_EXTENSIONS and StorageAnalyzer DOC (kept in video sets); tapping a .ts in the
  browser sniffs first: text → text editor, otherwise video (MPEG-TS) — FormatTest transportStreamExtensionIsOnlyVideo.
- SyncExecutor.transfer loop calls currentCoroutineContext().ensureActive() each chunk (cancelled sync stops
  mid-file instead of after the whole file).
- PlayerScreen gesture overlay labels localised: Tr.t("Brightness") / Tr.t("Volume") (ids 0559/0560 ×5).
- AppStore: password getter renamed storagePassword(storageId) (was literally named `String`),
  all 8 call sites updated; secretsSnapshot() return type Map<String, String> (non-null values).
- VaultTrashScreen: restore runs under VaultManager.indexLock with a snapshot and rollback + Toast
  ("Could not restore:", 0561); deleteForever/emptyTrash failures show "Could not delete:" (0562) instead of crashing.
Tests: 145 (app 51 + core 94).

### Third review pass (minor) — same unreleased batch
- VaultManager.lockOnBackground(): sets lockWhenIdle=true first, then re-checks vaultTransfer and locks if the
  transfer already ended (volatile write-then-read on both sides closes the finish-between-lines race); does
  nothing when the vault is not unlocked.
- VaultManager.lock(): the openwith cache clear thread only deletes files with lastModified <= the lock
  timestamp (clearOpenWithCache(ctx, olderThan)) so an immediate re-unlock's fresh plaintext copy survives;
  the thread is only started when the vault was actually unlocked.
- FileTransfer: type-swap backup name probes with stat when the destination listing failed (existing == null)
  so a leftover .name.afm-old no longer aborts the entry; FileClipboard has a generation counter bumped on
  put/clear — FileCopier captures it per entry and the posted remove(entry, gen) is a no-op if the user put
  something else on the clipboard meanwhile.
- Format.kt: duplicate "tsx" removed; comment corrected (.ts stays in video/media sets; not in the text set;
  the browser sniffs it on tap).
- VaultTrashScreen: restore / delete forever / empty trash run under Dispatchers.IO with the index locked
  across the mutation + saveIndex, rollback and Toasts on the main thread.
- Not changed (no schema needed): backed-up "settings" prefs hold only Boolean/Int/String (Long/Float prefs live
  in playback_positions / update_check files that are not part of the backup), so a missing-key (cur == null)
  Long/Float ambiguity cannot occur.
Tests: 145 green (app 51 + core 94).

## 1.0.34 (code 36) — release: second review pass follow-ups

Ships the commits after 1.0.33: 09df17c (REPLACE no pre-delete + type-swap swap-aside/restore + same-folder
REPLACE/SKIP skip, deferred vault lock on background transfer end via lockOnBackground/onVaultTransferFinished
+ onResume cancel, FileClipboard on main thread, pref type widening, installer confirm state cleanup, lock()
IO off indexLock/main, HashSet typo), 317dcf0 (.ts sniffed text vs MPEG-TS, SyncExecutor chunk ensureActive,
localised Brightness/Volume labels 0559/0560, AppStore storagePassword rename + non-null secretsSnapshot map,
VaultTrash restore under indexLock with rollback + toasts 0561/0562), d8b1a6c (lockOnBackground set-then-recheck
race, lock() clears openwith cache only when unlocked and only files older than the lock stamp, backup-name
stat probe, FileClipboard generation guard, Format.kt tsx duplicate/comment, VaultTrash IO off main thread),
plus clipGen hoisted above the move loop. Version 1.0.34 (code 36), 145 tests green.

## Unreleased (after 1.0.34, next 1.0.35) — Apps screen: Installed / Backups tabs, install APK from any folder

User: "can i install an app from another folder? now i can see its contents and extract it as a compressed
file. reorganize the apps section pls … one tab with all user and system apps (selected from a menu) sorting by
name/size/installed date, keep the color dots. A second tab with the backed-up apps similar sorting."
- AppsScreen rewritten: TabRow "Installed · N" / "Backups · N". Installed tab loads ALL apps once
  (loadInstalledApps(context, true)); the ⋮ menu has Show (All apps / User apps / System apps), Sort (name /
  size / installed date = PackageInfo.firstInstallTime on the new InstalledApp.installedAt) and Reverse order;
  searching; usage-access card; the colour-dot legend row; AppRow shows "installed on <date>" while sorted by
  date; backup buttons/spinners unchanged. Backups tab: search ("Search backups"), Sort (name / size / date =
  file lastModified) + Reverse order, BackupRow shows size · date and the row itself is clickable to install;
  empty state suggests backing up from the Installed tab.
- "Install from another folder…" in the Backups tab opens new ui/ApkPicker.kt (ApkPickerDialog): pick a storage
  (internal / app files / removable volumes / servers via openPrivate), then a folder browser listing folders and
  .apk/.apks files only; tapping a file calls onInstall(sid, path). AppsScreen.onInstall now takes
  (storageId, FsPath) and FileManagerApp routes install?storage=$sid&path=… . (Tapping an .apk/.apks in the
  browser already opened the installer; only files not ending .apk/.apks — e.g. .xapk/.apkm — go to the archive
  viewer through the ZIP sniffer.)
- Strings 0563-0575 ×5 (Installed, Backups, All/User/System apps, Sorted by installed date, Reverse order,
  Install from another folder…, Sorted by date, Search backups, No backups yet…, Show, No APK files here).
  Redmi debug verified: tabs 277 / 2, filter User apps, installed-date sort shows the date line, Backups tab,
  picker Internal storage → Download lists only folders + .apk files → Magisk 31.1 → Installer screen.

## Unreleased (after 1.0.38, next 1.0.39) — Uninstall moved to the app-row menu, Settings → Permissions

- User: "one thing still open is the trash ( unistall icon ) next to back up icon in apps - installed"
  → the red Uninstall icon is gone from the Installed row. AppRow is wrapped in a Box with
  pointerInput detectTapGestures(onLongPress) and an anchored DropdownMenu: Backup APK, Backup APK+
  (N splits) when there are splits, divider, Uninstall (user apps only; absent for system apps).
  AppsScreenState.appMenu holds the open row's package name; the trailing row buttons are only the
  backup icon(s), and tapping the row does nothing (long press only).
- User: "add also a permisions selection in settings, all the permissions we want in one place to set
  and forget." SettingsScreen: new **Permissions** section right after Files, before Sync:
  PermissionState(allFiles, usageAccess, installApps, notifications) remembered on (resumeTick,
  permTick) → FsFactory.hasSharedAccess(), hasUsageAccess(context), canInstallPackages(context),
  NotificationManager.areNotificationsEnabled(). PermissionRow: "Allowed" text when granted,
  otherwise an "Allow" TextButton; tapping the row opens the system page
  (FsFactory.openAllFilesSettings, ACTION_USAGE_ACCESS_SETTINGS, openInstallPermissionSettings,
  ACTION_APP_NOTIFICATION_SETTINGS). Notifications: rememberLauncherForActivityResult
  RequestPermission(POST_NOTIFICATIONS) on Android 13+; a refusal opens the app's notification
  settings page (also used below 33).
- Strings 0586-0595 ×5 (Permissions, All files access + desc, Usage access + desc, Install unknown
  apps + desc, Notifications + desc, Allowed).
- Unit tests 152 green. NOT built/installed yet ("don't build yet").

## 1.0.38 (code 40) — Apps state persistence, User apps default, review pass fixes, new launcher icon

- `apps/AppInstaller.kt`: `prepareInstall` now reads the source once into `.incoming-src.tmp` (no
  double download/decryption on SMB/SFTP/Vault, no collision with a real `incoming.apk`), scans for a
  root `AndroidManifest.xml` so a plain APK renamed to `.apks`/`.apk+` installs the outer app instead
  of extracting an embedded APK inside `assets`, narrows zip fallback to `ZipException`/`EOFException`
  with partial extract cleanup, adds same-path guard in `moveOrCopy`, removes unreachable empty check,
  and avoids nested `/*` inside KDoc/block comments (`assets/*.apk`).
- `apps/AppBackup.kt`: `backupStatusFor` compares `current` filenames case-insensitively (covers
  `.APK+` / `.APKS`). Test added in `BackupStatusTest.extensionCaseDoesNotBreakBackedUpStatus`.
- `ui/Incoming.kt` + `ui/FileManagerApp.kt`: `Incoming` carries `mimeType`; `ACTION_VIEW` with
  `application/vnd.android.package-archive` (case-insensitive) routes to `"install"` even when
  `DISPLAY_NAME` has no `.apk` extension. `copyIncomingArchive` writes `.part` then renames with
  cleanup on error.
- `ui/AppsScreen.kt` + `ui/FileManagerApp.kt`: extracted `AppsScreenState(context.applicationContext)`
  remembered by `FileManagerApp` (with `DisposableEffect` → `dispose()` cancelling its scope):
  - Default filter is now `AppFilter.USER` (User apps).
  - Separate `installedListState` and `backupsListState` (`LazyListState`) preserve scroll position
    across `Apps → Backups → tap backup → Back` and browser tab switches.
  - Search `query` is cleared only on actual tab `onClick` switches (removed `LaunchedEffect(state.tab)`
    which wiped `query` when returning from `InstallerScreen`).
  - Split `refresh` (installed apps) and `backupRefresh` (backups + details); `last*` guards prevent
    tab-switch reloads; `loadDetailsIfNeeded` snapshots state before `Dispatchers.IO`.
  - `BackupItem(file, size, modified)` caches `length()`/`lastModified()` on IO (no main-thread stat).
  - Observes `InstallBus` for uninstall finish (shows toast + refreshes on success) and
    `InstallEvent.Confirm` with `InstallConfirm.needsContinue` (offers snackbar "Continue" action).
  - Backup paths use `FsPath(listOf("Download", "AppBackups", f.name))` instead of `FsPath.of(...)`.
  - Internal visibility on `AppFilter`, `AppSort`, `BackupSort`, `BackupItem`, `BackupDetails`, and
    matching `AppsScreenState` properties.
- `ui/ApkPicker.kt`, `ui/AppsScreen.kt`, `i18n/Tr.kt`, `docs/i18n/strings-*.txt`: localized strings
  `0580`-`0585` (`Could not connect: `, `Could not list this folder: `, `Saved Download/AppBackups/`,
  `Share failed: `, `Backup APK+ (`, ` splits)`) across EN/GR/ES/PT/PT-BR.
- Fixed the cosmetic note: the `Installed · N` tab label now counts the apps the filter shows
  (`installedCount`), so a search typed on the Backups tab no longer shrinks it.
- Verified: `:app:testDebugUnitTest` 58 passed (1 new in `BackupStatusTest`). Device `99a06cb7`:
  default `Installed · 61` with `User apps ✓`; `Backups · 2` → search `"Verifier"` → open
  `Android Developer Verifier … .apks` (`base + 4 split(s) · 7.6 MB`) → Back returns to `Backups`
  with `"Verifier"` preserved; switching tabs restores exact `Installed` scroll position (`Celeste`
  / `Chrome` pixel bounds identical); switching `Backups → Installed` clears search; logcat clean.
- Launcher icon replaced from `/home/nikos/Desktop/new icons/2.jpg` (full-bleed, no white corners):
  432×432 seamless adaptive `drawable-nodpi/ic_launcher_foreground.png` (`0.69×` safe-zone scale with
  edge-extended blending) + `ic_launcher_background.png`, removed placeholder
  `drawable/ic_launcher_foreground.xml`, added `mipmap-anydpi-v26/ic_launcher_round.xml` and
  `android:roundIcon` in `AndroidManifest.xml`, updated `ic_launcher_background` color to `#FF213C7A`,
  and generated legacy rounded/round PNG mipmaps across `mdpi`–`xxxhdpi` (`48`–`192 px`). Verified on
  Redmi Note 9 Pro (`99a06cb7`) home screen.

## 1.0.37 (code 39) — .apk+ bundles, open APKs from other apps + Install menu, Apps as a browser tab

- User: "files with extention .apk+ are not managed or hidden from the list inside the backups
  folder". Root cause: every apk check only knew ".apk" / ".apks" (Backups tab list filter,
  isApkPackage → browser/picker/install route, backupStatusFor, parseBackupName, prepareInstall).
- ui/Format.kt: APK_BUNDLE_EXTENSIONS = setOf("apks", "apk+"); isApkBundle(name);
  isApkPackage(name) = extensionOf(name) == "apk" || isApkBundle(name). Browser tap, FileManagerApp
  install route, ApkPicker and the Backups tab listing now use isApkPackage (AppsScreen filter was
  endsWith .apk/.apks).
- AppBackup.kt: parseBackupName and backupStatusFor accept .apk+ (status dot / "Backed up").
- AppInstaller.prepareInstall: .apk+ goes through the .apks zip branch (base.apk + splits); if the
  zip can't be read or holds no .apk entries (a plain APK renamed to .apk+), it falls back to
  copying the file itself as an APK (name "x.apk+" → "x.apk"); zipFile deleted in finally.
- AppsScreen backupDetails: archive info (icon/package) also tried for .apk+; a real bundle falls
  back to parseBackupName's package → installed app's icon and installed version.
- StorageAnalyzer APK category includes apk+. Tests: BackupNameTest +1, FormatTest +1 → 151 green.
- Redmi debug verified with test files in Download/AppBackups: a real .apk+ bundle (zip with
  base.apk), a plain-APK .apk+ and ServerBox.apk renamed .apk+ → Backups · 5 lists all three with
  "Installed version 1.0.36" / "1.0.2205" (package read from the APK itself), each opens the
  InstallerScreen ("1 APK · …", right app name/version); logcat clean. Test files removed.
- User: "now enable installs fro apk/apk+ from everywhere, i dl an app in ffox -> downloads -> tap
  install -> done." Manifest: new VIEW intent filter for application/vnd.android.package-archive
  (content + file schemes) → APK opens from other apps offer File Manager.
- FileManagerApp incoming VIEW branch: the copied incoming file (App files/incoming/<name>) goes to
  the installer route when isApkPackage(name) (apk / apks / apk+), else the archive route; failure
  toast "Could not open that file" (0579 ×5). A zip-typed .apks / .apk+ handed over by another app
  opens the installer, not the archive viewer.
- BrowserScreen EntryActionMenu: new optional onInstall param → "Install" as the first long-press
  menu item for apk / apks / apk+ files; both grid and list callers pass onInstall(entry.path).
- Redmi debug verified: query-activities for VIEW + application/vnd.android.package-archive lists
  our MainActivity; explicit VIEW file:///sdcard/Download/Magisk-v31.1.apk → InstallerScreen
  (Magisk 31.1, Installed version 31.1); implicit VIEW → "Open with" chooser lists File Manager →
  Just once → InstallerScreen; VIEW file://…apk+ as application/zip → chooser → File Manager →
  InstallerScreen (File Manager 1.0.36, 1 APK), not the archive viewer; browser Download long-press
  on app-release-1.0.11.apk → menu starts with Install → InstallerScreen (Celeste 1.0.11).
  Logcat clean; test files removed from Download and App files/incoming.
- User: "make the apps a tab like the rest of folders add thew top menus and unified the looks."
  Apps is now a browser tab: new BrowseTab.apps flag (APPS_TAB = "apps" sentinel storageId in
  BrowserTabs.kt), BrowserTabs.openApps()/newAppsTab() reuse the single Apps tab, labelOf → "Apps";
  Home's Installed apps card calls tabs.openApps() + nav "browse"; the "+" New tab dialog lists
  Apps first; session persistence via SessionStore.Tab.apps ("a": true) and the new SavedTab used
  by BrowserTabs.restore (replaces the Triple); the browse route renders AppsScreen for tab.apps
  with BrowserTabStrip(onMain) and onBack = leaveBrowser (the old "apps" route is kept).
- AppsScreen chrome unified with BrowserScreen: Scaffold topBar = Column(statusBarsPadding) {
  tabStrip(); TopAppBar(windowInsets horizontal only, empty title, back arrow, Search, Refresh
  (refresh++), ⋮ MoreMenu) }; an "Apps" chip crumb in the breadcrumb style above the Installed /
  Backups TabRow; search field unchanged. Rows restyled like ListEntry: vertical padding 10 dp,
  40 dp icons, bodyLarge title (AppRow icon/title, BackupRow icon/title).
- Redmi debug verified: Home → Installed apps opens the Apps screen in the tab strip (chips with
  Close tab, New tab) with top bar Back/Search/Refresh/More, Apps chip, Installed · 277 /
  Backups · 2; New tab dialog lists Apps; switching to a folder tab and back; force-stop relaunch
  restores the Apps tab; Backups row → InstallerScreen → Back returns to the Apps tab; logcat clean.
  151 tests green. Not published (still next 1.0.37).

## 1.0.36 (code 38) — Apps: uninstall, Backups tab icons/installed version, search icon, long-press menu

- Installed tab: user (non-system) app rows get a red Delete icon ("Uninstall") after the backup
  buttons. It calls uninstallApp() → PackageInstaller.uninstall; the system shows its own
  "Do you want to uninstall this app?" dialog and the list refreshes on return (ON_RESUME refresh).
  System apps show no button (a normal user can't uninstall them).
- Manifest: added REQUEST_DELETE_PACKAGES. PackageInstaller.uninstall for another package needs it;
  without it the call threw and uninstallApp() silently fell back to the app-info page (the fallback
  stays for genuine errors, and the installer screen's "Uninstall the installed app" now works too).
- String 0576 "Uninstall" ×5; Home card description 0164 now ends "…, install, uninstall".
- Redmi debug verified: User apps → AEC3 Example → Uninstall → system dialog → OK → package gone,
  "Installed · 276", row gone; reinstalled from Backups tab → Installer → Play Protect scan →
  "Installed ✓", "Installed · 277", Uninstall button back.
- Backups tab rows: the app's own icon (installed app's icon; for a not-installed .apk read from the
  file via getPackageArchiveInfo; a .apks of a not-installed app keeps the FolderZip fallback) and a
  third line, "Installed version <x>" (from the Installed list) or "Not installed on this phone".
  The map is built in produceState(backups, apps) on IO; new AppBackup.parseBackupName()/BackupName
  reads "<label> <version> (<package>).apk/.apks" back (package for .apks lookup).
- Search: top-bar Search icon toggles the field (same pattern and position as the browser, under
  the tabs; placeholder "Search apps" / "Search backups"); closing clears the query.
- Backup rows are combinedClickable(onClick = install, onLongClick = menu) with a DropdownMenu
  anchored on the row like the browser's item menu, fewer entries: Install / Share / Delete.
  Share → launchShare(local, /Download/AppBackups/<name>). Delete → AlertDialog "Delete this
  backup?" / "Only the backup file is removed. The app stays installed." → file.delete() on IO →
  refresh; failure snackbar "Could not delete: <name>".
- Strings 0577-0578 ×5. BackupNameTest (4) → 149 tests.
- Redmi debug verified: Backups · 3 rows show "Installed version 1.0" / "1.0.991779013" and the
  real AEC3 icon (teal/white in a screenshot crop); Search icon → field → "Verifier" filters to
  that row; long-press on a dummy TestApp copy → Install/Share/Delete; Delete → dialog → Delete →
  file gone, Backups · 2; Share → android ChooserActivity. Logcat clean.

## 1.0.35 (code 37) — release: Apps screen tabs + install APK from another folder

Ships fa5979f: AppsScreen rewritten with Installed / Backups tabs; Installed tab loads all apps once with a
⋮ Show filter (All / User / System apps), Sort by name / size / installed date (InstalledApp.installedAt =
PackageInfo.firstInstallTime, shown on the row when sorted by date) and Reverse order, colour-dot legend kept;
Backups tab with search, Sort by name / size / date (file mtime) + Reverse, clickable rows with size · date,
"Install from another folder…" (new ui/ApkPicker.kt: storage chooser → folder browser listing folders and
.apk/.apks only); AppsScreen.onInstall(storageId, FsPath); strings 0563-0575 ×5. Version 1.0.35 (code 37),
145 tests green.

