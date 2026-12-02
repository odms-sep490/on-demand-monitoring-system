"""
MiMi AI V16 — Vietnamese Audio Augmentation Pipeline (16kHz Mono WAV)

Supports deterministic, label-preserving audio augmentations:
  - background_noise: colored ambient noise
  - fan_noise: low-frequency 60Hz/120Hz hum + filtered airflow
  - keyboard_noise: brief percussive clicks
  - room_reverb: multi-tap early reflection + exponential decay
  - mic_distortion: soft tanh clipping + telephone/mic emphasis
  - speed_variation: resampling 0.90x - 1.12x
  - volume_variation: -6dB to +4dB gain
  - random_silence: leading/trailing pauses
  - audio_interruption: short brief dropout (<= 60ms)

Never modifies clean baseline audio or ground-truth transcript/intent labels.
"""
from __future__ import annotations

import math
from pathlib import Path
from typing import Callable

import numpy as np
import soundfile as sf

SAMPLE_RATE = 16000


def load_wav_mono_16k(path: str | Path) -> np.ndarray:
    data, sr = sf.read(str(path), dtype='float32')
    if data.ndim > 1:
        data = np.mean(data, axis=1)
    if sr != SAMPLE_RATE and len(data) > 0:
        new_len = max(1, int(round(len(data) * SAMPLE_RATE / sr)))
        x_old = np.linspace(0.0, 1.0, len(data), endpoint=False)
        x_new = np.linspace(0.0, 1.0, new_len, endpoint=False)
        data = np.interp(x_new, x_old, data).astype(np.float32)
    return data.astype(np.float32)


def save_wav_mono_16k(path: str | Path, audio: np.ndarray) -> None:
    clipped = np.clip(audio, -0.99, 0.99).astype(np.float32)
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    sf.write(str(path), clipped, SAMPLE_RATE, subtype='PCM_16')


def add_background_noise(audio: np.ndarray, rng: np.random.Generator, snr_db: float = 18.0) -> np.ndarray:
    white = rng.standard_normal(len(audio)).astype(np.float32)
    # Simple 1-pole low-pass for pink-ish ambient room noise
    kernel = np.array([0.15, 0.25, 0.35, 0.25], dtype=np.float32)
    ambient = np.convolve(white, kernel, mode='same')
    sig_rms = float(np.sqrt(np.mean(audio ** 2) + 1e-8))
    noise_rms = float(np.sqrt(np.mean(ambient ** 2) + 1e-8))
    target_noise = sig_rms / (10.0 ** (snr_db / 20.0))
    return audio + ambient * (target_noise / noise_rms)


def add_fan_noise(audio: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    t = np.arange(len(audio), dtype=np.float32) / SAMPLE_RATE
    hum = 0.012 * np.sin(2.0 * math.pi * 60.0 * t) + 0.008 * np.sin(2.0 * math.pi * 120.0 * t)
    airflow = rng.standard_normal(len(audio)).astype(np.float32) * 0.008
    return audio + hum.astype(np.float32) + airflow


def add_keyboard_noise(audio: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    out = audio.copy()
    n_clicks = int(rng.integers(2, 6))
    for _ in range(n_clicks):
        if len(out) < 400:
            break
        pos = int(rng.integers(0, len(out) - 320))
        click = rng.standard_normal(320).astype(np.float32) * np.exp(-np.linspace(0, 6, 320)).astype(np.float32)
        out[pos : pos + 320] += click * 0.06
    return out


def add_room_reverb(audio: np.ndarray, _rng: np.random.Generator) -> np.ndarray:
    ir = np.zeros(int(SAMPLE_RATE * 0.12), dtype=np.float32)
    ir[0] = 1.0
    for delay_ms, amp in ((18, 0.28), (37, 0.18), (64, 0.11), (95, 0.06)):
        idx = int(SAMPLE_RATE * delay_ms / 1000)
        if idx < len(ir):
            ir[idx] = amp
    wet = np.convolve(audio, ir, mode='full')[: len(audio)]
    return (wet / (np.max(np.abs(wet)) + 1e-6)) * (np.max(np.abs(audio)) + 1e-6)


def add_mic_distortion(audio: np.ndarray, _rng: np.random.Generator) -> np.ndarray:
    driven = np.tanh(audio * 2.4) / np.tanh(2.4)
    return driven.astype(np.float32)


def apply_speed_variation(audio: np.ndarray, rng: np.random.Generator, factor: float | None = None) -> np.ndarray:
    rate = factor if factor is not None else float(rng.uniform(0.90, 1.12))
    new_len = max(1, int(round(len(audio) / rate)))
    x_old = np.linspace(0.0, 1.0, len(audio), endpoint=False)
    x_new = np.linspace(0.0, 1.0, new_len, endpoint=False)
    return np.interp(x_new, x_old, audio).astype(np.float32)


def apply_volume_variation(audio: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    gain_db = float(rng.uniform(-6.0, 4.0))
    return (audio * (10.0 ** (gain_db / 20.0))).astype(np.float32)


def apply_random_silence(audio: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    lead = np.zeros(int(SAMPLE_RATE * float(rng.uniform(0.08, 0.25))), dtype=np.float32)
    trail = np.zeros(int(SAMPLE_RATE * float(rng.uniform(0.08, 0.25))), dtype=np.float32)
    return np.concatenate([lead, audio, trail])


def apply_audio_interruption(audio: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    out = audio.copy()
    drop_len = min(int(SAMPLE_RATE * 0.045), max(1, len(out) // 10))
    if len(out) > drop_len * 3:
        start = int(rng.integers(drop_len, len(out) - drop_len * 2))
        out[start : start + drop_len] *= 0.05
    return out


AUGMENTATIONS: dict[str, Callable[[np.ndarray, np.random.Generator], np.ndarray]] = {
    'clean': lambda a, _r: a.copy(),
    'background_noise': add_background_noise,
    'fan_noise': add_fan_noise,
    'keyboard_noise': add_keyboard_noise,
    'room_reverb': add_room_reverb,
    'mic_distortion': add_mic_distortion,
    'speed_variation': apply_speed_variation,
    'volume_variation': apply_volume_variation,
    'random_silence': apply_random_silence,
    'audio_interruption': apply_audio_interruption,
}


def augment_waveform(audio: np.ndarray, condition: str, seed: int = 42) -> np.ndarray:
    rng = np.random.default_rng(seed)
    fn = AUGMENTATIONS.get(condition, AUGMENTATIONS['clean'])
    return fn(audio, rng).astype(np.float32)
