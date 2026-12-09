"""Barge-in must stop a sentence without replacing the loaded d3 process.

Run with the MiMi backend environment on PYTHONPATH, as scripts/start-mimi-d3-tts.ps1 does.
"""
import asyncio
import base64
import unittest

from mimi.config import Settings
from mimi_d3_voice import D3Voice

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
        voice = D3Voice(Settings())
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
