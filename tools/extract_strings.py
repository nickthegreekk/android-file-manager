#!/usr/bin/env python3
"""Extract user-visible English strings from the Kotlin sources into a flat
translation file (docs/i18n/strings-en.txt) + a source map (strings-map.json).

Heuristic filter: string literals that look like UI text, minus identifiers,
Kotlin string templates, paths, mime types, language codes and log lines.
Re-run after adding UI strings:  python3 tools/extract_strings.py
"""
import os, re, json

ROOTS = ["app/src/main/java", "core/src/main/java"]
OUT_TXT = "docs/i18n/strings-en.txt"
OUT_MAP = "docs/i18n/strings-map.json"
LIT = re.compile(r'"(?:[^"\\\n]|\\.)*"')
UI_HINTS = ("Text(", "text =", "label", "title", "message", "contentDescription",
            "Toast", "Snackbar", "Dialog", "placeholder", "supportingText", "subtitle")
SKIP_LINE = ("Log.", "println(", "Timber", "throw ", "Exception(", "require(", "check(")
KEEP_CAPS = {"OK"}
SKIP_WORDS = {"else", "if", "when", "null", "true", "false", "new", "return", "and", "or"}
MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"}
SQL = re.compile(r"\b(CREATE TABLE|ALTER TABLE|COLLATE|SELECT |INSERT |DELETE FROM|PRIMARY KEY|TEXT NOT NULL|INTEGER NOT NULL|DEFAULT 0)\b")


def literals(path):
    out = []
    in_block = False
    with open(path, encoding="utf-8") as f:
        for no, line in enumerate(f, 1):
            s = line.strip()
            if in_block:
                if "*/" in s:
                    in_block = False
                continue
            if s.startswith("/*"):
                if "*/" not in s:
                    in_block = True
                continue
            if s.startswith("//") or s.startswith("*") or s.startswith("import ") or s.startswith("package "):
                continue
            for m in LIT.finditer(line):
                out.append((no, m.group(0)[1:-1], line))
    return out


def is_ui(text, line):
    t = text.strip()
    if len(t) < 2 or not re.search(r"[A-Za-z]", t):
        return False
    if t.lower() in SKIP_WORDS or t in MONTHS:
        return False
    if "$" in t:
        return False
    if any(x in t for x in ("{", "}", "->", "!!", "?.", "&&", "||", "`")):
        return False
    if "://" in t or "content:" in t:
        return False
    if SQL.search(t):
        return False
    if "/" in t and " " not in t:
        return False
    if t.startswith("%") or "MMM" in t or "HH:mm" in t:
        return False
    if re.fullmatch(r"[\\rntu0-9\s]+", t):
        return False
    if "=" in t and "?" in t:
        return False
    if " " not in t and t.endswith(":"):
        return False
    if " " not in t:
        if re.fullmatch(r"[a-z0-9_.\-]+", t):      # lowercase single token / extension / key
            return False
        if re.search(r"[a-z][A-Z]", t):              # CamelCase single token
            return False
        if "." in t or "-" in t or "_" in t:
            return False
        if t.isupper() and t not in KEEP_CAPS:
            return False
    if re.match(r"^[\w.]+\.[a-z]{1,5}$", t):
        return False
    if any(h in line for h in SKIP_LINE) and not any(h in line for h in UI_HINTS):
        return False
    return True


seen, rows = {}, []
for root in ROOTS:
    for dirpath, _, files in os.walk(root):
        for fn in sorted(files):
            if not fn.endswith(".kt"):
                continue
            p = os.path.join(dirpath, fn)
            for no, text, line in literals(p):
                if not is_ui(text, line):
                    continue
                if text not in seen:
                    n = len(seen) + 1
                    seen[text] = n
                    rows.append((n, text, f"{p}:{no}"))
rows.sort()

with open(OUT_TXT, "w", encoding="utf-8") as f:
    f.write("# Android File Manager - English UI strings\n")
    f.write("# Translate the part AFTER the '=' sign into Greek.\n")
    f.write("# Keep %1$s, %s, %d and \\n exactly as they are. Do not change the numbers.\n")
    f.write("# Lines starting with # are comments; lines with an empty right side are untranslated.\n")
    f.write(f"# {len(rows)} strings\n\n")
    for n, text, _ in rows:
        f.write(f"{n:04d} = {text}\n")
with open(OUT_MAP, "w", encoding="utf-8") as f:
    json.dump({str(n): {"en": text, "src": where} for n, text, where in rows}, f, ensure_ascii=False, indent=1)
print("extracted", len(rows), "strings ->", OUT_TXT)
