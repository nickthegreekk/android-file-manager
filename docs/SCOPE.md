# Scope

Agreed 2026-12-14. This is what v1 is, and what it deliberately is not.

## Prior art, and what we take from it

`/home/nikos/Desktop/file manager+` is an unpacked release APK of `com.alphainventor.filemanager`
(File Manager Plus): closed source, ad-funded, 18.7 MB of dex, no source files. Nothing was read out
of its code, and nothing will be. What was read is its manifest and component list — the same
information its store listing gives — as a feature inventory:

| It has | We do | Why |
|---|---|---|
| SMB, SFTP, WebDAV, FTP | SMB, SFTP, FTP behind one `Fs` | WebDAV drops from v1: least used at home, one more backend to maintain |
| Cloud (Drive, Dropbox, Box, pCloud, OneDrive) | **not in v1** | Each needs a vendor SDK, OAuth registration and its own review; none is the reason to install this |
| ExoPlayer playback, image viewer, text editor | yes, same, on media3 | The viewers are table stakes |
| Audio/video, PDF is effectively absent (2 hits for `PdfRenderer`) | PDF via platform `PdfRenderer` | Beats it without an AGPL dependency |
| Archives: partial 7z, no RAR/zip4j/commons-compress | zip/tar/gz via commons-compress | Honest subset, Apache-2.0, no licence traps |
| Serves FTP/HTTP *out* of the phone | **not in v1** | Different product (a server), not a file manager |
| Shizuku, split-APK install, root-ish | **no** | Needs privileged bridges and brings a security surface we cannot test |
| `FileObserver` + polling per service | no watchers, sync is explicit/manual + WorkManager later | Watching is what sync should do, not a screen refresh hack |
| **no synchronisation at all** | **folder-pair sync** | The reason this app exists |
| Ads, Firebase analytics, billing; `QUERY_ALL_PACKAGES`, `PACKAGE_USAGE_STATS`, `INTERACT_ACROSS_USERS_FULL` | none of it | None of those permissions is needed for the above |

## v1 scope (agreed)

**Backends:** SMB2/3 (smbj, done and verified on device) · SFTP (sshj). **FTP dropped 2026-12-14** — the user covers all his needs with SMB, so the FTP backend is not built.
All three behind `Fs`, so the browser, the viewers and the sync engine are written once.

**Sync:** a *pair* = one local folder ⇄ one folder on a server.
- Per-pair mode: `UPLOAD`, `DOWNLOAD`, `TWO_WAY`.
- Change detection: (size, mtime) against a persisted index; `fileId` distinguishes renames where the
  backend provides one (SMB does, verified).
- Commit: write `name.part`, then rename in place. Resume by byte offset, not by restarting.
- Conflicts: keep both (`name (conflict <stamp>).ext`), never delete to resolve.
- Deletes propagate only if the pair asks for it.
- Runs: manual first; WorkManager (Wi-Fi + charging constraints) after.

**Viewers:** text editor · PDF (`PdfRenderer`) · images · audio/video (media3, background playback via
`MediaSessionService`).

**Extras:** archive browse/extract (zip/tar/gz) · SAF picker integration (be a document provider, so
other apps' "Open with" lands here) · USB OTG browsing.

## Milestones, in build order

1. ~~**Sync core, no UI.**~~ **DONE 2026-12-14** — `SyncExecutor` that turns `SyncPlanner` output into transfers with
   `.part`+rename and offset resume; `SyncIndex` interface with an in-memory implementation; runner
   picks up pairs. Tested JVM-only: `LocalFs` ⇄ `LocalFs`, then `LocalFs` ⇄ in-memory fake SMB.
2. ~~**`Fs` gets offset writes.**~~ **DONE 2026-12-14** — `openWrite(path, offset)` — `LocalFs` via `SeekableByteChannel`,
   `SmbFs` via `File.write(buffer, offset)`. Without this, resume is a lie.
3. **Pair persistence + real device run.** Index in Room (KSP); one real pair
   `/sdcard/…/test ⇄ hdd320/filemanager-test`; interrupt a 200 MB transfer mid-flight, kill the app,
   resume, verify by hash on both sides.
4. ~~**SFTP backend** (sshj)~~ **DONE 2026-12-14** — dropped straight into the same sync path, no engine change.
5. ~~**Browser UI.**~~ **DONE 2026-12-14** — Compose with **Material 3 Expressive** — the current Material look, motion
   included, not a 2019 list with rounded corners. Multiple storages, list/grid, sort, search,
   multi-select operations, gesture-driven, predictive back. This is where "elegant" is either true
   or not, and it is deliberately after the sync engine, because a beautiful screen that silently
   loses a file is worse than an ugly one that does not.
6. ~~**Viewers**~~ **DONE 2026-12-14** — text editor (atomic save), PDF (`PdfRenderer` over a cache copy), image (pinch-zoom), media (`PlayerView` + `FsDataSource`). Background playback (`MediaSessionService`) still open.
7. ~~**Archives, SAF picker, USB OTG.**~~ **DONE 2026-12-14** — zip/tar/tar.gz/gz (commons-compress) with zip-slip filtering; read-only SAF DocumentsProvider; removable volumes listed on Home (untested, no OTG device attached). Plus "Open with" (FileProvider chooser).
8. ~~**FTP backend**~~ **dropped** (user decision 2026-12-14: not needed, SMB covers it).

Order is deliberate: sync is the differentiator and the only part with real risk, so it is proven
before any polish. A viewer screen that looks great is worth nothing if a 4 GB transfer cannot resume.
