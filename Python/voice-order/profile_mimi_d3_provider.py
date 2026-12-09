"""Compare the real MiMi voice on CPU and CUDA in separate Python processes."""

import argparse
from collections import Counter
from dataclasses import replace
import json
import os
from pathlib import Path
import tempfile
import time
from unittest.mock import patch

import onnxruntime as ort

from mimi.config import ROOT, Settings
from mimi.tts import verify_d3


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--provider", choices=("cpu", "cuda"), required=True)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--reference", type=Path, required=True)
    parser.add_argument("--input", type=Path, required=True, help="UTF-8 text, one phrase per line")
    parser.add_argument("--threads", type=int, default=4)
    parser.add_argument("--profile", action="store_true")
    args = parser.parse_args()
    if args.provider == "cuda":
        ort.preload_dlls(directory="")
        if "CUDAExecutionProvider" not in ort.get_available_providers():
            raise RuntimeError("CUDAExecutionProvider is unavailable")
    settings = replace(Settings(), model_dir=args.model, reference=args.reference)
    verify_d3(settings)
    os.environ.setdefault("HF_HUB_OFFLINE", "1")
    os.environ.setdefault("HF_HOME", str(ROOT / ".cache" / "huggingface"))
    sessions = []
    create_session = ort.InferenceSession
    providers = ["CPUExecutionProvider"]
    if args.provider == "cuda":
        providers.insert(0, ("CUDAExecutionProvider", {"cudnn_conv_algo_search": "HEURISTIC"}))

    with tempfile.TemporaryDirectory(prefix="mimi-d3-ort-") as profile_dir:
        def tracked_session(model, sess_options=None, providers=None, provider_options=None, **kwargs):
            options = sess_options or ort.SessionOptions()
            if args.profile:
                options.enable_profiling = True
                options.profile_file_prefix = str(Path(profile_dir) / f"session-{len(sessions)}")
            session = create_session(model, options, selected_providers, **kwargs)
            active = session.get_providers()
            if args.provider == "cuda" and "CUDAExecutionProvider" not in active:
                raise RuntimeError(f"CUDA initialization fell back to {active} for {Path(model).name}")
            sessions.append((str(model), session))
            return session

        selected_providers = providers
        with patch.object(ort, "InferenceSession", tracked_session):
            from vieneu import Vieneu

            tts = Vieneu(backbone_repo=str(args.model), backend="onnx",
                         onnx_dir=str(args.model / "onnx_update"), device="cpu",
                         dtype="float32", precision="fp32", threads=args.threads)
            reference = str(args.reference)
            conditioning_start = time.perf_counter()
            tts.encode_reference(reference)
            print(json.dumps({"reference_conditioning_ms":
                              (time.perf_counter() - conditioning_start) * 1000}), flush=True)
            for _ in tts.infer_stream("Dạ vâng ạ.", ref_audio=reference, denoise=True):
                pass
            for index, text in enumerate(args.input.read_text(encoding="utf-8-sig").splitlines(), 1):
                if not text.strip():
                    continue
                start = time.perf_counter()
                first = None
                samples = 0
                for audio in tts.infer_stream(text, ref_audio=reference, denoise=True):
                    if first is None:
                        first = time.perf_counter() - start
                    samples += len(audio)
                elapsed = time.perf_counter() - start
                audio_seconds = samples / 48000
                if not audio_seconds:
                    raise RuntimeError(f"No audio produced for phrase {index}")
                print(json.dumps({"phrase": index, "first_pcm_ms": first * 1000,
                                  "synthesis_ms": elapsed * 1000, "audio_seconds": audio_seconds,
                                  "rtf": elapsed / audio_seconds}), flush=True)
            for model, session in sessions:
                placement = Counter()
                operator_ms = Counter()
                if args.profile:
                    events = json.loads(Path(session.end_profiling()).read_text(encoding="utf-8"))
                    for event in events:
                        provider = event.get("args", {}).get("provider")
                        if provider:
                            placement[provider] += 1
                            operator_ms[provider] += event.get("dur", 0) / 1000
                print(json.dumps({"model": Path(model).name, "providers": session.get_providers(),
                                  "operator_executions": placement,
                                  "operator_total_ms": operator_ms}), flush=True)


if __name__ == "__main__":
    main()
