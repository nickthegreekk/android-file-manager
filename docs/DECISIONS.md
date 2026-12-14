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

## Open questions

1. **Sync semantics.** `SyncPlanner` supports UPLOAD / DOWNLOAD / TWO_WAY, and defaults to *not*
   propagating deletes (`propagateDeletes = false`). Which one the product offers by default is
   undecided.
2. **Distribution.** Play (all-files access needs a declaration), F-Droid, or sideload. Decides how
   much SAF has to be supported.
3. **Two-way conflicts.** Currently: keep both, never delete. Needs a UI story.
