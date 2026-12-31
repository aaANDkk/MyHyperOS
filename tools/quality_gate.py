#!/usr/bin/env python3
"""Static repository checks for the MyHyperOS source tree.

This gate intentionally stays dependency-free so it can run before Gradle in CI.
It protects the cleanup invariants that are easy to regress during feature
removals: package/path alignment, stale feature symbols, and translation parity.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA_ROOT = ROOT / "app" / "src" / "main" / "java"
UI_ROOT = JAVA_ROOT / "io" / "github" / "offlineglass" / "ui"

PAIR_RE = re.compile(r'"((?:[^"\\]|\\.)*)"\s+to\s+"((?:[^"\\]|\\.)*)"')
PACKAGE_RE = re.compile(r"^package\s+([A-Za-z_][\w.]*)\s*;?", re.MULTILINE)
STALE_SYMBOLS = (
    "SidebarGlassSettings",
    "AssistantBackdropSetting",
    "KEY_ASSISTANT_",
    "sidebarLegacyHighlightPercent",
    "assistantDesktopScalePercent",
)

errors: list[str] = []


def fail(message: str) -> None:
    errors.append(message)


def java_sources() -> list[Path]:
    return sorted(
        path
        for path in JAVA_ROOT.rglob("*")
        if path.is_file() and path.suffix in {".kt", ".java"}
    )


def check_package_paths() -> None:
    for path in java_sources():
        text = path.read_text(encoding="utf-8")
        match = PACKAGE_RE.search(text)
        if not match:
            fail(f"missing package declaration: {path.relative_to(ROOT)}")
            continue
        expected = ".".join(path.parent.relative_to(JAVA_ROOT).parts)
        if match.group(1) != expected:
            fail(
                f"package/path mismatch: {path.relative_to(ROOT)} declares "
                f"{match.group(1)}, expected {expected}"
            )


def check_source_markers() -> None:
    for path in java_sources():
        text = path.read_text(encoding="utf-8")
        if re.search(r"\b(?:TODO|FIXME|HACK)\b", text):
            fail(f"source marker found: {path.relative_to(ROOT)}")
        for symbol in STALE_SYMBOLS:
            if symbol in text:
                fail(f"stale removed-feature symbol {symbol!r}: {path.relative_to(ROOT)}")


def translation_catalog(path: Path) -> tuple[dict[str, str], int]:
    text = path.read_text(encoding="utf-8")
    label_block = re.search(r"val labels = mapOf\((.*?)\n\s*\)", text, re.DOTALL)
    pattern_block = re.search(
        r"val patterns = managerTranslationPatterns\((.*?)\n\s*\)", text, re.DOTALL
    )
    if not label_block or not pattern_block:
        fail(f"cannot parse translation catalog: {path.relative_to(ROOT)}")
        return {}, 0
    labels = {}
    for key, value in PAIR_RE.findall(label_block.group(1)):
        if key in labels:
            fail(f"duplicate translation key {key!r}: {path.relative_to(ROOT)}")
        labels[key] = value
    return labels, len(PAIR_RE.findall(pattern_block.group(1)))


def check_translations() -> None:
    catalogs = sorted(UI_ROOT.glob("Manager*.kt"))
    parsed = [
        (path, *translation_catalog(path))
        for path in catalogs
        if "val labels = mapOf" in path.read_text(encoding="utf-8")
    ]
    if not parsed:
        fail("no translation catalogs found")
        return
    base_path, base_labels, _ = parsed[0]
    translation_files = {path for path, _, _ in parsed}
    literals: set[str] = set()
    for path in java_sources() + sorted((ROOT / "app" / "src" / "main" / "res").rglob("*.xml")):
        if path in translation_files:
            continue
        text = path.read_text(encoding="utf-8")
        for match in re.finditer(r'"((?:[^"\\]|\\.)*)"', text):
            literals.add(
                match.group(1)
                .replace("\\n", "\n")
                .replace('\\"', '"')
                .replace("\\\\", "\\")
                .replace("\\$", "$")
            )
    base_keys = set(base_labels)
    for path, labels, pattern_count in parsed:
        if not labels:
            continue
        keys = set(labels)
        if keys != base_keys:
            missing = sorted(base_keys - keys)
            extra = sorted(keys - base_keys)
            fail(
                f"translation key drift in {path.name}: missing={missing[:5]} "
                f"extra={extra[:5]}"
            )
        if any(not value.strip() for value in labels.values()):
            fail(f"blank translation value in {path.name}")
        unused = sorted(keys - literals)
        if unused:
            fail(f"unused translation keys in {path.name}: {unused[:5]}")
    # The pattern list is intentionally small; keep the count aligned even though
    # its compiled form (Regex) is not directly comparable across files.
    expected_patterns = parsed[0][2]
    for path, _, pattern_count in parsed:
        if pattern_count != expected_patterns:
            fail(
                f"translation pattern drift in {path.name}: "
                f"{pattern_count} != {expected_patterns} ({base_path.name})"
            )
    check_theme_crack_copy(base_keys)


def check_theme_crack_copy(label_keys: set[str]) -> None:
    """The theme-crack card exposes host scope state and help copy; all of it must be translated."""
    path = UI_ROOT / "ThemeCrackUi.kt"
    text = path.read_text(encoding="utf-8")
    chinese_literals = {
        match.group(1)
        .replace("\\n", "\n")
        .replace('\\"', '"')
        .replace("\\\\", "\\")
        .replace("\\$", "$")
        for match in re.finditer(r'"((?:[^"\\]|\\.)*)"', text)
        if re.search(r"[\u4e00-\u9fff]", match.group(1))
    }
    missing = sorted(chinese_literals - label_keys)
    if missing:
        fail(f"ThemeCrack UI copy missing translations: {missing[:5]}")


def check_docs() -> None:
    readme = (ROOT / "README.md").read_text(encoding="utf-8")
    if "HyperRoundCorners" not in readme:
        fail("README.md no longer documents the HyperRoundCorners companion module")
    for removed in ("com.miui.securitycenter", "com.milink.service"):
        if removed in readme:
            fail(f"README.md still advertises removed target {removed}")
    notice = (ROOT / "NOTICE.md").read_text(encoding="utf-8")
    if "HyperRoundCorners" not in notice:
        fail("NOTICE.md no longer documents HyperRoundCorners")


def check_scopes() -> None:
    path = ROOT / "app" / "xposed-scope.list"
    entries = [line.strip() for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]
    if len(entries) != len(set(entries)):
        fail("app/xposed-scope.list contains duplicates")
    for removed in ("com.miui.securitycenter", "com.milink.service"):
        if removed in entries:
            fail(f"removed target remains in app/xposed-scope.list: {removed}")


def main() -> int:
    check_package_paths()
    check_source_markers()
    check_translations()
    check_docs()
    check_scopes()
    if errors:
        print("Quality gate failed:")
        for error in errors:
            print(f"  - {error}")
        return 1
    print(
        f"Quality gate passed: {len(java_sources())} Java/Kotlin sources, "
        "translation catalogs aligned, documentation current."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
