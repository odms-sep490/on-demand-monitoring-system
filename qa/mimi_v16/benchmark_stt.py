"""
MiMi AI V16 — Real faster-whisper STT Benchmark (Baseline vs Contextual Hotwords + Domain Repair)

Runs REAL faster-whisper CPU INT8 inference on held-out 16kHz mono WAV samples from
`dataset/manifest.jsonl` (clean + noisy augmented) and computes:
  - Word Error Rate (WER)
  - Character Error Rate (CER)
  - Domain Keyword Recall
  - Mean Voice STT Latency (ms)
"""
from __future__ import annotations

import json
import re
import sys
import time
import unicodedata
from pathlib import Path
from typing import Any

import numpy as np

VOICE_ORDER_DIR = Path(__file__).resolve().parents[2] / 'Python' / 'voice-order'
sys.path.insert(0, str(VOICE_ORDER_DIR))

from augment_audio import load_wav_mono_16k
from voice_stt_engine import (
    PersistentFasterWhisperEngine,
    build_contextual_hotwords,
    repair_vietnamese_domain_transcript,
)

DATASET_DIR = Path(__file__).resolve().parent / 'dataset'
MANIFEST_PATH = DATASET_DIR / 'manifest.jsonl'
REPORT_PATH = Path(__file__).resolve().parent / 'stt_benchmark_report.json'

DOMAIN_KEYWORDS = [
    'mục đích bay',
    'mục đích chuyến bay',
    'giám sát công trình',
    'kiểm tra nhà xưởng',
    'giám sát khu vực',
    'giám sát rừng',
    'nông nghiệp',
    'khảo sát',
    'mô tả',
    'cái thứ hai',
    'quay lại',
    'tiếp tục',
    'xác nhận',
    'công trình',
]


def normalize_vi(text: str) -> str:
    text = text.lower().strip()
    text = re.sub(r'[^\w\s]', ' ', text)
    return re.sub(r'\s+', ' ', text).strip()


def strip_accents(text: str) -> str:
    nfkd = unicodedata.normalize('NFD', text.lower())
    no_acc = ''.join(ch for ch in nfkd if unicodedata.category(ch) != 'Mn').replace('đ', 'd')
    return re.sub(r'\s+', ' ', re.sub(r'[^a-z0-9\s]', ' ', no_acc)).strip()


def edit_distance(a: list[str], b: list[str]) -> int:
    m, n = len(a), len(b)
    dp = list(range(n + 1))
    for i in range(1, m + 1):
        prev = dp[0]
        dp[0] = i
        for j in range(1, n + 1):
            cur = dp[j]
            cost = 0 if a[i - 1] == b[j - 1] else 1
            dp[j] = min(dp[j] + 1, dp[j - 1] + 1, prev + cost)
            prev = cur
    return dp[n]


def compute_wer(ref: str, hyp: str) -> float:
    r = normalize_vi(ref).split()
    h = normalize_vi(hyp).split()
    if not r:
        return 0.0
    return edit_distance(r, h) / len(r)


def compute_cer(ref: str, hyp: str) -> float:
    r = list(normalize_vi(ref).replace(' ', ''))
    h = list(normalize_vi(hyp).replace(' ', ''))
    if not r:
        return 0.0
    return edit_distance(r, h) / len(r)


def keyword_recall(ref: str, hyp: str) -> tuple[int, int]:
    ref_n = strip_accents(ref)
    hyp_n = strip_accents(hyp)
    expected = [kw for kw in DOMAIN_KEYWORDS if strip_accents(kw) in ref_n]
    hits = sum(1 for kw in expected if strip_accents(kw) in hyp_n)
    return hits, len(expected)


