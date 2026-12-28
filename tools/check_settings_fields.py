#!/usr/bin/env python3
"""Check docs/settings-fields.md against persisted settings data classes in Kotlin source.

Usage:
  python tools/check_settings_fields.py
  python tools/check_settings_fields.py --verbose
  python tools/check_settings_fields.py --strict
  python tools/check_settings_fields.py --doc path/to/settings-fields.md

Discovery starts from the top-level persisted settings roots and recursively follows fields whose
Kotlin type is another data class (e.g. VaporSettings -> WebSearchConfig -> ...). This avoids
mistaking unrelated data classes in the same file (TTS package metadata, tool schemas) for
settings fields.

The check is intentionally dependency-free (Python 3 standard library only) so it can run on a
clean Windows / Linux checkout and in CI without downloading anything.
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_DOC = ROOT / "docs" / "settings-fields.md"

SOURCE_FILES = [
    "app/src/main/java/studio/unl/vapor/SettingsStore.kt",
    "app/src/main/java/studio/unl/vapor/VoiceSettings.kt",
    "app/src/main/java/studio/unl/vapor/voice/tts/TtsModelPackage.kt",
    "app/src/main/java/studio/unl/vapor/AppearanceSettings.kt",
    "app/src/main/java/studio/unl/vapor/HapticSettings.kt",
    "app/src/main/java/studio/unl/vapor/LogoToySettings.kt",
    "app/src/main/java/studio/unl/vapor/WorkspaceSettings.kt",
    "app/src/main/java/studio/unl/vapor/wake/WakeSettings.kt",
    "app/src/main/java/studio/unl/vapor/assistant/SystemHelperLogic.kt",
    "vapor-web/src/main/kotlin/com/pencilcore/vapor/web/WebSearchConfig.kt",
]

SETTINGS_ROOTS = [
    "VaporSettings",
    "AppearanceSettings",
    "HapticFeedbackSettings",
    "LogoToySettings",
    "WakeSettings",
    "SystemHelperSettings",
]


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def split_top_level(body: str) -> list[str]:
    parts: list[str] = []
    cur: list[str] = []
    depth = 0
    for ch in body:
        if ch in "([{<":
            depth += 1
        elif ch in ")]}>":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(cur))
            cur = []
        else:
            cur.append(ch)
    if cur:
        parts.append("".join(cur))
    return parts


def parse_data_classes(path: pathlib.Path) -> dict[str, list[tuple[str, str]]]:
    text = strip_comments(path.read_text(encoding="utf-8"))
    classes: dict[str, list[tuple[str, str]]] = {}
    pattern = re.compile(
        r"(?m)^\s*(?:internal\s+|private\s+|public\s+)?data class\s+(\w+)\s*\("
    )
    for match in pattern.finditer(text):
        name = match.group(1)
        start = match.end() - 1
        depth = 0
        i = start
        while i < len(text):
            if text[i] == "(":
                depth += 1
            elif text[i] == ")":
                depth -= 1
                if depth == 0:
                    break
            i += 1
        if depth != 0:
            raise ValueError(f"Unbalanced constructor in {path}: {name}")
        body = text[start + 1 : i]
        fields: list[tuple[str, str]] = []
        for raw in split_top_level(body):
            part = " ".join(raw.split())
            field = re.match(
                r"(?:@\w+(?:\([^)]*\))?\s+)*(?:override\s+)?val\s+(\w+)\s*:\s*([^=]+?)(?:\s*=\s*.*)?$",
                part,
            )
            if field:
                fields.append((field.group(1), field.group(2).strip()))
        if fields:
            classes[name] = fields
    return classes


def collect_code_fields() -> dict[str, str]:
    all_classes: dict[str, list[tuple[str, str]]] = {}
    class_files: dict[str, str] = {}
    for rel in SOURCE_FILES:
        path = ROOT / rel
        if not path.is_file():
            raise FileNotFoundError(f"Settings source file missing: {rel}")
        found = parse_data_classes(path)
        for cls, fields in found.items():
            all_classes[cls] = fields
            class_files[cls] = rel

    for root in SETTINGS_ROOTS:
        if root not in all_classes:
            raise ValueError(f"Top-level settings data class missing from source: {root}")

    included: set[str] = set()
    queue = list(SETTINGS_ROOTS)
    while queue:
        cls = queue.pop()
        if cls in included:
            continue
        included.add(cls)
        for _name, ftype in all_classes[cls]:
            for candidate in re.findall(r"[A-Za-z_]\w*", ftype):
                if candidate in all_classes and candidate not in included:
                    queue.append(candidate)

    fields: dict[str, str] = {}
    for cls in sorted(included):
        for name, _ftype in all_classes[cls]:
            fields[f"{cls}.{name}"] = class_files[cls]
    return fields


def collect_doc_fields(doc: pathlib.Path) -> set[str]:
    row = re.compile(r"^\|\s*`([A-Za-z_][A-Za-z0-9_]*)\.([A-Za-z_][A-Za-z0-9_]*)`\s*\|")
    found: set[str] = set()
    for line in doc.read_text(encoding="utf-8").splitlines():
        match = row.match(line)
        if match:
            found.add(f"{match.group(1)}.{match.group(2)}")
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--doc", type=pathlib.Path, default=DEFAULT_DOC, help="settings field ledger path")
    parser.add_argument("--verbose", action="store_true", help="print every scanned field")
    parser.add_argument("--strict", action="store_true", help="treat stale documentation rows as errors")
    args = parser.parse_args()

    doc = args.doc if args.doc.is_absolute() else (ROOT / args.doc)
    if not doc.is_file():
        print(f"ERROR: settings field ledger not found: {doc}", file=sys.stderr)
        return 2

    try:
        code_fields = collect_code_fields()
    except (FileNotFoundError, ValueError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2
    doc_fields = collect_doc_fields(doc)
    missing = sorted(set(code_fields) - doc_fields)
    stale = sorted(doc_fields - set(code_fields))

    print(
        f"Scanned {len(code_fields)} settings fields from {len(set(code_fields.values()))} source files; "
        f"ledger contains {len(doc_fields)} field rows ({doc})."
    )
    if args.verbose:
        for key in sorted(code_fields):
            print(f"  {key}  [{code_fields[key]}]")

    if missing:
        print(f"\nERROR: {len(missing)} settings field(s) missing from the ledger:", file=sys.stderr)
        for key in missing:
            print(f"  - {key}  [{code_fields[key]}]", file=sys.stderr)
        print(
            "Add a table row `| `Class.field` | ... |` to the ledger in the same commit as the code change.",
            file=sys.stderr,
        )
    if stale:
        level = "ERROR" if args.strict else "WARNING"
        stream = sys.stderr if args.strict else sys.stdout
        print(f"\n{level}: {len(stale)} ledger row(s) no longer exist in settings source:", file=stream)
        for key in stale:
            print(f"  - {key}", file=stream)

    if missing or (args.strict and stale):
        return 1
    print("OK: settings fields and docs/settings-fields.md are in sync.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())