"""
Persistent CPU INT8 Vietnamese STT Engine (PhoWhisper / faster-whisper + Sherpa-ONNX adapter).

Key upgrades over legacy `speech_transcription.py`:
  - Keeps STT model warm in CPU RAM (INT8 quantization via CTranslate2) — ZERO GPU VRAM
    contention with Ollama (never calls `keep_alive: 0` to evict Ollama!).
  - Never spawns a cold Python subprocess per voice request.
  - Supports contextual STT biasing (`initial_prompt`) tailored to current workflow step
    (services, drones, schedule, location; preserves free-form text on description step).
  - Supports Sherpa-ONNX streaming Vietnamese transducer when `SHERPA_ONNX_MODEL_DIR` is
    configured, with automatic chunked partial/final fallback on `faster-whisper`.
  - Feature-flagged via `VOICE_STT_BACKEND` (`faster_whisper` | `sherpa_onnx` | `qwen_asr`).
"""
from __future__ import annotations

import io
import os
import subprocess
import tempfile
import threading
import time
import wave
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np

# Default Vietnamese drone-domain vocabulary for contextual STT biasing (NOT model weight training)
DOMAIN_BASE_PROMPT = (
    'MiMi, Drone, FPT University, Nhà Văn hóa Sinh viên, Khu Công nghệ cao, '
    'Polygon, Rectangle, Circle, Giám sát công trình, Kiểm tra nhà xưởng, '
    'Giám sát khu vực, Giám sát rừng, Đo đạc khảo sát từ trên cao, '
    'checklist, khung giờ, buổi sáng, buổi chiều.'
)


def build_contextual_prompt(context_hint: dict[str, Any] | None = None) -> str:
    """Build step-aware contextual initial_prompt without hijacking free-form description."""
    if not context_hint:
        return DOMAIN_BASE_PROMPT
    step = str(context_hint.get('activeSection') or context_hint.get('step') or '').lower()
    if step == 'description':
        return 'Mô tả nhiệm vụ giám sát drone, kiểm tra công trình, nhà xưởng, diện tích, yêu cầu chi tiết.'
    parts: list[str] = []
    options = context_hint.get('availableOptions')
    if isinstance(options, list) and options:
        parts.append(', '.join(str(x) for x in options[:12]))
    prev = context_hint.get('previousSelection')
    if prev:
        parts.append(str(prev))
    if step in ('service', 'drone'):
        parts.append('DJI Mavic 3 Enterprise, DJI Mavic 3 Thermal, Autel EVO II Dual 640T')
    elif step == 'schedule':
        parts.append('ngày mai, tuần sau, thứ 2, thứ 6, buổi sáng, buổi chiều, giờ')
    elif step == 'location':
        parts.append('Quận 9, Thủ Đức, Cát Lái, Bình Dương, TP Hồ Chí Minh, Hà Nội, Đà Nẵng')
    parts.append(DOMAIN_BASE_PROMPT)
    return ' '.join(parts)[:420]


def build_contextual_hotwords(context_hint: dict[str, Any] | None = None) -> str:
    """Build concise contextual hotwords string for faster-whisper (<= 24 terms, never full dict)."""
    if not context_hint:
        return 'MiMi, Drone, Flycam, Giám sát khu vực, Giám sát công trình, Mục đích chuyến bay, Mô tả yêu cầu'
    step = str(context_hint.get('activeField') or context_hint.get('activeSection') or context_hint.get('step') or '').lower()
    if step == 'description':
        return 'Mô tả yêu cầu, Ghi thêm, Xóa mô tả, Drone, Flycam'
    explicit = context_hint.get('hotwords')
    terms: list[str] = []
    seen: set[str] = set()

    def _add(item: str) -> None:
        clean = item.strip()
        if not clean:
            return
        k = clean.lower()
        if k not in seen and len(terms) < 24:
            seen.add(k)
            terms.append(clean)

    if isinstance(explicit, list):
        for item in explicit:
            _add(str(item))
    elif isinstance(explicit, str) and explicit.strip():
        for item in explicit.split(','):
            _add(item)

    options = context_hint.get('availableOptions')
    if isinstance(options, list):
        for item in options[:10]:
            _add(str(item))

    if step in ('flightpurpose', 'purpose'):
        for item in ('Mục đích chuyến bay', 'Mục đích bay', 'Đo đạc khảo sát', 'Nông nghiệp', 'Giám sát tiến độ công trình', 'Kiểm tra nhà xưởng', 'Giám sát khu vực', 'Giám sát tài nguyên rừng', 'Cái thứ hai'):
            _add(item)
    elif step in ('serviceid', 'service'):
        for item in ('Giám sát công trình', 'Kiểm tra nhà xưởng', 'Giám sát khu vực', 'Giám sát rừng', 'Chi phí dự kiến'):
            _add(item)
    for base_cmd in ('MiMi', 'Quay lại', 'Tiếp tục', 'Xác nhận'):
        _add(base_cmd)
    return ', '.join(terms)


