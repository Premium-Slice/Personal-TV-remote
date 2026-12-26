#!/usr/bin/env python3
"""Publishes a version on GitHub, where the installed apps find it.

Usage: publish.py NOTES [--android APK] [--windows SETUP JAVA]

The version is `appVersion` in gradle.properties. It needs keystore.properties for the key that signs the app,
and git needs to be able to push to the repository.
"""
import argparse, base64, hashlib, json, os, shutil, subprocess, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BRANCH = "updates"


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


def git(folder, *arguments):
    return subprocess.run(["git", "-C", str(folder), *arguments], check=True, capture_output=True, text=True).stdout.strip()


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
        git(folder, "init", "-q")
        git(folder, "remote", "add", "origin", git(ROOT, "remote", "get-url", "origin"))
        for name in ("user.name", "user.email"):
            git(folder, "config", name, git(ROOT, "config", name))
        if git(folder, "ls-remote", "--heads", "origin", BRANCH):
            git(folder, "fetch", "-q", "--depth", "1", "origin", BRANCH)
            git(folder, "checkout", "-q", "-B", BRANCH, "FETCH_HEAD")
        else:
            git(folder, "checkout", "-q", "--orphan", BRANCH)
        # Phones that read the list just before this still need the files of the version before.
        listing = Path(folder, "update.txt")
        before = json.loads(listing.read_bytes().split(b"\n", 1)[1]) if listing.exists() else {}
        keep = {file["name"] for files in before.values() if isinstance(files, list) for file in files}
        for old in Path(folder).iterdir():
            if old.is_file() and old.name not in keep:
                old.unlink()
        for file in [file for files in kinds.values() for file in files]:
            shutil.copy(file, folder)
        listing.write_bytes(signature(content) + b"\n" + content)
        git(folder, "add", "-A")
        git(folder, "commit", "-q", "-m", f"TV Remote {version}\n\n{wanted.notes}")
        git(folder, "push", "-q", "origin", BRANCH)
    print(f"Version {version} is on the {BRANCH} branch")


if __name__ == "__main__":
    main()
