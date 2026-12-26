"""Rewrites jars without their own compression, because the installer compresses better."""
import sys
import zipfile
from pathlib import Path

for jar in Path(sys.argv[1]).glob("*.jar"):
    new = jar.with_suffix(".new")
    with zipfile.ZipFile(jar) as old, zipfile.ZipFile(new, "w", zipfile.ZIP_STORED) as out:
        for entry in old.infolist():
            data = old.read(entry)
            entry.compress_type = zipfile.ZIP_STORED
            out.writestr(entry, data)
    new.replace(jar)
