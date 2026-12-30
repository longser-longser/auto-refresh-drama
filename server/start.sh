#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
PYLIBS="../.toolchain/pylibs"
if [ -d "$PYLIBS" ]; then
  export PYTHONPATH="$PYLIBS:${PYTHONPATH:-}"
  exec python3 -m uvicorn app.main:app --host "${HOST:-0.0.0.0}" --port "${PORT:-8000}"
fi

VENV_DIR="../.toolchain/venv"
if [ -d "$VENV_DIR" ]; then
  exec "$VENV_DIR/bin/uvicorn" app.main:app --host "${HOST:-0.0.0.0}" --port "${PORT:-8000}"
fi

exec python3 -m uvicorn app.main:app --host "${HOST:-0.0.0.0}" --port "${PORT:-8000}"
