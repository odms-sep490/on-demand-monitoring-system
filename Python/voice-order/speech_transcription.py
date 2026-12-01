"""Optional real Qwen3-ASR. No download or synthetic transcript on an HTTP request."""
import os
import subprocess
import tempfile
import threading
import json
import sys
import wave
import urllib.request
import array
from pathlib import Path
from fastapi import HTTPException

_slot = threading.Lock()
_REPO_ROOT = Path(__file__).resolve().parents[2]
_DEFAULT_MODEL_REL = Path('.ai-runtime') / 'models' / 'Qwen3-ASR-0.6B'
_DEFAULT_PYTHON_REL = Path('.ai-runtime') / 'asr-env' / ('Scripts/python.exe' if os.name == 'nt' else 'bin/python')

def _resolve_repo_path(raw: str) -> Path:
    expanded = os.path.expandvars(raw.strip().strip('"').strip("'"))
    path = Path(expanded).expanduser()
    return path if path.is_absolute() else (_REPO_ROOT / path).resolve()

def _resolve_model_path() -> Path:
    raw = os.getenv('ORDER_ASR_MODEL_PATH', '').strip()
    if raw:
        return _resolve_repo_path(raw)
    return (_REPO_ROOT / _DEFAULT_MODEL_REL).resolve()

def _resolve_python_path() -> Path:
    raw = os.getenv('ORDER_ASR_PYTHON', '').strip()
    if raw:
        resolved = _resolve_repo_path(raw)
        if resolved.is_file():
            return resolved
        # Allow a Windows-style .env path on Linux/macOS and vice versa.
        alt_rel = 'bin/python' if resolved.name.lower() == 'python.exe' else 'Scripts/python.exe'
        alt = resolved.parent.parent / alt_rel
        return alt if alt.is_file() else resolved
    default_python = (_REPO_ROOT / _DEFAULT_PYTHON_REL).resolve()
    return default_python if default_python.is_file() else Path(sys.executable)

