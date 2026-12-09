"""Native d3 process: load the MiMi voice once and stop a sentence without exiting.

Same model, reference and sampling as ``mimi.tts_worker``. The difference is that a
``{"cancel": id}`` line stops the current sentence, so barge-in keeps the model loaded.
"""
import base64
from dataclasses import replace
import json
import logging
from pathlib import Path
import queue
import sys
import threading

from mimi.config import Settings
from mimi.tts import TtsUnavailable, verify_d3

WARMUP_TEXT = 'Dạ vâng ạ.'


class Cancelled(Exception):
    pass


def emit(value):
    print(json.dumps(value), flush=True)


def serve(tts, reference, lines):
    """Synthesize requests from ``lines``, honouring cancel messages between frames."""
    jobs = queue.Queue()
    cancelled = set()
    current = [None]

    def read_input():
        for line in lines:
            message = json.loads(line)
            if 'cancel' in message:
                cancelled.add(message['cancel'])
            else:
                jobs.put(message)
        jobs.put(None)

    # The engine produces one frame (80 ms of audio) per call, so this is where
    # a cancel takes effect without waiting for the next audio chunk.
    next_frame = tts.engine._acoustic_frame

    def cancellable_frame(*args, **kwargs):
        if current[0] in cancelled:
            raise Cancelled()
        return next_frame(*args, **kwargs)

    tts.engine._acoustic_frame = cancellable_frame
    threading.Thread(target=read_input, daemon=True).start()

    import numpy as np

    while (job := jobs.get()) is not None:
        text, current[0] = job.get('text'), job.get('id')
        if not isinstance(text, str) or not 1 <= len(text) <= 500:
            raise ValueError('Invalid speech text')
        try:
            for audio in tts.infer_stream(text, ref_audio=reference, denoise=True):
                if current[0] in cancelled:
                    break
                audio = np.asarray(audio, dtype=np.float32).reshape(-1)
                if not np.isfinite(audio).all():
                    raise ValueError('Nonfinite audio')
                for start in range(0, len(audio), 9600):
                    pcm = (np.clip(audio[start:start + 9600], -1, 1) * 32767).astype('<i2').tobytes()
                    if pcm:
                        emit({'type': 'audio', 'data': base64.b64encode(pcm).decode()})
        except Cancelled:
            pass
        cancelled.discard(current[0])
        emit({'type': 'done', 'id': current[0]})


def main():
    logging.disable(logging.CRITICAL)
    request = json.loads(sys.stdin.readline())
    settings = replace(Settings(), model_dir=Path(request['model_dir']), reference=Path(request['reference']))
    verify_d3(settings)
    from vieneu import Vieneu

    tts = Vieneu(backbone_repo=str(settings.model_dir), backend='onnx',
                 onnx_dir=str(settings.model_dir / 'onnx_update'), device='cpu',
                 dtype='float32', precision='fp32', threads=4)
    if getattr(tts.engine, 'sess_codec_step', None) is None:
        raise RuntimeError('True streaming decoder is unavailable')
    reference = str(settings.reference)
    tts.encode_reference(reference)
    # One throwaway sentence pays the first-inference cost before a customer does.
    # It also finishes lazy imports before the stdin reader thread starts.
    for _ in tts.infer_stream(WARMUP_TEXT, ref_audio=reference, denoise=True):
        pass
    emit({'type': 'ready'})
    serve(tts, reference, sys.stdin)


if __name__ == '__main__':
    try:
        main()
    except TtsUnavailable as exc:
        emit({'type': 'error', 'code': str(exc)})
        sys.exit(1)
    except Exception:
        emit({'type': 'error', 'code': 'TTS_RUNTIME_FAILED'})
        sys.exit(1)