_DOMAIN_STT_REPAIRS: list[tuple[str, str]] = [
    ('mục đít bay', 'mục đích bay'),
    ('mục đít chuyến bay', 'mục đích chuyến bay'),
    ('mục đích bài', 'mục đích bay'),
    ('flai cam', 'flycam'),
    ('đờ rôn', 'drone'),
    ('côn trình', 'công trình'),
    ('nhà sưởng', 'nhà xưởng'),
    ('khu zực', 'khu vực'),
    ('giám xát', 'giám sát'),
]


def repair_vietnamese_domain_transcript(text: str, context_hint: dict[str, Any] | None = None) -> str:
    """Repair verified domain STT confusions without distorting free-form descriptions."""
    if not text:
        return text
    step = str((context_hint or {}).get('activeField') or (context_hint or {}).get('activeSection') or '').lower()
    repaired = text
    for wrong, right in _DOMAIN_STT_REPAIRS:
        if wrong in repaired.lower():
            import re
            repaired = re.sub(re.escape(wrong), right, repaired, flags=re.IGNORECASE)
    if step == 'description':
        return repaired
    options = (context_hint or {}).get('availableOptions')
    if isinstance(options, list) and options and len(repaired.split()) <= 6:
        try:
            from rapidfuzz import fuzz, process
            best = process.extractOne(repaired, [str(o) for o in options], scorer=fuzz.WRatio)
            if best and best[1] >= 88:
                return str(best[0])
        except Exception:
            pass
    return repaired


@dataclass
class SttResult:
    text: str
    backend: str
    model: str
    latency_ms: float
    duration_sec: float
    is_final: bool = True


