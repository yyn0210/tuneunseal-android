#!/usr/bin/env python3
"""Fail-closed sensitive artifact, path and secret scan for the public repository.

Scans every tracked file and every non-ignored untracked file in the git
repository and fails (exit code 1) when it finds:

* `*.tupkg` packages, `plugin.wasm` files, ZIP archives containing plugin
  payloads, or WASM modules other than the tiny synthetic test fixtures under
  `core/plugin-host/src/test/resources/wasm/`;
* keystores, private keys, `.env` files or `local.properties`;
* high-signal credential literals (private key blocks, cloud/GitHub tokens,
  embedded WASM base64, hard-coded secret assignments);
* private repository/workspace markers and local absolute paths. The built-in
  private markers are stored encoded so this scanner does not itself publish
  the identifiers it blocks;
* optional additional private terms loaded from an untracked local denylist
  file (`--denylist-file`, `TUNEUNSEAL_SENSITIVE_DENYLIST_FILE`, or the
  git-ignored default `.sensitive-denylist.local`) and/or from
  `TUNEUNSEAL_SENSITIVE_DENYLIST` (newline-separated terms). Terms are literal
  case-insensitive substrings unless prefixed with `re:` (then a regular
  expression). The denylist file must not be tracked by git. Missing explicit
  files and malformed patterns fail closed.

Every text file is scanned, including Markdown. The scan is intentionally
conservative: an unreadable file or git failure is an error, never a silent
pass.
"""

from __future__ import annotations

import argparse
import base64
import io
import os
import re
import subprocess
import sys
import zipfile
from dataclasses import dataclass
from pathlib import Path

ALLOWED_SYNTHETIC_WASM_DIR = "core/plugin-host/src/test/resources/wasm/"
MAX_SYNTHETIC_WASM_BYTES = 1024
DEFAULT_DENYLIST_FILENAME = ".sensitive-denylist.local"
ENV_DENYLIST_FILE = "TUNEUNSEAL_SENSITIVE_DENYLIST_FILE"
ENV_DENYLIST_TERMS = "TUNEUNSEAL_SENSITIVE_DENYLIST"

FORBIDDEN_NAMES = (
    re.compile(r".*\.tupkg$", re.IGNORECASE),
    re.compile(r"(^|.*/)plugin\.wasm$", re.IGNORECASE),
    re.compile(r".*\.(jks|keystore|p12|pfx|pem|key|der|jceks|bks)$", re.IGNORECASE),
    re.compile(r"(^|.*/)local\.properties$", re.IGNORECASE),
    re.compile(r"(^|.*/)\.env(\..*)?$", re.IGNORECASE),
    re.compile(r"(^|.*/)id_rsa($|\.)", re.IGNORECASE),
    re.compile(r"(^|.*/)id_ed25519($|\.)", re.IGNORECASE),
)

