#!/usr/bin/env python3
"""Prettier's ignore files and `--ignore-unknown` choose the files; a list of extensions here would drift from them."""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path


def main() -> None:
    edited = json.load(sys.stdin.buffer)["tool_input"].get("file_path")
    ui = Path(os.environ["CLAUDE_PROJECT_DIR"], "ui").resolve()
    prettier = ui / "node_modules/.bin/prettier"
    if not edited or not prettier.exists():
        return
    file = Path(edited).resolve()
    if file.is_relative_to(ui):
        # A file caught mid-edit may not parse. The gate's format check reports that, not this hook.
        subprocess.run([prettier, "--write", "--ignore-unknown", "--log-level", "silent", file], cwd=ui, check=False)


if __name__ == "__main__":
    main()
