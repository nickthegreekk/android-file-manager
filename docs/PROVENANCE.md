# Provenance

This project is an **independent implementation**. No source code from any other file manager has
been copied into it, in whole or in part. This file exists so that claim stays checkable rather than
being a promise in a chat log.

## What was consulted, and how

| Thing | Licence | What we actually did | Code taken |
|---|---|---|---|
| `/home/nikos/Desktop/file manager+` (unpacked APK of `com.alphainventor.filemanager`, File Manager Plus) | closed source, ad-funded | Read the manifest: package name, permission list, component names. No sources exist in the artifact; no decompilation was done. | none |
| `github.com/Local1stDotApp/XFiles` (Kotlin, GPL-3.0) | GPL-3.0 | Read the repository description and licence only, to know what already exists. | none |
| `github.com/SysAdminDoc/FileExplorer` (Kotlin, MIT) | MIT | Read the repository description and licence only. | none |
| `github.com/hierynomus/smbj`, `com.squareup.okio`, AndroidX, Bouncy Castle | Apache-2.0 / MIT-style | Used as **libraries**, not as source to copy from. Declared in `gradle/libs.versions.toml`. | none |

Feature parity is a product decision informed by the left column; **architecture is ours**:
one `Fs` abstraction with per-backend implementations, and a sync plan computed by a pure function
(`SyncPlanner`) that is unit-tested with no device, no network and no Android runtime. Nothing in
this repository was designed by reading someone else's implementation.

## Why not reuse what is legally reusable

`SysAdminDoc/FileExplorer` is MIT: its code *could* be merged with attribution. It is still not,
because

- merging it would import its structure (activities, adapters, per-protocol duplicates) and every
  later change would have to live inside someone else's design decisions;
- an MIT-derived file inside a GPL-3.0 project is a permanent licence constraint that must be
  re-audited on every dependency bump;
- the parts we would want are exactly the parts worth writing ourselves: the sync engine, which
  neither of the projects above has.

## Rules for the future

1. **Never** copy, decompile or transcribe code from a closed-source application. Reading an
   artifact's manifest or resource names to learn *what* it does is fine; its implementation is not.
2. Third-party **libraries** are fine when the licence is GPL-3.0-compatible, and are declared in the
   version catalog. LGPL is acceptable as a dynamically linked dependency (jcifs-ng would be, if an
   SMB1-only server ever forced it); AGPL and commercial-only are out (which is why PDF uses the
   platform `PdfRenderer` and not MuPDF).
3. If a snippet of someone else's **source** is ever pasted in, it must appear in this file with its
   upstream URL, its licence, and one sentence on why it could not be written here instead. Add it to
   the row above; do not leave it implicit.
4. Prior art we learn *from* is credited by name in `README.md`, never absorbed.

## Verified

- 2026-12-14 — repository created, `docs/SCOPE.md` and this file added. No third-party source in
  the tree; `git log` starts from the project's own first commit.
