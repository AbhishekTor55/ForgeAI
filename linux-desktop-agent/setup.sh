#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
python3 -m venv .venv
.venv/bin/python -m pip install --upgrade pip
.venv/bin/python -m pip install -r requirements.txt
printf '\nSetup complete. Start it with: %s/.venv/bin/python %s/forge_linux_agent.py\n' "$PWD" "$PWD"
