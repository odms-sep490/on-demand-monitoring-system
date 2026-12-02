"""MiMi V26 audio: ElevenLabs speech -> local STT -> text, plus latency.

Spends ElevenLabs credits only for phrases not cached in .ai-runtime/mimi_v26 (about 260 characters in total).
Keys are read from .env and never printed.
"""
import difflib
import json
import re
import sys
import time
import unicodedata
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ENV = {}
for line in (ROOT / '.env').read_text(encoding='utf-8').splitlines():
    if '=' in line and not line.startswith('#'):
        key, value = line.split('=', 1)
        ENV[key.strip()] = value.strip().strip('"\'')
CACHE = ROOT / '.ai-runtime' / 'mimi_v26'
PHRASES = ['Tôi chọn dịch vụ giám sát công trình.', 'Địa điểm ở Nhà Văn hóa Sinh viên.', 'Khoanh vùng hai hecta.',
           'Số điện thoại là không chín không một hai ba bốn năm sáu bảy.', 'Đổi sang dịch vụ kiểm tra nhà xưởng.',
           'Tôi không muốn đổi dịch vụ.', 'Khoanh hình chữ nhật vào khu đó.']


def plain(text):
    text = unicodedata.normalize('NFD', text.lower()).replace('đ', 'd')
    return re.sub(r'[^a-z0-9 ]', '', ''.join(c for c in text if unicodedata.category(c) != 'Mn')).split()


def wer(want, got):
    ops = difflib.SequenceMatcher(None, want, got).get_opcodes()
    return sum(max(i2 - i1, j2 - j1) for tag, i1, i2, j1, j2 in ops if tag != 'equal') / max(1, len(want))


def eleven(path, body=None):
    request = urllib.request.Request('https://api.elevenlabs.io/v1' + path, json.dumps(body).encode() if body else None,
                                     {'xi-api-key': ENV['ELEVENLABS_API_KEY'], 'Content-Type': 'application/json'})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read()


def to_wav(path):
    import io
    import wave

    import av
    out = io.BytesIO()
    resampler = av.AudioResampler(format='s16', layout='mono', rate=16000)
    with av.open(str(path)) as source, wave.open(out, 'wb') as target:
        target.setnchannels(1)
        target.setsampwidth(2)
        target.setframerate(16000)
        for frame in source.decode(audio=0):
            for part in resampler.resample(frame):
                target.writeframes(part.to_ndarray().tobytes())
    return out.getvalue()


CACHE.mkdir(parents=True, exist_ok=True)
rows = []
for index, phrase in enumerate(PHRASES):
    row = {'phrase': phrase}
    audio = CACHE / f'phrase{index}.mp3'
    try:
        if not audio.exists():
            start = time.time()
            data = eleven(f'/text-to-speech/{ENV["ELEVENLABS_VOICE_ID"]}?output_format=mp3_44100_128',
                          {'text': phrase, 'model_id': ENV.get('ELEVENLABS_MODEL_ID', 'eleven_flash_v2_5')})
            row['ttsSeconds'], row['ttsBytes'] = round(time.time() - start, 2), len(data)
            audio.write_bytes(data)
    except urllib.error.HTTPError as error:
        row['ttsError'] = f'HTTP {error.code}: ' + error.read().decode(errors='replace')[:200]
    except Exception as error:
        row['ttsError'] = type(error).__name__
    if audio.exists():
        start = time.time()
        request = urllib.request.Request('http://127.0.0.1:8004/conversation/transcribe', to_wav(audio),
                                         {'Content-Type': 'audio/wav', 'X-Internal-Token': ENV['DESCRIPTION_AI_TOKEN']})
        try:
            with urllib.request.urlopen(request, timeout=230) as response:
                result = json.load(response)
            row.update(transcript=result.get('text'), sttSeconds=round(time.time() - start, 2), wer=round(wer(plain(phrase), plain(result.get('text') or '')), 2))
        except urllib.error.HTTPError as error:
            row['sttError'] = f'HTTP {error.code}: ' + error.read().decode(errors='replace')[:200]
        except Exception as error:
            row['sttError'] = repr(error)[:200]
    rows.append(row)
    print(json.dumps(row, ensure_ascii=False), flush=True)
    if 'ttsError' in row:
        break
Path(sys.argv[1]).write_text(json.dumps(rows, ensure_ascii=False, indent=1), encoding='utf-8')
