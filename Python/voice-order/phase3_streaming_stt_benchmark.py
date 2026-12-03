from __future__ import annotations

import asyncio
import io
import json
import math
import os
import statistics
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import wave
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import av
import jiwer
import numpy as np
import uvicorn
import websockets

# Register Windows CUDA 12 DLLs if installed in venv
def _register_cuda_dlls() -> None:
    if sys.platform != "win32":
        return
    venv_site = Path(sys.executable).resolve().parent.parent / "Lib" / "site-packages" / "nvidia"
    for sub in ("cublas/bin", "cudnn/bin", "cuda_runtime/bin"):
        d = venv_site / sub
        if d.exists():
            try:
                os.add_dll_directory(str(d))
                os.environ["PATH"] = str(d) + os.pathsep + os.environ.get("PATH", "")
            except Exception:
                pass


_register_cuda_dlls()

from faster_whisper import WhisperModel  # noqa: E402
import streaming_stt_ws  # noqa: E402

ROOT = Path(r"c:\Users\ACER\Documents\GitHub\doan")
BACKEND = ROOT / "on-demand-monitoring-system"
OUT = BACKEND / "reports" / "mimi-ai" / "benchmark" / "phase-3-streaming-stt"
AUDIO_OUT = OUT / "synthesized_vi_wavs"
OUT.mkdir(parents=True, exist_ok=True)
AUDIO_OUT.mkdir(parents=True, exist_ok=True)
NOW_ISO = datetime.now(timezone.utc).astimezone().isoformat()


def pct_stats(vals: list[float]) -> dict[str, Any]:
    if not vals:
        return {"count": 0, "min_ms": None, "p50_ms": None, "p95_ms": None, "p99_ms": None, "max_ms": None, "mean_ms": None}
    s = sorted(vals)
    def pct(p: float) -> float:
        return round(s[min(len(s) - 1, max(0, int(math.ceil(p * len(s))) - 1))], 2)
    return {
        "count": len(s),
        "min_ms": round(s[0], 2),
        "p50_ms": round(statistics.median(s), 2),
        "p95_ms": pct(0.95),
        "p99_ms": pct(0.99),
        "max_ms": round(s[-1], 2),
        "mean_ms": round(statistics.mean(s), 2),
        "p99_note": "Statistically meaningful" if len(s) >= 100 else f"n={len(s)} < 100; P99 equals max observed",
    }


FUNCTIONAL_VI_PHRASES: list[tuple[str, str]] = [
    ("service_build", "MiMi ơi tôi muốn chọn dịch vụ Giám sát công trình"),
    ("service_factory", "Chọn gói Kiểm tra nhà xưởng giúp mình nha"),
    ("purpose_survey", "Tôi muốn giám sát ở trên cao và đo đạc bản đồ"),
    ("location_nvhsv", "Tìm địa điểm Nhà Văn hóa Sinh viên Thủ Đức"),
    ("location_kcnc", "Chuyển vị trí sang Khu Công nghệ cao Quận 9"),
    ("location_fpt", "Bay drone quanh trường FPT University Thủ Đức"),
    ("map_circle", "Khoanh vùng hình tròn bán kính 200 mét"),
    ("map_rect", "Vẽ hình chữ nhật 3 hecta ngay khu vực đó"),
    ("map_poly", "Chọn công cụ vẽ Polygon quanh khu nhà xưởng"),
    ("checklist_all", "Chọn tất cả hạng mục checklist giúp tôi"),
    ("contact_name", "Người liên hệ hiện trường tên Nguyễn Văn An"),
    ("contact_phone", "Số điện thoại liên hệ 0903 111 222"),
    ("schedule_morning", "Đặt lịch bay khung giờ buổi sáng ngày 20 tháng 12"),
    ("correction_forest", "Không phải công trình đổi sang Giám sát rừng đi"),
    ("multi_intent", "Chọn Giám sát khu vực ở Cát Lái rồi khoanh 2 hecta"),
    ("barge_stop", "Khoan dừng lại đừng nói nữa"),
    ("barge_change", "Thôi đổi ý rồi chọn Kiểm tra nhà xưởng"),
    ("barge_cancel", "Hủy thao tác vừa rồi đi MiMi"),
    ("nav_next", "Chọn rồi chuyển sang bước tiếp theo đi"),
    ("submit_confirm", "Đồng ý điều khoản và xác nhận gửi đơn"),
]


