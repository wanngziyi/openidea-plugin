#!/usr/bin/env python3
import json
import os
import platform
from pathlib import Path

root = Path(__file__).resolve().parent.parent
if os.environ.get("OPENIDEA_PLUGINS_DIR"):
    directory = Path(os.environ["OPENIDEA_PLUGINS_DIR"]).expanduser()
elif platform.system() == "Darwin":
    directory = Path.home() / "Library/Application Support/ai.l0ng.openidea/plugins"
elif platform.system() == "Windows":
    directory = Path(os.environ["APPDATA"]) / "ai.l0ng.openidea/plugins"
else:
    directory = Path(os.environ.get("XDG_DATA_HOME", str(Path.home() / ".local/share"))) / "ai.l0ng.openidea/plugins"
if not (root / "dist/plugin.wasm").is_file() or not (root / "agent/sql-agent.jar").is_file():
    raise SystemExit("Build the plugin before linking")
directory.mkdir(parents=True, exist_ok=True)
file = directory / "links.json"
data = json.loads(file.read_text()) if file.exists() else {"paths": []}
paths = data.setdefault("paths", [])
if str(root) not in paths:
    paths.append(str(root))
temporary = directory / "links.json.tmp"
temporary.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")
temporary.replace(file)
print("Linked:", root)
print("Open OpenIDEA Settings > Plugins to review and authorize this local plugin.")
print("No grants or executable pins were changed.")