TEXT_PATTERNS = [
    (
        "private key block",
        re.compile(r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"),
    ),
    (
        "AWS access key id",
        re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    ),
    (
        "GitHub token",
        re.compile(
            r"\b(?:gh[pousr]_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{20,})\b"
        ),
    ),
    (
        "GitLab personal access token",
        re.compile(r"\bglpat-[A-Za-z0-9_-]{20,}\b"),
    ),
    (
        "Google API key",
        re.compile(r"\bAIza[0-9A-Za-z_\-]{35}\b"),
    ),
    (
        "Slack token",
        re.compile(r"\bxox[baprs]-[A-Za-z0-9-]{10,}\b"),
    ),
    (
        "embedded WASM base64",
        re.compile(r"AGFzbQ[A-Za-z0-9+/=]{160,}"),
    ),
    (
        "hard-coded secret assignment",
        re.compile(
            r"(?i)\b(client_secret|app_secret|api_secret|private_key|signing_password|store_password)\b"
            r"\s*[:=]\s*[\"'][^\"'\s]{8,}[\"']"
        ),
    ),
]


def _decode_b64(value: str) -> str:
    return base64.b64decode(value).decode("utf-8")


# Built-in private markers are stored encoded so the public scanner does not
# itself disclose the private host/slug/path it is configured to block.
_PRIVATE_MARKERS = (
    ("private plugin repository host", _decode_b64("Z2l0LmphbmVsdW8uY29t")),
    ("private plugin repository name", _decode_b64("dHVuZXVuc2VhbC1wbHVnaW5z")),
    ("local workspace path marker", _decode_b64("d29ya3NwYWNlc19hZ2VudHM=")),
)

PRIVATE_PATH_PATTERNS = [
    (label, re.compile(re.escape(marker), re.IGNORECASE))
    for label, marker in _PRIVATE_MARKERS
]

PRIVATE_TEXT_PATTERNS = PRIVATE_PATH_PATTERNS + [
    (
        "local Windows absolute path",
        re.compile(r"(?<![A-Za-z0-9])[A-Za-z]:\\[^\s`'\"<>|]+"),
    ),
    (
        "local Unix home path",
        re.compile(r"(?<![\w:/])/(?:home|Users)/[A-Za-z0-9._-]+/"),
    ),
]

BINARY_SUFFIXES = {
    ".apk", ".aab", ".aar", ".jar", ".zip", ".dex", ".so", ".dll", ".exe",
    ".png", ".jpg", ".jpeg", ".webp", ".ico", ".ttf", ".otf", ".woff", ".woff2",
    ".mp3", ".flac", ".wav", ".ogg", ".m4a", ".mp4", ".wasm",
}

ALLOWED_BINARY_PREFIXES = (
    "gradle/wrapper/gradle-wrapper.jar",
    "app/src/main/res/",
)


@dataclass(frozen=True)
class DenyRule:
    source: str
    pattern: re.Pattern[str]

    @property
    def label(self) -> str:
        return self.source


def git_files(root: Path) -> list[str]:
    cmd = ["git", "-C", str(root), "ls-files", "-z", "--cached", "--others", "--exclude-standard"]
    result = subprocess.run(cmd, capture_output=True)
    if result.returncode != 0:
        raise RuntimeError(
            "git ls-files failed: " + result.stderr.decode("utf-8", "replace").strip()
        )
    return sorted({p for p in result.stdout.decode("utf-8").split("\0") if p})


def git_tracked(root: Path) -> set[str]:
    cmd = ["git", "-C", str(root), "ls-files", "-z", "--cached"]
    result = subprocess.run(cmd, capture_output=True)
    if result.returncode != 0:
        raise RuntimeError(
            "git ls-files --cached failed: "
            + result.stderr.decode("utf-8", "replace").strip()
        )
    return {p for p in result.stdout.decode("utf-8").split("\0") if p}


def _compile_deny_rule(source: str, term: str) -> DenyRule:
    if term.startswith("re:"):
        try:
            pattern = re.compile(term[3:], re.IGNORECASE)
        except re.error as exc:
            raise RuntimeError(f"invalid denylist regex in {source}: {exc}") from exc
    else:
        pattern = re.compile(re.escape(term), re.IGNORECASE)
    return DenyRule(source=source, pattern=pattern)


def load_denylist(
    root: Path,
    explicit_file: Path | None,
    tracked: set[str],
) -> tuple[list[DenyRule], set[Path]]:
    rules: list[DenyRule] = []
    skip_paths: set[Path] = set()

    env_terms = os.environ.get(ENV_DENYLIST_TERMS)
    if env_terms:
        for index, raw in enumerate(env_terms.splitlines(), start=1):
            term = raw.strip()
            if not term or term.startswith("#"):
                continue
            rules.append(_compile_deny_rule(f"environment denylist term #{index}", term))

    env_file = os.environ.get(ENV_DENYLIST_FILE)
    selected: list[tuple[Path, bool]] = []
    if explicit_file is not None:
        selected.append((explicit_file, True))
    elif env_file:
        selected.append((Path(env_file), True))
    else:
        default = root / DEFAULT_DENYLIST_FILENAME
        if default.exists():
            selected.append((default, False))

    root_resolved = root.resolve()
    for candidate, _required in selected:
        path = candidate if candidate.is_absolute() else (root / candidate)
        if not path.exists():
            raise RuntimeError(f"denylist file not found: {path}")
        resolved = path.resolve()
        if not resolved.is_file():
            raise RuntimeError(f"denylist path is not a file: {resolved}")
        try:
            rel = resolved.relative_to(root_resolved).as_posix()
        except ValueError:
            rel = None
        if rel is not None and rel in tracked:
            raise RuntimeError(f"denylist file must not be tracked by git: {rel}")
        skip_paths.add(resolved)
        try:
            content = resolved.read_text(encoding="utf-8")
        except OSError as exc:
            raise RuntimeError(f"cannot read denylist file {resolved}: {exc}") from exc
        display = rel or resolved.name
        for index, raw in enumerate(content.splitlines(), start=1):
            term = raw.strip()
            if not term or term.startswith("#"):
                continue
            rules.append(_compile_deny_rule(f"local denylist {display} line {index}", term))

    return rules, skip_paths


def scan_zip(data: bytes) -> str | None:
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as zf:
            names = set(zf.namelist())
            if "plugin.wasm" in names or ("plugin.json" in names and any(n.endswith(".wasm") for n in names)):
                return "ZIP archive contains a TuneUnseal plugin payload"
            if any(n.endswith(".tupkg") for n in names) or "AndroidManifest.xml" in names and "classes.dex" in names:
                return "ZIP archive contains an Android app package or .tupkg"
    except zipfile.BadZipFile:
        return None
    return None


def scan(
    root: Path,
    explicit_denylist: Path | None = None,
) -> tuple[int, list[str], dict[str, int]]:
    violations: list[str] = []
    stats = {"files": 0, "text": 0, "binary": 0, "wasm_fixtures": 0, "denylist_rules": 0}
    tracked = git_tracked(root)
    deny_rules, skip_paths = load_denylist(root, explicit_denylist, tracked)
    stats["denylist_rules"] = len(deny_rules)

    for rel in git_files(root):
        path = root / rel
        if not path.is_file():
            violations.append(f"{rel}: listed by git but missing on disk")
            continue
        if path.resolve() in skip_paths:
            continue
        stats["files"] += 1
        for pattern in FORBIDDEN_NAMES:
            if pattern.match(rel):
                violations.append(f"{rel}: forbidden filename/extension")
                break
        for label, pattern in PRIVATE_PATH_PATTERNS:
            if pattern.search(rel):
                violations.append(f"{rel}: path matches {label}")
        for rule in deny_rules:
            if rule.pattern.search(rel):
                violations.append(f"{rel}: path matches {rule.label}")

        suffix = path.suffix.lower()
        try:
            data = path.read_bytes()
        except OSError as exc:
            violations.append(f"{rel}: unreadable ({exc})")
            continue

        if suffix == ".wasm":
            allowed = rel.startswith(ALLOWED_SYNTHETIC_WASM_DIR) and len(data) <= MAX_SYNTHETIC_WASM_BYTES
            if allowed and data.startswith(b"\x00asm"):
                stats["wasm_fixtures"] += 1
            else:
                violations.append(
                    f"{rel}: WASM module outside the small synthetic test fixture allowlist "
                    f"({len(data)} bytes)"
                )
            continue

        looks_zip = data.startswith(b"PK\x03\x04")
        if looks_zip and not rel.startswith(ALLOWED_BINARY_PREFIXES):
            reason = scan_zip(data)
            if reason:
                violations.append(f"{rel}: {reason}")
                continue

        is_binary = suffix in BINARY_SUFFIXES or b"\x00" in data[:8192]
        if is_binary:
            stats["binary"] += 1
            if not rel.startswith(ALLOWED_BINARY_PREFIXES) and not rel.startswith("gradle/wrapper/"):
                violations.append(f"{rel}: binary file is not on the allowlist")
            continue

        stats["text"] += 1
        if data.startswith(b"\xfe\xed\xfe\xed"):
            violations.append(f"{rel}: Java KeyStore binary")
            continue
        text = data.decode("utf-8", errors="replace")
        for label, pattern in TEXT_PATTERNS + PRIVATE_TEXT_PATTERNS:
            match = pattern.search(text)
            if match:
                line_no = text.count("\n", 0, match.start()) + 1
                # Never echo the matched text: it may be a real secret.
                violations.append(f"{rel}:{line_no}: {label}")
        for rule in deny_rules:
            match = rule.pattern.search(text)
            if match:
                line_no = text.count("\n", 0, match.start()) + 1
                violations.append(f"{rel}:{line_no}: {rule.label}")
    return stats["files"], violations, stats


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument(
        "--denylist-file",
        type=Path,
        default=None,
        help=(
            "Optional untracked local denylist file (one literal term per line, or 're:<regex>'); "
            f"defaults to {DEFAULT_DENYLIST_FILENAME} when present"
        ),
    )
    args = parser.parse_args()
    root = args.root.resolve()
    try:
        total, violations, stats = scan(root, args.denylist_file)
    except Exception as exc:  # fail closed
        print(f"ERROR: sensitive scan could not complete: {exc}", file=sys.stderr)
        return 2

    if violations:
        print(f"FAIL: {len(violations)} sensitive artifact/secret violation(s):", file=sys.stderr)
        for violation in violations:
            print(f"  - {violation}", file=sys.stderr)
        return 1
    print(
        "OK: sensitive scan passed "
        f"({stats['files']} files scanned, {stats['text']} text, {stats['binary']} allowlisted binaries, "
        f"{stats['wasm_fixtures']} synthetic wasm fixtures, {stats['denylist_rules']} denylist rule(s))"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
