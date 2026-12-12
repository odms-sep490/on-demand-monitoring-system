#!/usr/bin/env bash
set -euo pipefail
project="${1:?Project path required}"
python="$project/.ai-runtime/image-quality/venv/bin/python"
if [[ ! -x "$python" ]]; then
  python="$project/.ai-runtime/change-ai/venv/bin/python"
fi
cd "$project/Python/change-detection"
export IMAGE_QUALITY_INTERNAL_TOKEN
IMAGE_QUALITY_INTERNAL_TOKEN=$(sed -n 's/^IMAGE_QUALITY_INTERNAL_TOKEN=//p' "$project/.env" | tail -1 | tr -d '\r')
: "${IMAGE_QUALITY_INTERNAL_TOKEN:?Missing IMAGE_QUALITY_INTERNAL_TOKEN in .env}"
export IMAGE_QUALITY_MAX_IMAGE_SIZE
IMAGE_QUALITY_MAX_IMAGE_SIZE=$(sed -n 's/^IMAGE_QUALITY_MAX_IMAGE_SIZE=//p' "$project/.env" | tail -1 | tr -d '\r')
export IMAGE_QUALITY_MAX_IMAGE_SIZE="${IMAGE_QUALITY_MAX_IMAGE_SIZE:-8388608}"
exec "$python" -m uvicorn quality_service:app --host 127.0.0.1 --port 8000
