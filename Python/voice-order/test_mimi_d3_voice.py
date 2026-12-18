"""Barge-in must stop a sentence without replacing the loaded d3 process.

Only the parent-side cancellation protocol is under test.
"""
import asyncio
import base64
import unittest

import importlib.util
from pathlib import Path
import sys
from types import SimpleNamespace
from unittest.mock import patch


def load_voice():
    if importlib.util.find_spec('mimi') is not None:
        from mimi.config import Settings
        from mimi_d3_voice import D3Voice
        return D3Voice(Settings())

    # The optional MiMi checkout supplies the base lock and worker constructor.
    # Keep these doubles local to this module load, even when tests share a process.
    class Synthesizer:
        def __init__(self, settings):
            self.lock = asyncio.Lock()

    root = Path(__file__).resolve().parent
    modules = {
        'mimi.config': SimpleNamespace(ROOT=root),
        'mimi.tts': SimpleNamespace(SpeechSynthesizer=Synthesizer, TtsUnavailable=RuntimeError),
        'mimi.worker': SimpleNamespace(ModelWorker=lambda *args: FakeProcess()),
    }
    spec = importlib.util.spec_from_file_location('voice_under_test', root / 'mimi_d3_voice.py')
    module = importlib.util.module_from_spec(spec)
    with patch.dict(sys.modules, modules):
        spec.loader.exec_module(module)
    return module.D3Voice(SimpleNamespace(model_dir=root, reference=root))


AUDIO = {'type': 'audio', 'data': base64.b64encode(b'\x01\x00').decode()}


class FakeProcess:
    """Emits audio until told to cancel, then finishes the job."""

    def __init__(self):
        self.written, self.closed, self.cancelled = [], 0, False

    async def start(self):
        pass

    async def write(self, value):
        self.written.append(value)
        self.cancelled = 'cancel' in value

    async def read(self):
        await asyncio.sleep(0.001)
        return {'type': 'done'} if self.cancelled else AUDIO

    async def close(self):
        self.closed += 1


class D3VoiceTest(unittest.IsolatedAsyncioTestCase):
    async def test_cancel_keeps_process_and_next_sentence_speaks(self):
        voice = load_voice()
        voice.worker = process = FakeProcess()

        for sentence in ('Câu thứ nhất.', 'Câu thứ hai.'):
            cancelled, heard = asyncio.Event(), []

            def on_pcm(chunk):
                heard.append(chunk)
                cancelled.set()

            await asyncio.wait_for(voice.speak(sentence, on_pcm, cancelled), 2)
            self.assertEqual(heard, [b'\x01\x00'])

        self.assertEqual(process.closed, 0)
        self.assertEqual([m['cancel'] for m in process.written if 'cancel' in m], [1, 2])


if __name__ == '__main__':
    unittest.main()
