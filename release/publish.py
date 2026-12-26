#!/usr/bin/env python3
"""Publishes a version on GitHub, where the installed apps find it.

Usage: publish.py NOTES [--android APK] [--windows SETUP JAVA]

The version is `appVersion` in gradle.properties. It needs keystore.properties for the key that signs the app,
and the GitHub command line tool signed in to an account that can write to the repository.
"""
import argparse, base64, hashlib, json, os, subprocess, tempfile
from pathlib import Path
from urllib.parse import quote

ROOT = Path(__file__).resolve().parent.parent
REPOSITORY = "Premium-Slice/personal-tv-remote"


def properties(name):
    lines = (ROOT / name).read_text().splitlines()
    return dict(line.split("=", 1) for line in lines if "=" in line and not line.startswith("#"))


def signature(content):
    """The apps accept a list only with this. The key stays in memory and in a pipe, never in a file."""
    signing = properties("keystore.properties")
    key = subprocess.run(
        ["openssl", "pkcs12", "-in", signing["storeFile"], "-nocerts", "-nodes", "-passin", "env:STORE_PASSWORD"],
        env={**os.environ, "STORE_PASSWORD": signing["storePassword"]}, capture_output=True, check=True).stdout
    read, write = os.pipe()
    os.write(write, key)
    os.close(write)
    with tempfile.NamedTemporaryFile() as file:
        file.write(content)
        file.flush()
        result = subprocess.run(["openssl", "dgst", "-sha256", "-sign", f"/dev/fd/{read}", file.name], pass_fds=[read], capture_output=True, check=True)
    return base64.b64encode(result.stdout)


def describe(path):
    return {"name": path.name, "size": path.stat().st_size, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}


def github(*arguments, method="GET"):
    result = subprocess.run(["gh", "api", "-X", method, *arguments], capture_output=True, text=True)
    if result.returncode:
        raise SystemExit(f"GitHub refused: {result.stdout[:300]} {result.stderr[:300]}")
    return json.loads(result.stdout) if result.stdout.strip() else None


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("notes")
    parser.add_argument("--android", nargs=1, type=Path, default=[])
    parser.add_argument("--windows", nargs=2, type=Path, default=[], help="the installer first, then its Java part")
    wanted = parser.parse_args()
    version = properties("gradle.properties")["appVersion"]
    kinds = {kind: files for kind, files in (("android", wanted.android), ("windows", wanted.windows)) if files}
    if not kinds:
        parser.error("name at least one file")
    content = json.dumps({"version": version, **{kind: [describe(file) for file in files] for kind, files in kinds.items()}}).encode()
    with tempfile.TemporaryDirectory() as folder:
        listing = Path(folder, "update.txt")
        listing.write_bytes(signature(content) + b"\n" + content)
        # Apps see a release only once it is complete, so it stays a draft until every file is there.
        draft = github(f"repos/{REPOSITORY}/releases", "-f", f"tag_name=v{version}", "-f", f"name=TV Remote {version}",
                       "-f", f"body={wanted.notes}", "-f", "target_commitish=main", "-F", "draft=true", method="POST")
        for file in [file for files in kinds.values() for file in files] + [listing]:
            github(f"https://uploads.github.com/repos/{REPOSITORY}/releases/{draft['id']}/assets?name={quote(file.name)}",
                   "-H", "Content-Type: application/octet-stream", "--input", str(file), method="POST")
        done = github(f"repos/{REPOSITORY}/releases/{draft['id']}", "-F", "draft=false", "-f", "make_latest=true", method="PATCH")
    print(done["html_url"])


if __name__ == "__main__":
    main()
