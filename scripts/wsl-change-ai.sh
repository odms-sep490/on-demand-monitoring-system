#!/usr/bin/env bash
# Starts the CPU-only image quality worker (Python/change-detection/quality_service.py) in WSL.
set -euo pipefail
project="${1:?Project path required}"
runtime="$project/.ai-runtime/image-quality"
mkdir -p "$runtime"
export UV_CACHE_DIR="$runtime/cache"
export UV_PYTHON_INSTALL_DIR="$runtime/python"
if ! command -v curl >/dev/null; then
  echo 'Installing curl and certificate tools for AI Worker.'
  sudo apt-get update
  sudo apt-get install -y curl ca-certificates
fi
uv="$runtime/bin/uv"
if [[ ! -x "$uv" && -x "$HOME/.local/bin/uv" ]]; then
  uv="$HOME/.local/bin/uv"
elif [[ ! -x "$uv" ]] && command -v uv >/dev/null; then
  uv="$(command -v uv)"
fi
if [[ ! -x "$uv" ]]; then
  curl -fsSL https://astral.sh/uv/install.sh -o "$runtime/install-uv.sh"
  UV_INSTALL_DIR="$runtime/bin" UV_NO_MODIFY_PATH=1 sh "$runtime/install-uv.sh"
fi
if [[ ! -x "$runtime/venv/bin/python" ]]; then
  if command -v python3.11 >/dev/null; then
    "$uv" venv --python "$(command -v python3.11)" "$runtime/venv"
  else
    "$uv" venv --python 3.11 "$runtime/venv"
  fi
fi
python="$runtime/venv/bin/python"
if ! "$python" -c 'import fastapi, uvicorn, cv2, PIL, numpy' >/dev/null 2>&1; then
  "$uv" pip install --python "$python" -r "$project/Python/change-detection/requirements-quality.txt"
fi
# Read only the worker token; never source the project's shell-incompatible .env.
export IMAGE_QUALITY_INTERNAL_TOKEN
IMAGE_QUALITY_INTERNAL_TOKEN=$(sed -n 's/^IMAGE_QUALITY_INTERNAL_TOKEN=//p' "$project/.env" | tail -1 | tr -d '\r')
[[ -n "$IMAGE_QUALITY_INTERNAL_TOKEN" ]] || { echo 'Missing IMAGE_QUALITY_INTERNAL_TOKEN in project .env'; exit 1; }
export IMAGE_QUALITY_MAX_IMAGE_SIZE=8388608
cd "$project/Python/change-detection"
echo 'Starting image quality worker at http://localhost:8000 (CPU). Stop with Ctrl+C.'
exec "$python" -m uvicorn quality_service:app --host localhost --port 8000 --workers 1
