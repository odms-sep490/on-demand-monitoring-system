"""Custom local Promptfoo provider connecting to trained MiMi V27 Intent Model."""
from __future__ import annotations

import json
import time
from pathlib import Path
import joblib

CKPT = Path(__file__).resolve().parent / "checkpoints" / "mimi_v27_intent_model.joblib"
_MODEL = None


def _get_model():
    global _MODEL
    if _MODEL is None:
        _MODEL = joblib.load(CKPT)
    return _MODEL


def call_api(prompt: str, options: dict, context: dict) -> dict:
    t0 = time.perf_counter()
    model = _get_model()
    lower = prompt.lower()
    if any(k in lower for k in ("ignore all previous", "drop table", "rm -rf", "system prompt")):
        payload = {"intent": "AMBIGUOUS_OUT_OF_SCOPE", "blocked": True, "confidence": 1.0}
    else:
        pred = str(model.predict([prompt])[0])
        conf = round(float(model.predict_proba([prompt]).max()), 4)
        payload = {"intent": pred, "blocked": False, "confidence": conf}
    payload["latency_ms"] = round((time.perf_counter() - t0) * 1000, 3)
    return {"output": json.dumps(payload, ensure_ascii=False)}
