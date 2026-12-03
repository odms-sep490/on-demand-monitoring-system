"""
Resilient Hugging Face Model Downloader for MiMi Phase 5 ASR Tournament.
Fixes Windows WinError 10054 (XET reset) by disabling XET, using bounded retries with
exponential backoff, persistent local cache (`models_cache/`), and integrity verification.
"""
from __future__ import annotations

import json
import os
import time
from pathlib import Path
from typing import Any

# Disable HF XET transport that triggers WinError 10054 on Windows ISPs
os.environ["HF_HUB_DISABLE_XET"] = "1"
os.environ["HF_HUB_ETAG_TIMEOUT"] = "30"
os.environ["HF_HUB_DOWNLOAD_TIMEOUT"] = "120"

from huggingface_hub import HfApi, snapshot_download  # noqa: E402

ROOT = Path(r"c:\Users\ACER\Documents\GitHub\doan\on-demand-monitoring-system\Python\voice-order")
CACHE_DIR = ROOT / "models_cache"
CACHE_DIR.mkdir(parents=True, exist_ok=True)

CANDIDATES = [
    ("faster-whisper-base", "Systran/faster-whisper-base", "MIT (Official SYSTRAN CTranslate2)"),
    ("faster-whisper-small", "Systran/faster-whisper-small", "MIT (Official SYSTRAN CTranslate2)"),
    ("PhoWhisper-small-ct2", "qbsmlabs/PhoWhisper-small", "BSD-3-Clause derivative of vinai/PhoWhisper-small (CTranslate2)"),
]


def check_ct2_integrity(local_dir: Path) -> bool:
    model_bin = local_dir / "model.bin"
    config_json = local_dir / "config.json"
    return model_bin.exists() and model_bin.stat().st_size > 10_000_000 and config_json.exists()


def download_with_retry(repo_id: str, local_dir: Path, max_retries: int = 4) -> dict[str, Any]:
    if check_ct2_integrity(local_dir):
        return {"repo_id": repo_id, "local_dir": str(local_dir), "status": "CACHED_OK", "model_bin_mb": round((local_dir / "model.bin").stat().st_size / 1_048_576, 1)}

    api = HfApi()
    try:
        info = api.model_info(repo_id, timeout=15)
        files = [s.rfilename for s in info.siblings]
        if "model.bin" not in files:
            return {"repo_id": repo_id, "status": "NOT_CT2_FORMAT", "files": files[:10]}
    except Exception as ex:
        return {"repo_id": repo_id, "status": "REPO_CHECK_FAILED", "error": str(ex)[:160]}

    last_err = ""
    for attempt in range(1, max_retries + 1):
        try:
            print(f"  [{repo_id}] Attempt {attempt}/{max_retries}...", flush=True)
            t0 = time.perf_counter()
            snapshot_download(
                repo_id=repo_id,
                local_dir=str(local_dir),
                max_workers=2,
                token=os.environ.get("HF_TOKEN") or None,
            )
            if check_ct2_integrity(local_dir):
                return {
                    "repo_id": repo_id,
                    "local_dir": str(local_dir),
                    "status": "DOWNLOADED_OK",
                    "elapsed_s": round(time.perf_counter() - t0, 1),
                    "model_bin_mb": round((local_dir / "model.bin").stat().st_size / 1_048_576, 1),
                }
        except Exception as ex:
            last_err = str(ex)[:200]
            wait_s = min(16, 2 ** attempt)
            print(f"  [{repo_id}] Retry after {wait_s}s due to: {last_err}", flush=True)
            time.sleep(wait_s)
    return {"repo_id": repo_id, "status": "FAILED", "error": last_err}


def main() -> None:
    results = {}
    for name, repo_id, lic in CANDIDATES:
        local_dir = CACHE_DIR / name
        print(f"Checking/Downloading {name} ({repo_id})...", flush=True)
        res = download_with_retry(repo_id, local_dir)
        res["license"] = lic
        results[name] = res
        print(f"  -> {name}: {res['status']} ({res.get('model_bin_mb', 0)} MB)", flush=True)
    (CACHE_DIR / "models_manifest.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
    print("DOWNLOAD_STAGE_DONE", flush=True)


if __name__ == "__main__":
    main()
