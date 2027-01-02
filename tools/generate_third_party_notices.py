#!/usr/bin/env python3
"""Generate THIRD_PARTY_NOTICES.md from CycloneDX SBOMs.

Usage:
    python tools/generate_third_party_notices.py [--check] [--output PATH] SBOM [SBOM ...]

The SBOMs are produced by `./gradlew sbom`:
    app/build/reports/cyclonedx/bom.json
    core/plugin-host/build/reports/cyclonedx/bom.json

The output is deterministic (no timestamps) so CI can run with --check and fail
when the committed notices drift from the resolved dependency graph.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_OUTPUT = REPO_ROOT / "THIRD_PARTY_NOTICES.md"
DEFAULT_SBOMS = [
    REPO_ROOT / "app/build/reports/cyclonedx/bom.json",
    REPO_ROOT / "core/plugin-host/build/reports/cyclonedx/bom.json",
]

# Build-time and runtime components that are not part of a runtimeClasspath SBOM.
# Keep versions in sync with gradle/libs.versions.toml.
EXTRA_COMPONENTS = [
    {
        "name": "desugar_jdk_libs",
        "group": "com.android.tools",
        "version": "2.1.5",
        "license": "GPL-2.0-only WITH Classpath-exception-2.0",
        "scope": "runtime (core library desugaring)",
        "url": "https://github.com/google/desugar_jdk_libs",
    },
    {
        "name": "Android Gradle Plugin",
        "group": "com.android.tools.build",
        "version": "8.13.2",
        "license": "Apache-2.0",
        "scope": "build only",
        "url": "https://developer.android.com/build",
    },
    {
        "name": "Kotlin Gradle Plugin / Compose Compiler Plugin",
        "group": "org.jetbrains.kotlin",
        "version": "2.2.21",
        "license": "Apache-2.0",
        "scope": "build only",
        "url": "https://kotlinlang.org/",
    },
    {
        "name": "Gradle",
        "group": "org.gradle",
        "version": "8.14.3",
        "license": "Apache-2.0",
        "scope": "build only",
        "url": "https://gradle.org/",
    },
    {
        "name": "CycloneDX Gradle Plugin",
        "group": "org.cyclonedx",
        "version": "2.4.1",
        "license": "Apache-2.0",
        "scope": "build only",
        "url": "https://github.com/CycloneDX/cyclonedx-gradle-plugin",
    },
]


# Some transitive POMs omit <licenses>. These entries were verified against each
# artifact's upstream repository LICENSE / published POM and are explicit per version
# so a future version cannot silently inherit a stale license.
LICENSE_OVERRIDES = {
    ("androidx.annotation", "annotation", "1.0.0"): "Apache-2.0",
    ("com.squareup.okhttp3", "okhttp", "4.12.0"): "Apache-2.0",
    ("com.squareup.okio", "okio", "3.6.0"): "Apache-2.0",
    ("com.squareup.okio", "okio-jvm", "3.6.0"): "Apache-2.0",
    ("org.jetbrains.kotlin", "kotlin-stdlib-jdk7", "1.9.10"): "Apache-2.0",
    ("org.jetbrains.kotlin", "kotlin-stdlib-jdk8", "1.9.10"): "Apache-2.0",
}


def license_of(component: dict) -> str:
    parts = []
    for entry in component.get("licenses", []) or []:
        if not isinstance(entry, dict):
            continue
        lic = entry.get("license")
        if isinstance(lic, dict):
            value = lic.get("id") or lic.get("name")
            if value:
                parts.append(str(value))
        expression = entry.get("expression")
        if expression:
            parts.append(str(expression))
    if not parts:
        return "UNKNOWN — verify before release"
    return " OR ".join(dict.fromkeys(parts))


def collect(sbom_paths: list[Path]) -> tuple[list[dict], list[str]]:
    merged: dict[tuple[str, str, str], dict] = {}
    warnings: list[str] = []
    for path in sbom_paths:
        if not path.is_file():
            raise FileNotFoundError(
                f"SBOM not found: {path}\nRun `./gradlew sbom` first."
            )
        data = json.loads(path.read_text(encoding="utf-8"))
        for comp in data.get("components", []) or []:
            group = str(comp.get("group") or "")
            name = str(comp.get("name") or "")
            version = str(comp.get("version") or "")
            if not name:
                continue
            # First-party Gradle modules are not third-party dependencies.
            if group.startswith("tuneunseal-android"):
                continue
            key = (group, name, version)
            if key not in merged:
                license_value = license_of(comp)
                if license_value.startswith("UNKNOWN") and key in LICENSE_OVERRIDES:
                    license_value = LICENSE_OVERRIDES[key]
                merged[key] = {
                    "group": group,
                    "name": name,
                    "version": version,
                    "license": license_value,
                }
    components = sorted(
        merged.values(), key=lambda c: (c["group"].lower(), c["name"].lower(), c["version"])
    )
    for comp in components:
        if comp["license"].startswith("UNKNOWN"):
            warnings.append(f"{comp['group']}:{comp['name']}:{comp['version']} has no license metadata")
    return components, warnings


def render(components: list[dict], warnings: list[str]) -> str:
    by_license: dict[str, int] = {}
    for comp in components:
        by_license[comp["license"]] = by_license.get(comp["license"], 0) + 1

    lines: list[str] = []
    lines.append("# Third-Party Notices")
    lines.append("")
    lines.append("<!-- Generated by tools/generate_third_party_notices.py from CycloneDX SBOMs. Do not edit by hand. -->")
    lines.append("")
    lines.append(
        "TuneUnseal for Android is distributed under the project license in `LICENSE`. "
        "This file lists third-party software components resolved for the application and the "
        "plugin host, together with the license metadata reported by their Maven artifacts. "
        "Full license texts of third-party components accompany their respective distributions; "
        "the project-level notices are in `NOTICE`."
    )
    lines.append("")
    lines.append(
        "The list is generated from `./gradlew sbom` (CycloneDX 1.5) and is checked in CI. "
        "Components whose metadata does not declare a license are marked `UNKNOWN` and fail the CI check."
    )
    lines.append("")
    lines.append("## Summary by license")
    lines.append("")
    lines.append("| License | Components |")
    lines.append("| --- | ---: |")
    for license_name in sorted(by_license):
        lines.append(f"| {license_name} | {by_license[license_name]} |")
    lines.append("")
    lines.append("## Components")
    lines.append("")
    lines.append("| Component | Version | License |")
    lines.append("| --- | --- | --- |")
    for comp in components:
        name = f"{comp['group']}:{comp['name']}" if comp["group"] else comp["name"]
        lines.append(f"| `{name}` | {comp['version']} | {comp['license']} |")
    lines.append("")
    lines.append("## Build tools and runtime components outside the SBOM configurations")
    lines.append("")
    lines.append("| Component | Version | License | Scope | Source |")
    lines.append("| --- | --- | --- | --- | --- |")
    for comp in EXTRA_COMPONENTS:
        lines.append(
            f"| `{comp['group']}:{comp['name']}` | {comp['version']} | {comp['license']} "
            f"| {comp['scope']} | {comp['url']} |"
        )
    lines.append("")
    lines.append("## Verification")
    lines.append("")
    if warnings:
        lines.append("The following components have no license metadata in their POM and must be verified:")
        lines.append("")
        for warning in warnings:
            lines.append(f"- {warning}")
    else:
        lines.append(
            "All components in the generated SBOMs declare license metadata. "
            "Chicory 1.7.5 (`com.dylibso.chicory:runtime`, `wasi`, `wasm`, `log`) is Apache-2.0 "
            "per its Maven POM and the upstream repository LICENSE; the upstream repository has "
            "no root NOTICE file, and the published jars contain no LICENSE/NOTICE entries."
        )
    lines.append("")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sboms", nargs="*", type=Path, default=DEFAULT_SBOMS)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--check", action="store_true", help="fail if output differs from the existing file")
    args = parser.parse_args()

    sboms = [p if p.is_absolute() else (Path.cwd() / p) for p in (args.sboms or DEFAULT_SBOMS)]
    components, warnings = collect(sboms)
    content = render(components, warnings)

    output = args.output if args.output.is_absolute() else (Path.cwd() / args.output)
    if args.check:
        if warnings:
            for warning in warnings:
                print(f"ERROR: {warning}", file=sys.stderr)
            return 1
        if not output.is_file():
            print(f"ERROR: {output} does not exist; run without --check", file=sys.stderr)
            return 1
        if output.read_text(encoding="utf-8") != content:
            print(
                f"ERROR: {output} is out of date; regenerate with tools/generate_third_party_notices.py",
                file=sys.stderr,
            )
            return 1
        print(f"OK: {output} matches SBOMs ({len(components)} components)")
        return 0

    output.write_text(content, encoding="utf-8", newline="\n")
    print(f"Wrote {output} ({len(components)} components, {len(warnings)} warnings)")
    for warning in warnings:
        print(f"WARNING: {warning}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
