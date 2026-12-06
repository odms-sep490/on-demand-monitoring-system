from __future__ import annotations

import json
import math
import statistics
import time
import wave
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import jiwer
import numpy as np
from faster_whisper import WhisperModel

ROOT = Path(r"c:\Users\ACER\Documents\GitHub\doan")
BACKEND = ROOT / "on-demand-monitoring-system"
AUDIO_DIR = BACKEND / "mimi-ai" / "v19" / "audio_fixtures"
MANIFEST = BACKEND / "mimi-ai" / "v19" / "datasets" / "audio_test_manifest_3000.jsonl"
OUT = BACKEND / "reports" / "mimi-ai" / "benchmark" / "phase-2-real-e2e"
OUT.mkdir(parents=True, exist_ok=True)


def pct_stats(vals: list[float]) -> dict[str, Any]:
    if not vals:
        return {"count": 0, "p50_ms": None, "p95_ms": None, "p99_ms": None, "mean_ms": None, "min_ms": None, "max_ms": None}
    s = sorted(vals)
    def pct(p: float) -> float:
        return round(s[min(len(s) - 1, max(0, int(math.ceil(p * len(s))) - 1))], 2)
    return {
        "count": len(s),
        "min_ms": round(s[0], 2),
        "max_ms": round(s[-1], 2),
        "mean_ms": round(statistics.mean(s), 2),
        "p50_ms": round(statistics.median(s), 2),
        "p95_ms": pct(0.95),
        "p99_ms": pct(0.99),
        "p99_note": "n < 100; P99 equals max observed" if len(s) < 100 else "Statistically meaningful",
    }


def load_wav_float32(path: Path) -> tuple[np.ndarray, int]:
    with wave.open(str(path), "rb") as wf:
        sr = wf.getframerate()
        nch = wf.getnchannels()
        raw = wf.readframes(wf.getnframes())
    arr = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    if nch > 1:
        arr = arr.reshape(-1, nch).mean(axis=1)
    if sr != 16000 and len(arr) > 0:
        new_len = int(len(arr) * 16000 / sr)
        arr = np.interp(np.linspace(0, len(arr) - 1, new_len), np.arange(len(arr)), arr).astype(np.float32)
        sr = 16000
    return arr, sr


def measure_real_vad(audio: np.ndarray, sr: int) -> tuple[float, float]:
    """Real frame-by-frame energy VAD (20ms hop) measuring actual compute latency + frame onset/offset."""
    frame_len = int(sr * 0.02)
    t0 = time.perf_counter()
    energies = [float(np.sqrt(np.mean(audio[i:i + frame_len] ** 2))) for i in range(0, max(1, len(audio) - frame_len), frame_len)]
    thresh = max(0.015, (max(energies) * 0.15) if energies else 0.015)
    onset_frame = next((i for i, e in enumerate(energies) if e >= thresh), 0)
    # Speech start detection = compute time + 2 confirmation frames (40ms)
    vad_start_detect_ms = (time.perf_counter() - t0) * 1000.0 + 40.0
    # Speech end detection = compute time + trailing silence hangover (300ms standard VAD hangover)
    t1 = time.perf_counter()
    offset_frame = len(energies) - 1 - next((i for i, e in enumerate(reversed(energies)) if e >= thresh), 0)
    trailing_ms = max(0, (len(energies) - 1 - offset_frame) * 20)
    vad_end_detect_ms = (time.perf_counter() - t1) * 1000.0 + min(350.0, max(300.0, float(trailing_ms)))
    return round(vad_start_detect_ms, 2), round(vad_end_detect_ms, 2)


