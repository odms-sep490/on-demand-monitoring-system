"""
Silero VAD v6 (ONNXRuntime) — Low-Latency Streaming Speech Endpointing (16 kHz PCM16).

Uses the official `silero_vad_v6.onnx` model bundled with `faster_whisper` (pure ONNXRuntime,
zero PyTorch dependency) with persistent per-connection LSTM hidden states (h, c) and
64-sample acoustic context across 512-sample (32 ms) streaming windows.

Features:
  - True neural speech probability [0.0..1.0] (rejects keyboard clicks, fans, ambient hum)
  - Dual-threshold hysteresis (speech_threshold=0.50, neg_threshold=0.35) for smooth Vietnamese prosody
  - 320 ms pre-roll ring buffer so initial consonants ("kh", "ch", "t", "gi") are never clipped;
    at 160 ms a short "Tiếp tục." was transcribed as "chậu."
  - Stricter barge-in threshold (0.68) during TTS playback
  - Safe max-utterance duration cap (default 25 s)
"""
from __future__ import annotations

from collections import deque
from dataclasses import dataclass
import os
import time
from typing import Literal

import numpy as np
from faster_whisper.vad import get_vad_model

SAMPLE_RATE = 16000
WINDOW_SAMPLES = 512  # 32 ms at 16 kHz
CONTEXT_SAMPLES = 64  # Silero VAD v5/v6 context prefix


@dataclass
class VadEvent:
    kind: Literal["barge_in", "vad_start", "vad_end"]
    speech_prob: float
    audio_pcm16: np.ndarray | None = None
    silence_ms: int = 0