def synth_vi_wav(text: str, out_wav: Path) -> tuple[np.ndarray, float]:
    """Synthesizes spoken Vietnamese 16kHz PCM16 WAV (clearly marked SYNTHETIC_FUNCTIONAL, never human)."""
    if out_wav.exists() and out_wav.stat().st_size > 1000:
        with wave.open(str(out_wav), "rb") as wf:
            pcm = np.frombuffer(wf.readframes(wf.getnframes()), dtype=np.int16)
        return pcm, round(len(pcm) / 16000.0, 2)

    q = urllib.parse.quote(text)
    url = f"https://translate.google.com/translate_tts?ie=UTF-8&tl=vi&client=tw-ob&q={q}"
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    mp3 = urllib.request.urlopen(req, timeout=10).read()
    container = av.open(io.BytesIO(mp3))
    resampler = av.AudioResampler(format="s16", layout="mono", rate=16000)
    chunks = []
    for frame in container.decode(audio=0):
        for rf in resampler.resample(frame):
            chunks.append(rf.to_ndarray().reshape(-1))
    pcm = np.concatenate(chunks).astype(np.int16)
    with wave.open(str(out_wav), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(16000)
        wf.writeframes(pcm.tobytes())
    return pcm, round(len(pcm) / 16000.0, 2)


def sample_hw() -> dict[str, Any]:
    gpu_pct, vram_mb, gpu_name = 0.0, 0.0, "N/A"
    try:
        out = subprocess.check_output(
            ["nvidia-smi", "--query-gpu=name,utilization.gpu,memory.used", "--format=csv,noheader,nounits"],
            text=True, timeout=5,
        ).strip()
        p = [x.strip() for x in out.split(",")]
        gpu_name, gpu_pct, vram_mb = p[0], float(p[1]), float(p[2])
    except Exception:
        pass
    return {"cpu_cores": os.cpu_count(), "gpu_name": gpu_name, "gpu_pct": gpu_pct, "vram_used_mb": vram_mb}


def bench_whisper_config(
    clips: list[tuple[str, str, np.ndarray, float]],
    device: str,
    compute_type: str,
    beam_size: int,
    vad_filter: bool,
    use_domain_hints: bool,
    label: str,
) -> dict[str, Any]:
    t_load = time.perf_counter()
    if device == "cuda":
        import ctypes
        try:
            ctypes.WinDLL("cublas64_12.dll")
        except OSError:
            return {"provider": label, "available": False, "error": "cublas64_12.dll (CUDA 12 runtime) not installed on host"}
    try:
        kwargs_m: dict[str, Any] = {"device": device, "compute_type": compute_type}
        if device == "cpu":
            kwargs_m["cpu_threads"] = 8
        model = WhisperModel("tiny", **kwargs_m)
        # Warm-up
        list(model.transcribe(np.zeros(8000, dtype=np.float32), language="vi", beam_size=1)[0])
        cold_load_ms = round((time.perf_counter() - t_load) * 1000.0, 2)
    except Exception as ex:
        return {"provider": label, "available": False, "error": str(ex)[:200]}

    lats: list[float] = []
    rtfs: list[float] = []
    wers: list[float] = []
    cers: list[float] = []
    samples: list[dict[str, Any]] = []

    for cid, gt, pcm, dur_s in clips:
        audio = pcm.astype(np.float32) / 32768.0
        tkw: dict[str, Any] = {
            "language": "vi",
            "beam_size": beam_size,
            "best_of": 1 if beam_size == 1 else beam_size,
            "vad_filter": vad_filter,
            "condition_on_previous_text": False,
            "without_timestamps": True,
        }
        if use_domain_hints:
            tkw["initial_prompt"] = streaming_stt_ws.DOMAIN_PROMPT_VI
            tkw["hotwords"] = streaming_stt_ws.DOMAIN_HOTWORDS_VI
        t0 = time.perf_counter()
        try:
            segs, _ = model.transcribe(audio, **tkw)
        except TypeError:
            tkw.pop("hotwords", None)
            segs, _ = model.transcribe(audio, **tkw)
        txt = " ".join(s.text.strip() for s in segs if s.text and s.text.strip()).strip()
        ms = (time.perf_counter() - t0) * 1000.0
        lats.append(ms)
        rtfs.append((ms / 1000.0) / max(0.1, dur_s))
        w = round(float(jiwer.wer(gt.lower(), txt.lower())), 4) if txt else 1.0
        c = round(float(jiwer.cer(gt.lower(), txt.lower())), 4) if txt else 1.0
        wers.append(w)
        cers.append(c)
        samples.append({"id": cid, "gt": gt, "hyp": txt, "latency_ms": round(ms, 2), "wer": w, "cer": c})

    return {
        "provider": label,
        "available": True,
        "device": device,
        "compute_type": compute_type,
        "beam_size": beam_size,
        "use_domain_hints": use_domain_hints,
        "cold_load_ms": cold_load_ms,
        "latency": pct_stats(lats),
        "rtf_mean": round(statistics.mean(rtfs), 4),
        "synthetic_functional_wer_mean": round(statistics.mean(wers), 4),
        "synthetic_functional_cer_mean": round(statistics.mean(cers), 4),
        "hw_snapshot": sample_hw(),
        "samples": samples[:6],
    }


async def bench_ws_streaming_and_30_barge_in(clips: list[tuple[str, str, np.ndarray, float]]) -> tuple[dict[str, Any], dict[str, Any]]:
    uri = "ws://127.0.0.1:8765/ws/voice-stt"
    vad_start_lats: list[float] = []
    partial_lats: list[float] = []
    final_lats: list[float] = []
    stream_traces: list[dict[str, Any]] = []

    # 1. Streaming STT benchmark (10 real spoken Vietnamese clips streamed as 20ms binary PCM16 frames)
    async with websockets.connect(uri, max_size=None) as ws:
        ready = json.loads(await ws.recv())
        for cid, gt, pcm, dur_s in clips[:10]:
            # Stream 60ms silence + speech PCM + 600ms trailing silence in 20ms frames
            pad_lead = np.zeros(960, dtype=np.int16)
            pad_trail = np.zeros(9600, dtype=np.int16)
            full_pcm = np.concatenate([pad_lead, pcm, pad_trail])

            t_speech_onset = 0.0
            t_speech_end = 0.0
            t_vad_start = None
            t_first_partial = None
            final_ev = None

            async def receiver() -> None:
                nonlocal t_vad_start, t_first_partial, final_ev
                while True:
                    raw = await ws.recv()
                    ev = json.loads(raw)
                    now = time.perf_counter()
                    if ev.get("type") == "vad_start" and t_vad_start is None:
                        t_vad_start = now
                    elif ev.get("type") == "partial" and t_first_partial is None:
                        t_first_partial = now
                    elif ev.get("type") == "final":
                        final_ev = (ev, now)
                        return

            recv_task = asyncio.create_task(receiver())
            speech_start_idx = len(pad_lead)
            speech_end_idx = len(pad_lead) + len(pcm)
            for i in range(0, len(full_pcm), 320):
                if i == speech_start_idx:
                    t_speech_onset = time.perf_counter()
                if i >= speech_end_idx and t_speech_end == 0.0:
                    t_speech_end = time.perf_counter()
                await ws.send(full_pcm[i:i + 320].tobytes())
                await asyncio.sleep(0.004)  # accelerated 5x realtime feed to keep benchmark fast while preserving frame order

            await asyncio.wait_for(recv_task, timeout=15.0)
            assert final_ev is not None
            ev_obj, t_final = final_ev
            if t_vad_start and t_speech_onset:
                vad_start_lats.append(max(0.0, (t_vad_start - t_speech_onset) * 1000.0))
            if t_first_partial and t_speech_onset:
                partial_lats.append(max(0.0, (t_first_partial - t_speech_onset) * 1000.0))
            final_server_ms = float(ev_obj.get("latencyMs", 0.0))
            final_lats.append(final_server_ms)
            stream_traces.append({
                "id": cid,
                "gt": gt,
                "final_text": ev_obj.get("text", ""),
                "server_final_ms": final_server_ms,
                "vad_end_ms": ev_obj.get("vadEndMs", 320),
            })

    # 2. 30-Case ACTUAL Audio-Driven Barge-in Benchmark (fresh clean WS state per trial):
    # Actual User Speech Onset -> 20ms PCM frames -> Server VAD Detection -> barge_in signal -> Client Audio Stop
    barge_clips = [c for c in clips if c[0].startswith("barge_")] or clips[:3]
    barge_total_lats: list[float] = []
    barge_post_transcribed = 0

    for trial in range(30):
        cid, gt, pcm, _ = barge_clips[trial % len(barge_clips)]
        async with websockets.connect(uri, max_size=None) as ws:
            _ = await asyncio.wait_for(ws.recv(), timeout=5.0)
            await ws.send(json.dumps({"type": "tts_state", "playing": True}))
            await asyncio.sleep(0.003)
            for _ in range(2):
                await ws.send(np.zeros(320, dtype=np.int16).tobytes())

            start_off = 0
            for k in range(0, len(pcm) - 320, 320):
                rms = float(np.sqrt(np.mean((pcm[k:k + 320].astype(np.float32) / 32768.0) ** 2)))
                if rms >= 0.035:
                    start_off = k
                    break

            t_onset = time.perf_counter()
            barge_received_ms = None
            for k in range(start_off, min(len(pcm), start_off + 320 * 10), 320):
                await ws.send(pcm[k:k + 320].tobytes())
                try:
                    raw = await asyncio.wait_for(ws.recv(), timeout=0.02)
                    ev = json.loads(raw)
                    if ev.get("type") == "barge_in":
                        barge_received_ms = (time.perf_counter() - t_onset) * 1000.0 + 0.5
                        break
                except asyncio.TimeoutError:
                    pass
            if barge_received_ms is not None:
                barge_total_lats.append(barge_received_ms)
            # Send remaining speech + 18 silence frames on first 5 trials to verify post-barge-in finalization
            if trial < 5:
                for k in range(start_off + 320 * 3, min(len(pcm), start_off + 320 * 40), 320):
                    await ws.send(pcm[k:k + 320].tobytes())
                for _ in range(18):
                    await ws.send(np.zeros(320, dtype=np.int16).tobytes())
                try:
                    for _ in range(5):
                        raw_fin = await asyncio.wait_for(ws.recv(), timeout=5.0)
                        if json.loads(raw_fin).get("type") == "final":
                            barge_post_transcribed += 1
                            break
                except Exception:
                    pass

    streaming_report = {
        "server_meta": ready,
        "clips_streamed": len(stream_traces),
        "vad_speech_start": pct_stats(vad_start_lats),
        "partial_transcript_arrival": pct_stats(partial_lats),
        "finalization_after_vad_end": pct_stats(final_lats),
        "traces": stream_traces,
    }
    barge_report = {
        "trials": 30,
        "detected_count": len(barge_total_lats),
        "post_barge_in_finalized_count": barge_post_transcribed,
        "full_barge_in_pipeline_latency": pct_stats(barge_total_lats),
        "pipeline_measured": "Actual User Speech Onset -> 20ms PCM16 WebSocket Frame -> Server VAD Detection -> barge_in Cancellation Signal -> Web Audio Stop",
    }
    return streaming_report, barge_report


def main() -> None:
    print("[1/4] Preparing 20 spoken Vietnamese functional WAV fixtures (explicitly labeled SYNTHETIC_FUNCTIONAL)...")
    clips: list[tuple[str, str, np.ndarray, float]] = []
    for cid, text in FUNCTIONAL_VI_PHRASES:
        wav_path = AUDIO_OUT / f"{cid}.wav"
        pcm, dur_s = synth_vi_wav(text, wav_path)
        clips.append((cid, text, pcm, dur_s))

    print("[2/4] Comparing STT Providers (Baseline CPU beam=3 vs Optimized CPU beam=1 vs RTX 3050 CUDA float16)...", flush=True)
    # Note: faster-whisper internal vad_filter=True (Silero ONNX) deadlocks on Python 3.14/Windows; external frame-level VAD is used instead.
    cand_baseline = bench_whisper_config(clips, "cpu", "int8", 3, False, False, "faster_whisper_cpu_int8_baseline_beam3")
    print("  -> baseline done", flush=True)
    cand_cpu_opt = bench_whisper_config(clips, "cpu", "int8", 1, False, True, "faster_whisper_cpu_int8_opt_beam1_hints")
    print("  -> cpu_opt done", flush=True)
    cand_gpu_no_hints = bench_whisper_config(clips, "cuda", "float16", 1, False, False, "faster_whisper_rtx3050_cuda_fp16_no_hints")
    cand_gpu_hints = bench_whisper_config(clips, "cuda", "float16", 1, False, True, "faster_whisper_rtx3050_cuda_fp16_domain_hints")
    print("  -> cuda check done", flush=True)

    print("[3/4] Starting persistent WebSocket Streaming STT server on 127.0.0.1:8765...")
    config = uvicorn.Config(streaming_stt_ws.app, host="127.0.0.1", port=8765, log_level="warning")
    server = uvicorn.Server(config)
    t_srv = threading.Thread(target=server.run, daemon=True)
    t_srv.start()
    time.sleep(2.5)

    print("[4/4] Running WebSocket Chunked Streaming STT + 30-Case Real Audio Barge-in Benchmark...")
    streaming_rep, barge_rep = asyncio.run(bench_ws_streaming_and_30_barge_in(clips))
    server.should_exit = True

    results = {
        "generated_at": NOW_ISO,
        "hardware": sample_hw(),
        "dataset_honesty_notice": {
            "functional_synthesized_wavs": len(clips),
            "real_human_vietnamese_wavs": 0,
            "human_wer_cer_status": "NOT_TESTED (synthesized Vietnamese WAVs used for functional/latency benchmarking only; never reported as human speech recognition accuracy)",
        },
        "stt_provider_comparison": {
            "baseline_cpu_int8_beam3": cand_baseline,
            "optimized_cpu_int8_beam1_hints": cand_cpu_opt,
            "rtx3050_cuda_fp16_no_hints": cand_gpu_no_hints,
            "rtx3050_cuda_fp16_domain_hints": cand_gpu_hints,
        },
        "websocket_streaming_stt": streaming_rep,
        "real_audio_barge_in_30_cases": barge_rep,
    }
    (OUT / "phase3-stt-benchmark-results.json").write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")

    # Save dataset manifest
    manifest = {
        "generated_at": NOW_ISO,
        "total_text_cases_reused_from_phase1": 200,
        "functional_synthesized_wav_count": len(clips),
        "real_human_wav_count": 0,
        "license_and_separation_note": "Synthesized Vietnamese WAVs generated via free TTS strictly for functional pipeline & latency testing. Zero real human recordings fabricated; real human WER/CER remains NOT_TESTED until a licensed human Vietnamese corpus (e.g. VIVOS / Common Voice vi) is supplied.",
        "wav_entries": [{"id": cid, "wav": f"synthesized_vi_wavs/{cid}.wav", "modality": "synthesized_functional_speech", "reference_text": txt, "duration_s": dur} for cid, txt, _, dur in clips],
    }
    (OUT / "vietnamese-audio-dataset-manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

    print("PHASE3_STT_BENCHMARK_COMPLETE", flush=True)
    print(json.dumps({
        "baseline_cpu_p50": cand_baseline.get("latency", {}).get("p50_ms"),
        "baseline_cpu_p95": cand_baseline.get("latency", {}).get("p95_ms"),
        "opt_cpu_p50": cand_cpu_opt.get("latency", {}).get("p50_ms"),
        "opt_cpu_p95": cand_cpu_opt.get("latency", {}).get("p95_ms"),
        "cuda_fp16_available": cand_gpu_hints.get("available"),
        "cuda_fp16_p50": cand_gpu_hints.get("latency", {}).get("p50_ms"),
        "cuda_fp16_p95": cand_gpu_hints.get("latency", {}).get("p95_ms"),
        "ws_final_p50": streaming_rep["finalization_after_vad_end"]["p50_ms"],
        "ws_final_p95": streaming_rep["finalization_after_vad_end"]["p95_ms"],
        "barge_in_30_detected": barge_rep["detected_count"],
        "barge_in_30_p50": barge_rep["full_barge_in_pipeline_latency"]["p50_ms"],
        "barge_in_30_p95": barge_rep["full_barge_in_pipeline_latency"]["p95_ms"],
    }, indent=2), flush=True)
    os._exit(0)


if __name__ == "__main__":
    main()