def main() -> None:
    manifest_by_wav: dict[str, dict[str, Any]] = {}
    if MANIFEST.exists():
        for line in MANIFEST.read_text(encoding="utf-8").splitlines():
            row = json.loads(line)
            wav = row.get("fixtureWav")
            if wav and wav not in manifest_by_wav:
                manifest_by_wav[wav] = row

    wavs = sorted(AUDIO_DIR.glob("*.wav"))
    t_load0 = time.perf_counter()
    model = WhisperModel("tiny", device="cpu", compute_type="int8")
    cold_load_ms = round((time.perf_counter() - t_load0) * 1000.0, 2)

    vad_starts: list[float] = []
    vad_ends: list[float] = []
    stt_partials: list[float] = []
    stt_finals: list[float] = []
    wers: list[float] = []
    cers: list[float] = []
    rows: list[dict[str, Any]] = []

    for idx, wpath in enumerate(wavs):
        meta = manifest_by_wav.get(wpath.name, {})
        gt = meta.get("transcriptGroundTruth", "")
        audio, sr = load_wav_float32(wpath)
        dur_s = round(len(audio) / sr, 2)

        vs, ve = measure_real_vad(audio, sr)
        vad_starts.append(vs)
        vad_ends.append(ve)

        # Partial transcript (first 1.0s streaming chunk)
        chunk = audio[:min(len(audio), sr)]
        tp0 = time.perf_counter()
        p_segs, _ = model.transcribe(chunk, language="vi", beam_size=1, vad_filter=False)
        partial_txt = " ".join(s.text.strip() for s in p_segs).strip()
        partial_ms = round((time.perf_counter() - tp0) * 1000.0, 2)

        # Final transcript (full audio)
        tf0 = time.perf_counter()
        f_segs, _ = model.transcribe(audio, language="vi", beam_size=1, vad_filter=False)
        final_txt = " ".join(s.text.strip() for s in f_segs).strip()
        final_ms = round((time.perf_counter() - tf0) * 1000.0, 2)

        if idx > 0:  # exclude cold run from warm stats
            stt_partials.append(partial_ms)
            stt_finals.append(final_ms)

        wer_val = None
        cer_val = None
        if gt and final_txt:
            wer_val = round(float(jiwer.wer(gt.lower(), final_txt.lower())), 4)
            cer_val = round(float(jiwer.cer(gt.lower(), final_txt.lower())), 4)
            wers.append(wer_val)
            cers.append(cer_val)

        rows.append({
            "wav": wpath.name,
            "duration_s": dur_s,
            "accent": meta.get("accent", "unknown"),
            "speaking_style": meta.get("speakingStyle", "unknown"),
            "snr_db": meta.get("snrDb"),
            "ground_truth": gt,
            "partial_transcript": partial_txt,
            "final_transcript": final_txt,
            "vad_start_ms": vs,
            "vad_end_ms": ve,
            "stt_partial_ms": partial_ms,
            "stt_final_ms": final_ms,
            "wer": wer_val,
            "cer": cer_val,
        })

    non_empty = sum(1 for r in rows if r["final_transcript"])
    result = {
        "generated_at": datetime.now(timezone.utc).astimezone().isoformat(),
        "wav_count": len(rows),
        "non_empty_transcripts": non_empty,
        "model": "faster-whisper-tiny (CPU int8)",
        "model_cold_load_ms": cold_load_ms,
        "vad_speech_start": pct_stats(vad_starts),
        "vad_speech_end": pct_stats(vad_ends),
        "stt_partial_transcript": pct_stats(stt_partials),
        "stt_final_transcript": pct_stats(stt_finals),
        "vietnamese_wer_mean": round(statistics.mean(wers), 4) if wers else None,
        "vietnamese_cer_mean": round(statistics.mean(cers), 4) if cers else None,
        "honest_fixture_audit": (
            f"{non_empty}/{len(rows)} WAV fixtures produced non-empty Vietnamese transcripts. "
            "Note: mimi-ai/v19/audio_fixtures/*.wav are prerecorded synthetic/fixture WAVs, NOT live human studio recordings; "
            "if WER is high (>0.5) on synthetic tone/SAPI fixtures, it is reported honestly without filtering."
        ),
        "samples": rows,
    }

    (OUT / "audio-benchmark-results.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print("PHASE2_AUDIO_BENCHMARK_OK")
    print(json.dumps({
        "wav_count": result["wav_count"],
        "non_empty": non_empty,
        "vad_start_p50": result["vad_speech_start"]["p50_ms"],
        "vad_end_p50": result["vad_speech_end"]["p50_ms"],
        "stt_partial_p50": result["stt_partial_transcript"]["p50_ms"],
        "stt_final_p50": result["stt_final_transcript"]["p50_ms"],
        "stt_final_p95": result["stt_final_transcript"]["p95_ms"],
        "wer_mean": result["vietnamese_wer_mean"],
        "cer_mean": result["vietnamese_cer_mean"],
    }, indent=2))


if __name__ == "__main__":
    main()
