"""Parent side of the d3 process: one sentence at a time, cancel without reloading."""
import asyncio
import base64
import itertools
import os
from pathlib import Path

from mimi.config import ROOT
from mimi.tts import SpeechSynthesizer, TtsUnavailable
from mimi.worker import ModelWorker


class D3Voice(SpeechSynthesizer):
    def __init__(self, settings):
        super().__init__(settings)
        self.jobs = itertools.count(1)
        self.worker = ModelWorker('mimi_d3_speech_process', {
            'model_dir': str(settings.model_dir.resolve()),
            'reference': str(settings.reference.resolve())}, TtsUnavailable, {
            'HF_HUB_OFFLINE': '1', 'HF_HOME': str(ROOT / '.cache' / 'huggingface'),
            'HF_HUB_DISABLE_TELEMETRY': '1',
            'PYTHONPATH': os.pathsep.join((str(Path(__file__).resolve().parent), str(ROOT)))})

    async def speak(self, text, on_pcm, cancelled: asyncio.Event):
        """Send PCM for ``text`` to ``on_pcm``. Setting ``cancelled`` stops the sentence.

        Never cancel the task running this to interrupt speech: that leaves the pipe
        mid-reply and the process has to be replaced, which reloads the model.
        """
        async with self.lock:
            if cancelled.is_set():
                return
            try:
                await self.worker.start()
                job = next(self.jobs)
                await self.worker.write({'id': job, 'text': text})
                stop = asyncio.create_task(cancelled.wait())
                told = False
                try:
                    while True:
                        reply = asyncio.create_task(self.worker.read())
                        if not told:
                            await asyncio.wait((reply, stop), return_when=asyncio.FIRST_COMPLETED)
                            if cancelled.is_set():
                                await self.worker.write({'cancel': job})
                                told = True
                        item = await reply
                        if item.get('type') == 'done':
                            return
                        if item.get('type') != 'audio':
                            raise TtsUnavailable('TTS_INVALID_AUDIO')
                        if not told:
                            on_pcm(base64.b64decode(item['data'], validate=True))
                finally:
                    stop.cancel()
            except BaseException:
                await self.worker.close()
                raise
