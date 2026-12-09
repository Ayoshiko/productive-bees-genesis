"""Validate a Forge release tag and prepare safe CurseForge action outputs."""

from __future__ import annotations

import json
import os
import re
import secrets
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
VERSION_SUFFIX = "-forge-1.20.1"


def read_properties() -> dict[str, str]:
    properties: dict[str, str] = {}
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        properties[key.strip()] = value.strip()
    return properties


def validate_release() -> dict[str, str]:
    properties = read_properties()
    version = properties.get("mod_version", "")
    mod_id = properties.get("mod_id", "")
    tag = os.environ.get("RELEASE_TAG", "").strip()
    body = os.environ.get("RELEASE_BODY", "").strip().replace("\r\n", "\n")
    is_prerelease = os.environ.get("RELEASE_IS_PRERELEASE", "").lower() == "true"
    metadata_file = os.environ.get("RELEASE_METADATA_FILE", "").strip()
    if metadata_file:
        metadata = json.loads(Path(metadata_file).read_text(encoding="utf-8"))
        body = str(metadata.get("body", "")).strip().replace("\r\n", "\n")
        is_prerelease = bool(metadata.get("prerelease", False))

    version_pattern = r"\d+\.\d+\.\d+-forge-1\.20\.1(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?"
    if not re.fullmatch(version_pattern, version):
        raise ValueError("gradle.properties mod_version does not follow the Forge 1.20.1 version format")
    if not mod_id:
        raise ValueError("gradle.properties is missing mod_id")
    if tag != f"v{version}":
        raise ValueError(f"release tag {tag!r} does not match v{version}")
    if not body:
        raise ValueError("the GitHub Release body is empty")
    if not re.search(r"(?m)^##[ \t]+English[ \t]*$", body):
        raise ValueError("the GitHub Release body must include a ## English section")

    version_suffix = version.partition(VERSION_SUFFIX)[2]
    if bool(version_suffix) != is_prerelease:
        raise ValueError("GitHub Release prerelease status does not match the Forge version suffix")
    if not version_suffix:
        version_type = "release"
    elif re.search(r"(?:^|[-.])alpha(?:$|[.-])", version_suffix, re.IGNORECASE):
        version_type = "alpha"
    else:
        version_type = "beta"

    return {
        "version": version,
        "name": f"Productive Bees Genesis {version} (Forge 1.20.1)",
        "version_type": version_type,
        "artifact": f"build/distributions/{mod_id}-{version}-all.jar",
        "changelog": body,
    }


def write_outputs(outputs: dict[str, str]) -> None:
    output_path = os.environ.get("GITHUB_OUTPUT")
    if not output_path:
        raise ValueError("GITHUB_OUTPUT is not set")

    lines: list[str] = []
    for key, value in outputs.items():
        if "\n" not in value and "\r" not in value:
            lines.append(f"{key}={value}")
            continue

        delimiter = f"FORGE_RELEASE_{secrets.token_hex(16)}"
        while any(line == delimiter for line in value.splitlines()):
            delimiter = f"FORGE_RELEASE_{secrets.token_hex(16)}"
        lines.extend((f"{key}<<{delimiter}", value, delimiter))

    with Path(output_path).open("a", encoding="utf-8", newline="\n") as output:
        output.write("\n".join(lines) + "\n")


def main() -> int:
    try:
        outputs = validate_release()
        write_outputs(outputs)
    except (OSError, ValueError) as error:
        print(f"Forge CurseForge release validation failed: {error}", file=sys.stderr)
        return 1

    print(
        "Validated Forge release "
        f"{outputs['version']} ({outputs['version_type']}) and prepared "
        f"{outputs['artifact']}"
    )
    return 0


if __name__ == "__main__":
	sys.exit(main())
