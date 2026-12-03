"""
Generate a real 16-turn Vietnamese multi-turn 16kHz mono PCM16 WAV file
for Chromium virtual microphone injection (--use-file-for-fake-audio-capture).
Uses 100% free Google Vietnamese TTS ($0 ElevenLabs credit burn) decoded via PyAV/ffmpeg.
"""
from __future__ import annotations

import io
import json
import urllib.parse
import urllib.request
import wave
from pathlib import Path

import av
import numpy as np

OUT_DIR = Path(r"c:\Users\ACER\Documents\GitHub\doan\on-demand-monitoring-system\reports\mimi-ai\benchmark\phase-6-final-agent")
OUT_DIR.mkdir(parents=True, exist_ok=True)
OUT_WAV = OUT_DIR / "mimi_16turns_vi.wav"
OUT_META = OUT_DIR / "mimi_16turns_vi_timeline.json"

UTTERANCES: list[tuple[str, float]] = [
    ("MiMi ơi, tạo đơn giám sát giúp mình.", 5.5),
    ("Mình muốn giám sát khu vực trường FPT.", 5.5),
    ("Tư vấn giúp mình nên chọn dịch vụ nào.", 5.5),
    ("Chọn dịch vụ phù hợp giúp mình luôn.", 5.5),
    ("Mở bản đồ lên nha.", 4.5),
    ("Chọn vùng hình tròn bán kính 200 mét.", 4.5),
    ("Thôi, đổi sang hình đa giác đi.", 4.5),
    ("Chọn ngày sớm nhất hệ thống cho phép.", 5.5),
    ("Mình muốn giám sát vào buổi sáng.", 4.5),
    ("Tự chọn checklist phù hợp giúp mình.", 5.5),
    ("Quay lại phần mô tả, thêm giám sát khu vực đông sinh viên.", 5.5),
    ("Giữ nguyên những thông tin còn lại nha.", 5.0),
    ("Kiểm tra xem còn thiếu thông tin gì không.", 5.5),
    ("Tự hướng dẫn mình hoàn thành những mục còn thiếu.", 5.5),
    ("Đọc lại toàn bộ thông tin đơn cho mình nghe.", 2.4),  # Short pause so Turn 16 triggers real audio barge-in!
    ("Khoan, chưa gửi đơn nha.", 8.0),
]


def fetch_vi_mp3(text: str) -> bytes:
    q = urllib.parse.quote(text)
    url = f"https://translate.google.com/translate_tts?ie=UTF-8&tl=vi&client=tw-ob&q={q}"
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=10) as r:
        return r.read()


def decode_mp3_to_pcm16_16k(mp3_bytes: bytes) -> np.ndarray:
    container = av.open(io.BytesIO(mp3_bytes))
    resampler = av.audio.resampler.AudioResampler(format="s16", layout="mono", rate=16000)
    chunks: list[np.ndarray] = []
    for frame in container.decode(audio=0):
        for out in resampler.resample(frame):
            chunks.append(out.to_ndarray().reshape(-1).astype(np.int16))
    for out in resampler.resample(None):
        chunks.append(out.to_ndarray().reshape(-1).astype(np.int16))
    return np.concatenate(chunks) if chunks else np.zeros(0, dtype=np.int16)


def main() -> None:
    sr = 16000
    # 1.2s initial silence so WebSocket + AudioWorklet settles before Turn 1
    parts: list[np.ndarray] = [np.zeros(int(sr * 1.2), dtype=np.int16)]
    cursor_s = 1.2
    timeline: list[dict[str, object]] = []

    for idx, (text, pause_s) in enumerate(UTTERANCES, 1):
        mp3 = fetch_vi_mp3(text)
        pcm = decode_mp3_to_pcm16_16k(mp3)
        dur_s = round(len(pcm) / sr, 3)
        start_s = round(cursor_s, 3)
        end_s = round(cursor_s + dur_s, 3)
        parts.append(pcm)
        parts.append(np.zeros(int(sr * pause_s), dtype=np.int16))
        cursor_s += dur_s + pause_s
        timeline.append({"turn": idx, "text": text, "start_s": start_s, "end_s": end_s, "duration_s": dur_s, "pause_after_s": pause_s})
        print(f"Turn {idx:02d} [{start_s:.1f}s -> {end_s:.1f}s] ({dur_s:.2f}s): {text}", flush=True)

    full = np.concatenate(parts)
    with wave.open(str(OUT_WAV), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        wf.writeframes(full.tobytes())

    OUT_META.write_text(json.dumps({"sample_rate": sr, "total_duration_s": round(len(full) / sr, 2), "turns": timeline}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"WAV_READY: {OUT_WAV} ({round(len(full)/sr, 2)}s, {OUT_WAV.stat().st_size} bytes)", flush=True)


if __name__ == "__main__":
    main()