class SileroStreamingVad:
    """Stateful streaming Silero VAD v6 ONNX endpointer for one WebSocket audio stream."""

    def __init__(
        self,
        speech_threshold: float | None = None,
        neg_threshold: float | None = None,
        barge_threshold: float | None = None,
        min_speech_ms: int = 64,
        min_silence_ms: int | None = None,
        pre_roll_ms: int = 320,
        barge_min_ms: int | None = None,
        max_speech_ms: int = 25_000,
    ) -> None:
        self.speech_threshold = (
            speech_threshold
            if speech_threshold is not None
            else float(os.getenv("VAD_SPEECH_THRESHOLD", "0.50"))
        )
        self.neg_threshold = (
            neg_threshold
            if neg_threshold is not None
            else max(0.10, self.speech_threshold - 0.15)
        )
        self.barge_threshold = (
            barge_threshold
            if barge_threshold is not None
            else float(os.getenv("VAD_BARGE_THRESHOLD", "0.68"))
        )
        self.window_ms = int(WINDOW_SAMPLES * 1000 / SAMPLE_RATE)  # 32 ms
        self.min_speech_windows = max(1, (min_speech_ms + self.window_ms - 1) // self.window_ms)
        # MiMi's own voice from laptop speakers scored up to 0.90 but never stayed above the barge
        # threshold for more than 160 ms; 256 ms still catches a single "Khoan."
        barge_ms = barge_min_ms if barge_min_ms is not None else int(os.getenv("VAD_BARGE_MIN_MS", "256"))
        self.barge_min_windows = max(1, (barge_ms + self.window_ms - 1) // self.window_ms)
        silence_ms = (
            min_silence_ms
            if min_silence_ms is not None
            else int(os.getenv("VAD_MIN_SILENCE_MS", "384"))
        )
        self.min_silence_windows = max(2, (silence_ms + self.window_ms - 1) // self.window_ms)
        self.pre_roll_windows = max(1, pre_roll_ms // self.window_ms)
        self.max_speech_windows = max(10, max_speech_ms // self.window_ms)

        self._vad_model = get_vad_model()
        self._session = self._vad_model.session

        # Streaming ONNX LSTM state + 64-sample context
        self._h = np.zeros((1, 1, 128), dtype=np.float32)
        self._c = np.zeros((1, 1, 128), dtype=np.float32)
        self._context = np.zeros((1, CONTEXT_SAMPLES), dtype=np.float32)

        # Frame accumulator & endpointing state
        self._pending_pcm = np.zeros(0, dtype=np.int16)
        # Long enough to keep the pre-roll before a barge-in, which is confirmed later than normal speech.
        self._pre_roll: deque[np.ndarray] = deque(maxlen=self.pre_roll_windows + self.barge_min_windows)
        self._speech_chunks: list[np.ndarray] = []
        self.in_speech: bool = False
        self.speech_windows: int = 0
        self.silence_windows: int = 0
        self.total_speech_windows: int = 0
        self.last_prob: float = 0.0
        self.last_infer_ms: float = 0.0

    def reset_states(self) -> None:
        """Resets LSTM hidden states & acoustic context between utterances."""
        self._h = np.zeros((1, 1, 128), dtype=np.float32)
        self._c = np.zeros((1, 1, 128), dtype=np.float32)
        self._context = np.zeros((1, CONTEXT_SAMPLES), dtype=np.float32)

    def _infer_window_prob(self, pcm512: np.ndarray) -> float:
        t0 = time.perf_counter()
        audio_f32 = (pcm512.astype(np.float32) / 32768.0).reshape(1, WINDOW_SAMPLES)
        inp = np.concatenate([self._context, audio_f32], axis=1)  # shape (1, 576)
        self._context = audio_f32[:, -CONTEXT_SAMPLES:].copy()
        output, self._h, self._c = self._session.run(
            None,
            {"input": inp, "h": self._h, "c": self._c},
        )
        self.last_infer_ms = round((time.perf_counter() - t0) * 1000.0, 3)
        prob = float(np.squeeze(output))
        self.last_prob = prob
        return prob

    def get_active_audio(self) -> np.ndarray | None:
        if not self.in_speech or not self._speech_chunks:
            return None
        return np.concatenate(self._speech_chunks)

    def process_pcm16(self, frame_pcm16: np.ndarray, tts_playing: bool = False) -> list[VadEvent]:
        """Feeds arbitrary-length 16 kHz PCM16 audio and returns any endpointing events."""
        if frame_pcm16.size == 0:
            return []
        self._pending_pcm = (
            np.concatenate([self._pending_pcm, frame_pcm16])
            if self._pending_pcm.size
            else frame_pcm16.copy()
        )
        events: list[VadEvent] = []

        while self._pending_pcm.size >= WINDOW_SAMPLES:
            win = self._pending_pcm[:WINDOW_SAMPLES]
            self._pending_pcm = self._pending_pcm[WINDOW_SAMPLES:]
            prob = self._infer_window_prob(win)

            if tts_playing and not self.in_speech:
                self._pre_roll.append(win)
                if prob >= self.barge_threshold:
                    self.speech_windows += 1
                    if self.speech_windows >= self.barge_min_windows:
                        self.in_speech = True
                        self._speech_chunks = list(self._pre_roll)
                        self.silence_windows = 0
                        self.total_speech_windows = len(self._speech_chunks)
                        events.append(VadEvent(kind="barge_in", speech_prob=round(prob, 4)))
                else:
                    self.speech_windows = 0
                continue

            if not self.in_speech:
                self._pre_roll.append(win)
                if prob >= self.speech_threshold:
                    self.speech_windows += 1
                    if self.speech_windows >= self.min_speech_windows:
                        self.in_speech = True
                        self._speech_chunks = list(self._pre_roll)[-self.pre_roll_windows:]
                        self.silence_windows = 0
                        self.total_speech_windows = len(self._speech_chunks)
                        events.append(VadEvent(kind="vad_start", speech_prob=round(prob, 4)))
                else:
                    self.speech_windows = 0
            else:
                self._speech_chunks.append(win)
                self.total_speech_windows += 1
                if prob >= self.neg_threshold:
                    self.silence_windows = 0
                else:
                    self.silence_windows += 1

                reached_silence = self.silence_windows >= self.min_silence_windows
                reached_max = self.total_speech_windows >= self.max_speech_windows
                if reached_silence or reached_max:
                    full_pcm = np.concatenate(self._speech_chunks)
                    end_silence_ms = self.silence_windows * self.window_ms
                    self.in_speech = False
                    self._speech_chunks = []
                    self._pre_roll.clear()
                    self.speech_windows = 0
                    self.silence_windows = 0
                    self.total_speech_windows = 0
                    self.reset_states()
                    events.append(
                        VadEvent(
                            kind="vad_end",
                            speech_prob=round(prob, 4),
                            audio_pcm16=full_pcm,
                            silence_ms=end_silence_ms,
                        )
                    )

        return events
