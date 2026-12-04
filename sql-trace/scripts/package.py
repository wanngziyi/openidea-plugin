#!/usr/bin/env python3
import re
import zipfile
from pathlib import Path

root = Path(__file__).resolve().parent.parent
manifest = (root / "plugin.toml").read_text()
plugin_id = re.search(r'^id\s*=\s*"([^"]+)"', manifest, re.M).group(1)
version = re.search(r'^version\s*=\s*"([^"]+)"', manifest, re.M).group(1)
files = [root / p for p in ["plugin.toml", "dist/plugin.wasm", "agent/sql-agent.jar", "README.md", "LICENSE", "NOTICE.md",
                          "icons/sql-trace.svg", "icons/sql-trace-dark.svg", "icons/sql-trace-view.svg"]]
files += sorted((root / "web").rglob("*"))
files = [p for p in files if not p.is_dir()]
for file in files:
    if not file.is_file() or file.is_symlink() or not file.resolve().is_relative_to(root):
        raise SystemExit("Invalid or missing package file: " + str(file))
if (root / "dist/plugin.wasm").read_bytes()[:8] != b"\x00asm\x0d\x00\x01\x00":
    raise SystemExit("Expected a WASI component, not a core Wasm module")
output = root / "dist" / (plugin_id + "-" + version + ".oiplugin")
with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
    for file in files:
        archive.write(file, file.relative_to(root).as_posix())
print("Package:", output)
print("Files:", len(files))
print("Validation: component header, required artifacts, no external paths/symlinks")
print("The OpenIDEA host performs final manifest/WIT/permission validation on installation.")