def _infer(command):
    process=subprocess.Popen(command,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    try:
        code=process.wait(timeout=180)
        if code:raise subprocess.CalledProcessError(code,command)
    except subprocess.TimeoutExpired:
        if os.name=='nt':
            subprocess.run(['taskkill','/PID',str(process.pid),'/T','/F'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=10)
        else:process.kill()
        process.wait(timeout=10)
        raise

def configured():
    backend = os.getenv('VOICE_STT_BACKEND', 'qwen_asr').strip().lower()
    if backend == 'faster_whisper':
        from voice_stt_engine import get_persistent_stt_engine
        if get_persistent_stt_engine().is_available():
            return True
    model = _resolve_model_path()
    python = _resolve_python_path()
    return model.is_dir() and (model/'model.safetensors').is_file() and python.is_file()

def transcribe(data: bytes, content_type: str, context_hint: dict | None = None):
    backend = os.getenv('VOICE_STT_BACKEND', 'qwen_asr').strip().lower()
    if backend == 'faster_whisper':
        from voice_stt_engine import decode_audio_bytes_to_pcm16, get_persistent_stt_engine
        engine = get_persistent_stt_engine()
        if not engine.is_available():
            raise HTTPException(503, 'FASTER_WHISPER_NOT_INSTALLED')
        extension = {'audio/webm': '.webm', 'audio/wav': '.wav', 'audio/x-wav': '.wav', 'audio/ogg': '.ogg', 'audio/mp4': '.mp4', 'audio/pcm': '.pcm'}.get(content_type.split(';')[0].strip().lower())
        if not extension:
            raise HTTPException(415, 'ASR_UNSUPPORTED_AUDIO')
        if not data:
            raise HTTPException(422, 'ASR_EMPTY_AUDIO')
        try:
            pcm = decode_audio_bytes_to_pcm16(data, content_type)
            duration = len(pcm) / 16000.0
            if duration > 60:
                raise HTTPException(422, 'ASR_AUDIO_TOO_LONG')
            if duration < 0.1 or (len(pcm) > 0 and int(max(abs(int(pcm.min())), abs(int(pcm.max())))) < 32):
                raise HTTPException(422, 'ASR_EMPTY_AUDIO')
            result = engine.transcribe_pcm16(pcm, context_hint=context_hint, is_final=True)
            if not result.text:
                raise HTTPException(422, 'ASR_EMPTY')
            return {'text': result.text, 'backend': result.backend, 'model': result.model, 'latencyMs': result.latency_ms}
        except HTTPException:
            raise
        except subprocess.CalledProcessError:
            raise HTTPException(422, 'ASR_INVALID_AUDIO')
        except Exception:
            raise HTTPException(503, 'FASTER_WHISPER_UNAVAILABLE')

    model_path = _resolve_model_path()
    if not model_path.is_dir():
        raise HTTPException(503, 'QWEN_ASR_MODEL_NOT_CONFIGURED')
    if not _slot.acquire(blocking=False):
        raise HTTPException(429, 'ASR_BUSY')
    try:
        extension={'audio/webm':'.webm','audio/wav':'.wav','audio/ogg':'.ogg','audio/mp4':'.mp4'}.get(content_type.split(';')[0])
        if not extension:raise HTTPException(415,'ASR_UNSUPPORTED_AUDIO')
        if not data:raise HTTPException(422,'ASR_EMPTY_AUDIO')
        with tempfile.TemporaryDirectory(prefix='order-asr-') as folder:
            source=Path(folder)/('input'+extension);source.write_bytes(data)
            wav=Path(folder)/'audio.wav'
            subprocess.run([os.getenv('ORDER_ASR_FFMPEG','ffmpeg'),'-nostdin','-v','error','-i',str(source),'-t','61','-ar','16000','-ac','1',str(wav)],
                           check=True,timeout=20,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            with wave.open(str(wav)) as audio:
                duration=audio.getnframes()/audio.getframerate()
                samples=array.array('h',audio.readframes(audio.getnframes()))
            if duration>60:raise HTTPException(422,'ASR_AUDIO_TOO_LONG')
            if duration<0.1:raise HTTPException(422,'ASR_EMPTY_AUDIO')
            if max((abs(sample) for sample in samples),default=0)<32:
                raise HTTPException(422,'ASR_EMPTY_AUDIO')
            output=Path(folder)/'transcript.json'
            # Release the local chat model's VRAM before loading speech weights.
            # This does not delete its downloaded files or conversation history.
            for model in {os.getenv('ORDER_AGENT_MODEL','qwen2.5:3b'),os.getenv('DESCRIPTION_LLM_MODEL','qwen3:1.7b')}:
                try:
                    payload=json.dumps({'model':model,'keep_alive':0,'stream':False}).encode()
                    request=urllib.request.Request('http://localhost:11434/api/generate',payload,{'Content-Type':'application/json'})
                    with urllib.request.urlopen(request,timeout=5):pass
                except OSError:pass # CPU-only deployments need not run Ollama here.
            # A short-lived process releases ASR weights before conversational
            # inference. The local laptop cannot keep both models in RAM.
            _infer([str(_resolve_python_path()),
                            str(Path(__file__).with_name('speech_inference.py')),
                            str(model_path),str(wav),str(output)])
            text=json.loads(output.read_text(encoding='utf-8'))['text'].strip()
        if not text:raise HTTPException(422,'ASR_EMPTY')
        return {'text':text[:2000]}
    except HTTPException:raise
    except subprocess.TimeoutExpired:raise HTTPException(504,'ASR_TIMEOUT')
    except subprocess.CalledProcessError as error:
        if Path(str(error.cmd[0])).name.lower().startswith('ffmpeg'):
            raise HTTPException(422,'ASR_INVALID_AUDIO')
        raise HTTPException(503,'QWEN_ASR_UNAVAILABLE')
    except Exception:raise HTTPException(503,'QWEN_ASR_UNAVAILABLE')
    finally:_slot.release()
