#!/usr/bin/env python3
"""Regression tests for tools/sensitive_scan.py.

Each test builds a throwaway git repository with a single leak-category
fixture and checks that the scanner fails closed on it. Leak markers are
stored encoded/assembled at runtime so this test file itself does not contain
the literals it verifies the scanner blocks.
"""

from __future__ import annotations

import base64
import io
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import sensitive_scan as scanner  # noqa: E402


def _decode(value: str) -> str:
    return base64.b64decode(value).decode("utf-8")


HOST_MARKER = _decode("Z2l0LmphbmVsdW8uY29t")
REPO_MARKER = _decode("dHVuZXVuc2VhbC1wbHVnaW5z")
WORKSPACE_MARKER = _decode("d29ya3NwYWNlc19hZ2VudHM=")


class SensitiveScanTests(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        subprocess.run(["git", "init", "-q", str(self.root)], check=True)
        subprocess.run(
            ["git", "-C", str(self.root), "config", "user.email", "test@example.invalid"],
            check=True,
        )
        subprocess.run(
            ["git", "-C", str(self.root), "config", "user.name", "Test"],
            check=True,
        )
        self.addCleanup(self._tmp.cleanup)

    def write_text(self, rel: str, content: str) -> Path:
        path = self.root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        return path

    def write_bytes(self, rel: str, content: bytes) -> Path:
        path = self.root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return path

    def scan_violations(self, explicit_denylist: Path | None = None) -> list[str]:
        _, violations, _ = scanner.scan(self.root, explicit_denylist)
        return violations

    def assert_label(self, label: str, explicit_denylist: Path | None = None) -> None:
        violations = self.scan_violations(explicit_denylist)
        self.assertTrue(
            any(label in violation for violation in violations),
            f"expected label {label!r} in {violations}",
        )

    def test_clean_repository_passes(self) -> None:
        self.write_text(
            "README.md",
            "# Demo\n\nBenign docs mention .tupkg as a user-installed package format.\n"
            "See https://github.com/example/project for upstream.\n",
        )
        self.write_text("tools/example.py", "print('hello')\n")
        self.assertEqual(self.scan_violations(), [])

    def test_tupkg_filename_is_blocked(self) -> None:
        self.write_bytes("packages/demo.tupkg", b"not-a-real-package")
        self.assert_label("forbidden filename/extension")

    def test_plugin_wasm_filename_is_blocked(self) -> None:
        self.write_bytes("packages/plugin.wasm", b"\x00asm\x01\x00\x00\x00")
        self.assert_label("forbidden filename/extension")

    def test_plugin_zip_payload_is_blocked(self) -> None:
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("plugin.wasm", b"\x00asm\x01\x00\x00\x00")
        self.write_bytes("bundle.zip", buffer.getvalue())
        self.assert_label("ZIP archive contains a TuneUnseal plugin payload")

    def test_keystore_filename_is_blocked(self) -> None:
        self.write_bytes("release.jks", b"\xfe\xed\xfe\xed")
        self.assert_label("forbidden filename/extension")

    def test_private_key_material_in_markdown_is_blocked(self) -> None:
        # Assembled at runtime so this test file is not itself a violation.
        block = "-----BEGIN " + "PRIVATE KEY-----"
        self.write_text("docs/notes.md", f"# Notes\n\n{block}\n")
        self.assert_label("private key block")

    def test_high_signal_tokens_in_markdown_are_blocked(self) -> None:
        github_token = "ghp_" + "A" * 36
        aws_key = "AKIA" + "B" * 16
        self.write_text("docs/tokens.md", f"github: {github_token}\naws: {aws_key}\n")
        self.assert_label("GitHub token")
        self.assert_label("AWS access key id")

    def test_private_markers_in_markdown_are_blocked(self) -> None:
        cases = [
            (HOST_MARKER, "private plugin repository host"),
            (REPO_MARKER, "private plugin repository name"),
            (WORKSPACE_MARKER, "local workspace path marker"),
        ]
        for index, (marker, label) in enumerate(cases):
            with self.subTest(label=label):
                self.write_text(f"docs/leak-{index}.md", f"# Leak\n\n{marker}\n")
                self.assert_label(label)

    def test_private_markers_in_paths_are_blocked(self) -> None:
        self.write_text(f"docs/{REPO_MARKER}/notes.txt", "benign content\n")
        self.assert_label("path matches private plugin repository name")

    def test_local_absolute_paths_are_blocked(self) -> None:
        windows_path = "D:" + "\\" + "workspace" + "\\" + "repo"
        unix_path = "/" + "home" + "/" + "someone" + "/" + "repo"
        self.write_text(
            "docs/paths.md",
            f"# Paths\n\nwindows: {windows_path}\nunix: {unix_path}\n",
        )
        self.assert_label("local Windows absolute path")
        self.assert_label("local Unix home path")

    def test_optional_untracked_local_denylist_file(self) -> None:
        self.write_text(scanner.DEFAULT_DENYLIST_FILENAME, "customsecretterm\n# comment\n")
        self.write_text("docs/notes.md", "mentions customsecretterm in prose\n")
        self.assert_label("local denylist .sensitive-denylist.local line 1")

    def test_env_denylist_terms(self) -> None:
        self.write_text("docs/notes.md", "mentions envsecretterm in prose\n")
        with mock.patch.dict(os.environ, {scanner.ENV_DENYLIST_TERMS: "envsecretterm"}, clear=False):
            self.assert_label("environment denylist term #1")

    def test_env_denylist_file(self) -> None:
        deny_file = self.write_text("custom-deny.txt", "filesecretterm\n")
        self.write_text("docs/notes.md", "mentions filesecretterm in prose\n")
        with mock.patch.dict(
            os.environ,
            {scanner.ENV_DENYLIST_FILE: str(deny_file)},
            clear=False,
        ):
            self.assert_label("local denylist custom-deny.txt line 1")

    def test_regex_denylist_entry(self) -> None:
        self.write_text("docs/notes.md", "mentions regextoken123 in prose\n")
        with mock.patch.dict(
            os.environ,
            {scanner.ENV_DENYLIST_TERMS: "re:regextoken[0-9]{3}"},
            clear=False,
        ):
            self.assert_label("environment denylist term #1")

    def test_tracked_denylist_file_is_rejected(self) -> None:
        self.write_text(scanner.DEFAULT_DENYLIST_FILENAME, "customsecretterm\n")
        subprocess.run(
            ["git", "-C", str(self.root), "add", scanner.DEFAULT_DENYLIST_FILENAME],
            check=True,
        )
        with self.assertRaisesRegex(RuntimeError, "must not be tracked"):
            scanner.scan(self.root)

    def test_missing_explicit_denylist_file_fails_closed(self) -> None:
        missing = self.root / "missing-denylist.txt"
        with self.assertRaisesRegex(RuntimeError, "denylist file not found"):
            scanner.scan(self.root, explicit_denylist=missing)

    def test_malformed_regex_fails_closed(self) -> None:
        self.write_text(scanner.DEFAULT_DENYLIST_FILENAME, "re:[\n")
        with self.assertRaisesRegex(RuntimeError, "invalid denylist regex"):
            scanner.scan(self.root)


if __name__ == "__main__":
    unittest.main(verbosity=2)