def main(max_samples: int = 24) -> None:
    rows = [json.loads(line) for line in MANIFEST_PATH.read_text(encoding='utf-8').splitlines() if line.strip()]
    # Pick held-out test samples (clean + noisy mix) including the critical bug utterances
    test_clean = [r for r in rows if r['split'] == 'test' and r['noise_condition'] == 'clean']
    test_noisy = [r for r in rows if r['split'] == 'test' and r['noise_condition'] in ('background_noise', 'fan_noise', 'room_reverb')]
    sample_rows = (test_clean[: max_samples // 2] + test_noisy[: max_samples // 2])[:max_samples]

    engine = PersistentFasterWhisperEngine()
    model = engine._ensure_loaded()

    base_wers, base_cers, base_lat = [], [], []
    v16_wers, v16_cers, v16_lat = [], [], []
    base_kw_hits = base_kw_total = 0
    v16_kw_hits = v16_kw_total = 0
    examples: list[dict[str, Any]] = []

    for r in sample_rows:
        wav_path = DATASET_DIR / r['audio_path']
        audio = load_wav_mono_16k(wav_path)
        ref = r['transcript']
        ctx_hint = {
            'activeField': r['active_field'],
            'step': r['current_step'],
        }

        # 1. Baseline: plain faster-whisper (no hotwords, no initial_prompt, no domain repair)
        t0 = time.perf_counter()
        segs_b, _ = model.transcribe(audio, language='vi', beam_size=1, vad_filter=False, condition_on_previous_text=False)
        hyp_base = ' '.join(s.text.strip() for s in segs_b if s.text and s.text.strip()).strip()
        lat_base = (time.perf_counter() - t0) * 1000.0

        # 2. MiMi V16: Silero VAD + contextual hotwords + domain repair
        t1 = time.perf_counter()
        hotwords_str = build_contextual_hotwords(ctx_hint)
        segs_v, _ = model.transcribe(
            audio,
            language='vi',
            beam_size=3,
            vad_filter=True,
            vad_parameters={'min_silence_duration_ms': 450},
            initial_prompt=hotwords_str,
            hotwords=hotwords_str,
            condition_on_previous_text=False,
        )
        hyp_v16_raw = ' '.join(s.text.strip() for s in segs_v if s.text and s.text.strip()).strip()
        hyp_v16 = repair_vietnamese_domain_transcript(hyp_v16_raw, ctx_hint)
        lat_v16 = (time.perf_counter() - t1) * 1000.0

        base_wers.append(compute_wer(ref, hyp_base))
        base_cers.append(compute_cer(ref, hyp_base))
        base_lat.append(lat_base)
        bh, bt = keyword_recall(ref, hyp_base)
        base_kw_hits += bh
        base_kw_total += bt

        v16_wers.append(compute_wer(ref, hyp_v16))
        v16_cers.append(compute_cer(ref, hyp_v16))
        v16_lat.append(lat_v16)
        vh, vt = keyword_recall(ref, hyp_v16)
        v16_kw_hits += vh
        v16_kw_total += vt

        if len(examples) < 8:
            examples.append(
                {
                    'audio': r['audio_path'],
                    'condition': r['noise_condition'],
                    'ref': ref,
                    'baseline_hyp': hyp_base,
                    'v16_hyp': hyp_v16,
                }
            )

    report = {
        'model': engine.model_id,
        'computeType': engine.compute_type,
        'samplesEvaluated': len(sample_rows),
        'baseline': {
            'wer': round(float(np.mean(base_wers)) * 100, 2),
            'cer': round(float(np.mean(base_cers)) * 100, 2),
            'domainKeywordRecall': round((base_kw_hits / max(1, base_kw_total)) * 100, 2),
            'avgLatencyMs': round(float(np.mean(base_lat)), 1),
        },
        'mimiV16ContextualHotwords': {
            'wer': round(float(np.mean(v16_wers)) * 100, 2),
            'cer': round(float(np.mean(v16_cers)) * 100, 2),
            'domainKeywordRecall': round((v16_kw_hits / max(1, v16_kw_total)) * 100, 2),
            'avgLatencyMs': round(float(np.mean(v16_lat)), 1),
        },
        'examples': examples,
    }
    REPORT_PATH.write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    print(json.dumps(report, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