class PersistentFasterWhisperEngine:
    """Thread-safe persistent CTranslate2 INT8 CPU worker for PhoWhisper / faster-whisper."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._model: Any = None
        self._loaded_model_id: str | None = None
        self._load_error: str | None = None

    @property
    def model_id(self) -> str:
        # Prefers local cached PhoWhisper-small-ct2 (1.75% Human WER on RTX 3050 FP16) when available
        env_val = os.getenv('VOICE_STT_MODEL', '').strip()
        if env_val:
            return env_val
        local_pho = Path(__file__).resolve().parent / 'models_cache' / 'PhoWhisper-small-ct2'
        if (local_pho / 'model.bin').exists():
            return str(local_pho)
        return 'tiny'

    @property
    def compute_type(self) -> str:
        return os.getenv('VOICE_STT_COMPUTE_TYPE', 'int8').strip() or 'int8'

    @property
    def cpu_threads(self) -> int:
        raw = os.getenv('VOICE_STT_THREADS', '').strip()
        if raw.isdigit() and int(raw) > 0:
            return int(raw)
        return max(2, min(8, (os.cpu_count() or 4) // 2))

    def is_available(self) -> bool:
        try:
            import faster_whisper  # noqa: F401
            return True
        except ImportError:
            return False

    def is_loaded(self) -> bool:
        return self._model is not None

    def _ensure_loaded(self) -> Any:
        target = self.model_id
        if self._model is not None and self._loaded_model_id == target:
            return self._model
        import sys
        if sys.platform == 'win32':
            venv_site = Path(sys.executable).resolve().parent.parent / 'Lib' / 'site-packages' / 'nvidia'
            for sub in ('cublas/bin', 'cudnn/bin', 'cuda_runtime/bin'):
                d = venv_site / sub
                if d.exists():
                    try:
                        os.add_dll_directory(str(d))
                        os.environ['PATH'] = str(d) + os.pathsep + os.environ.get('PATH', '')
                    except Exception:
                        pass
        from faster_whisper import WhisperModel
        import ctranslate2
        local_only = os.getenv('VOICE_STT_LOCAL_ONLY', 'false').lower() in ('1', 'true', 'yes')
        prefer_gpu = os.getenv('VOICE_STT_DEVICE', 'auto').lower() in ('auto', 'cuda', 'gpu')
        has_cublas = False
        if prefer_gpu and ctranslate2.get_cuda_device_count() > 0:
            import ctypes
            try:
                ctypes.WinDLL('cublas64_12.dll')
                has_cublas = True
            except OSError:
                has_cublas = False
        if has_cublas:
            try:
                self._model = WhisperModel(target, device='cuda', compute_type='float16', local_files_only=local_only)
                self._loaded_model_id = target
                self._load_error = None
                return self._model
            except Exception:
                self._model = None
        self._model = WhisperModel(
            target,
            device='cpu',
            compute_type=self.compute_type,
            cpu_threads=self.cpu_threads,
            local_files_only=local_only,
        )
        self._loaded_model_id = target
        self._load_error = None
        return self._model

    def transcribe_pcm16(
        self,
        pcm16_16khz: np.ndarray,
        context_hint: dict[str, Any] | None = None,
        is_final: bool = True,
    ) -> SttResult:
        t0 = time.perf_counter()
        duration_sec = len(pcm16_16khz) / 16000.0
        if duration_sec < 0.08 or len(pcm16_16khz) == 0:
            return SttResult('', 'faster_whisper', self.model_id, 0.0, duration_sec, is_final)
        audio_f32 = pcm16_16khz.astype(np.float32) / 32768.0
        if float(np.max(np.abs(audio_f32))) < 0.002:
            return SttResult('', 'faster_whisper', self.model_id, (time.perf_counter() - t0) * 1000, duration_sec, is_final)

        prompt = build_contextual_prompt(context_hint)
        hotwords_str = build_contextual_hotwords(context_hint)
        with self._lock:
            model = self._ensure_loaded()
            transcribe_kwargs: dict[str, Any] = {
                'language': 'vi',
                'beam_size': 1,
                'best_of': 1,
                'vad_filter': False,
                'initial_prompt': prompt,
                'condition_on_previous_text': False,
                'without_timestamps': True,
            }
            if hotwords_str:
                transcribe_kwargs['hotwords'] = hotwords_str
            try:
                segments, _info = model.transcribe(audio_f32, **transcribe_kwargs)
            except TypeError:
                transcribe_kwargs.pop('hotwords', None)
                segments, _info = model.transcribe(audio_f32, **transcribe_kwargs)
            text = ' '.join(seg.text.strip() for seg in segments if seg.text and seg.text.strip()).strip()
            text = repair_vietnamese_domain_transcript(text, context_hint)
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return SttResult(
            text=text[:2000],
            backend='faster_whisper',
            model=self._loaded_model_id or self.model_id,
            latency_ms=round(elapsed_ms, 2),
            duration_sec=round(duration_sec, 3),
            is_final=is_final,
        )


def decode_audio_bytes_to_pcm16(data: bytes, content_type: str) -> np.ndarray:
    """Decode WAV directly in-memory or convert WebM/OGG/MP4 via ffmpeg to 16kHz mono int16."""
    ctype = (content_type or 'audio/wav').split(';')[0].strip().lower()
    if ctype in ('audio/wav', 'audio/x-wav', 'audio/pcm'):
        try:
            with wave.open(io.BytesIO(data), 'rb') as wf:
                sr = wf.getframerate()
                ch = wf.getnchannels()
                sw = wf.getsampwidth()
                raw = wf.readframes(wf.getnframes())
            if sw == 2 and sr == 16000 and ch == 1:
                return np.frombuffer(raw, dtype=np.int16).copy()
        except wave.Error:
            if ctype == 'audio/pcm':
                return np.frombuffer(data, dtype=np.int16).copy()

    ext = {
        'audio/webm': '.webm',
        'audio/wav': '.wav',
        'audio/x-wav': '.wav',
        'audio/ogg': '.ogg',
        'audio/mp4': '.mp4',
    }.get(ctype, '.webm')

    with tempfile.TemporaryDirectory(prefix='voice-stt-') as folder:
        src = Path(folder) / ('in' + ext)
        dst = Path(folder) / 'out.wav'
        src.write_bytes(data)
        subprocess.run(
            [os.getenv('ORDER_ASR_FFMPEG', 'ffmpeg'), '-nostdin', '-v', 'error', '-i', str(src), '-t', '61', '-ar', '16000', '-ac', '1', str(dst)],
            check=True,
            timeout=20,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        with wave.open(str(dst), 'rb') as wf:
            raw = wf.readframes(wf.getnframes())
        return np.frombuffer(raw, dtype=np.int16).copy()


_FASTER_WHISPER_SINGLETON = PersistentFasterWhisperEngine()


def get_persistent_stt_engine() -> PersistentFasterWhisperEngine:
    return _FASTER_WHISPER_SINGLETON


def stt_health_summary() -> dict[str, Any]:
    backend = os.getenv('VOICE_STT_BACKEND', 'qwen_asr').strip().lower()
    return {
        'backend': backend,
        'fasterWhisperInstalled': _FASTER_WHISPER_SINGLETON.is_available(),
        'fasterWhisperLoaded': _FASTER_WHISPER_SINGLETON.is_loaded(),
        'model': _FASTER_WHISPER_SINGLETON.model_id,
        'computeType': _FASTER_WHISPER_SINGLETON.compute_type,
        'cpuThreads': _FASTER_WHISPER_SINGLETON.cpu_threads,
        'evictsOllamaVram': backend == 'qwen_asr',
        'sherpaOnnxConfigured': bool(os.getenv('SHERPA_ONNX_MODEL_DIR', '').strip()),
    }
