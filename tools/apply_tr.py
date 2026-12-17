#!/usr/bin/env python3
"""Replace known UI string literals with Tr.t("...") calls.

Keys = the English strings in docs/i18n/strings-en.txt (the extractor's list).
Skips comments, const vals and the generated Tr.kt. Idempotent: Tr.t("x") is not touched again.
"""
import os, re

ROOTS = ["app/src/main/java", "core/src/main/java"]
SKIP = {"app/src/main/java/com/nikosm/filemanager/i18n/Tr.kt"}
LIT = re.compile(r'"(?:[^"\\\n]|\\.)*"')
UI_HINTS = ("Text(", "text =", "label", "title", "message", "contentDescription",
            "Toast", "Snackbar", "Dialog", "placeholder", "supportingText", "subtitle")
SKIP_LINE = ("Log.", "println(", "Timber", "throw ", "Exception(", "require(", "check(")
KEEP_CAPS = {"OK"}
SKIP_WORDS = {"else", "if", "when", "null", "true", "false", "new", "and", "or"}
MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"}
SQL = re.compile(r"\b(CREATE TABLE|ALTER TABLE|COLLATE|SELECT |INSERT |DELETE FROM|PRIMARY KEY|TEXT NOT NULL|INTEGER NOT NULL|DEFAULT 0)\b")


def is_ui(text, line):
    t = text.strip()
    if len(t) < 2 or not re.search(r"[A-Za-z]", t): return False
    if t.lower() in SKIP_WORDS or t in MONTHS: return False
    if "$" in t: return False
    if any(x in t for x in ("{", "}", "->", "!!", "?.", "&&", "||", "`")): return False
    if "://" in t or "content:" in t: return False
    if SQL.search(t): return False
    if "/" in t and " " not in t: return False
    if t.startswith("%") or "MMM" in t or "HH:mm" in t: return False
    if re.fullmatch(r"[\\rntu0-9\s]+", t): return False
    if "=" in t and "?" in t: return False
    if " " not in t and t.endswith(":"):
        return False
    if " " not in t:
        if re.fullmatch(r"[a-z0-9_.\-]+", t): return False
        if re.search(r"[a-z][A-Z]", t): return False
        if "." in t or "-" in t or "_" in t: return False
        if t.isupper() and t not in KEEP_CAPS: return False
    if re.match(r"^[\w.]+\.[a-z]{1,5}$", t): return False
    if any(h in line for h in SKIP_LINE) and not any(h in line for h in UI_HINTS): return False
    return True


keys = set()
for line in open("docs/i18n/strings-en.txt", encoding="utf-8"):
    m = re.match(r"^(\d{4}) = (.*)$", line.rstrip("\n"))
    if m:
        keys.add(m.group(2))

total_files, total_repl = 0, 0
for root in ROOTS:
    for dp, _, fns in os.walk(root):
        for fn in sorted(fns):
            if not fn.endswith(".kt"): continue
            p = os.path.join(dp, fn)
            if p in SKIP: continue
            src = open(p, encoding="utf-8").read()
            lines = src.split("\n")
            in_block = False
            changed = 0
            for i, line in enumerate(lines):
                s = line.strip()
                if in_block:
                    if "*/" in s: in_block = False
                    continue
                if s.startswith("/*"):
                    if "*/" not in s: in_block = True
                    continue
                if s.startswith("//") or s.startswith("*") or s.startswith("import ") or s.startswith("package "):
                    continue
                if "const val" in line:
                    continue
                out, pos = [], 0
                for m in LIT.finditer(line):
                    raw = m.group(0)[1:-1]
                    if raw in keys and is_ui(raw, line):
                        # don't touch literals already inside a Tr.t( ... ) call span
                        pre = line[:m.start()]
                        if pre.rstrip().endswith("Tr.t("):
                            continue
                        out.append(line[pos:m.start()])
                        out.append("Tr.t(" + m.group(0) + ")")
                        pos = m.end()
                        changed += 1
                if changed:
                    lines[i] = "".join(out) + line[pos:]
            if changed:
                new = "\n".join(lines)
                if "import com.nikosm.filemanager.i18n.Tr" not in new:
                    new = new.replace("\n", "\nimport com.nikosm.filemanager.i18n.Tr\n", 1) if new.startswith("package ") else new
                    # insert after the package line properly
                    idx = new.find("\n", new.find("package "))
                    if idx != -1:
                        new = new[:idx + 1] + "import com.nikosm.filemanager.i18n.Tr\n" + new[idx + 1:]
                open(p, "w", encoding="utf-8").write(new)
                total_files += 1
                total_repl += changed
print(f"files changed: {total_files}   literals wrapped: {total_repl}")
