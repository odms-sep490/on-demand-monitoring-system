"""Serve the locally installed MiMi d3 voice through the order speech API."""

import asyncio
from contextlib import asynccontextmanager
from dataclasses import replace
import io
import os
import secrets
import unicodedata
import wave

from fastapi import FastAPI, Header, HTTPException
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel, Field

from mimi.config import Settings
from mimi.tts import TtsUnavailable
from mimi_d3_voice import D3Voice

settings = replace(Settings.load(), tts_enabled=True)
synth = D3Voice(settings)
common_phrases = (
    "MiMi nghe nè.",
    "Dạ, được ạ.",
    "Bạn muốn giám sát khu vực nào?",
    "Bạn muốn đặt lịch vào ngày nào?",
    "Bạn muốn thay đổi thông tin nào?",
    "MiMi đang kiểm tra thông tin nhé.",
)
voice_version = (str(settings.model_dir.resolve()), str(settings.reference.resolve()), "d3-onnx-cpu-fp32")
phrase_cache = {}
max_cached_bytes = 48000 * 2 * 15
# Keeps interrupted jobs referenced while the native process finishes stopping them.
jobs = set()


async def warm():
    async with synth.lock:
        await synth.warmup()


def phrase_key(text):
    normalized = " ".join(unicodedata.normalize("NFC", text).split())
    return (voice_version, normalized) if normalized in common_phrases else None


async def prewarm_phrases():
    for phrase in common_phrases:
        async for _ in read_speech(*start_speech(phrase)):
            pass


def run_in_background(coroutine):
    task = asyncio.create_task(coroutine)
    jobs.add(task)
    task.add_done_callback(jobs.discard)
    return task


@asynccontextmanager
async def lifespan(_app):
    if synth.ready:
        run_in_background(warm())
        if os.getenv("MIMI_D3_PREWARM_PHRASES") == "1":
            run_in_background(prewarm_phrases())
    try:
        yield
    finally:
        for task in list(jobs):
            task.cancel()
        await asyncio.gather(*jobs, return_exceptions=True)
        await synth.close()


app = FastAPI(lifespan=lifespan)


class Speech(BaseModel):
    text: str = Field(min_length=1, max_length=500)


@app.get("/health")
def health():
    return {"status": "ready" if synth.ready else "missing_assets",
            "provider": "mimi-d3", "voice": "mimi", "loaded": synth.worker.loaded}


def check_speech_access(x_internal_token):
    token = os.getenv("DESCRIPTION_AI_TOKEN", "")
    if not token or not secrets.compare_digest(token.encode(), x_internal_token.encode()):
        raise HTTPException(401)
    if not synth.ready:
        raise HTTPException(503, "MIMI_D3_MISSING_ASSETS")


def start_speech(text):
    """Start one sentence. The queue ends with None, or with the error that stopped it."""
    chunks = asyncio.Queue()
    cancelled = asyncio.Event()
    key = phrase_key(text)
    if key is not None and key in phrase_cache:
        chunks.put_nowait(phrase_cache[key])
        chunks.put_nowait(None)
        return chunks, cancelled

    async def produce():
        collected = bytearray()
        cacheable = key is not None

        def emit(chunk):
            nonlocal cacheable
            if cacheable and len(collected) + len(chunk) <= max_cached_bytes:
                collected.extend(chunk)
            else:
                cacheable = False
            chunks.put_nowait(chunk)

        try:
            await synth.speak(text, emit, cancelled)
        except Exception as error:
            chunks.put_nowait(error)
            if not synth.worker.loaded:
                run_in_background(warm())  # reload now, not on the customer's next sentence
        else:
            if cacheable and collected and not cancelled.is_set():
                phrase_cache[key] = bytes(collected)
            chunks.put_nowait(None)

    run_in_background(produce())
    return chunks, cancelled


async def read_speech(chunks, cancelled):
    try:
        while (chunk := await chunks.get()) is not None:
            if isinstance(chunk, Exception):
                raise chunk
            yield chunk
    finally:
        # Reached on completion and on client disconnect (barge-in).
        cancelled.set()


@app.post("/speech/pcm")
async def speech_pcm(body: Speech, x_internal_token: str = Header(default="")):
    check_speech_access(x_internal_token)
    return StreamingResponse(read_speech(*start_speech(body.text)),
                             media_type="application/octet-stream")


@app.post("/speech")
async def speech(body: Speech, x_internal_token: str = Header(default="")):
    check_speech_access(x_internal_token)
    pcm = bytearray()

    try:
        async for chunk in read_speech(*start_speech(body.text)):
            pcm.extend(chunk)
    except TtsUnavailable as error:
        raise HTTPException(503, str(error)) from error

    output = io.BytesIO()
    with wave.open(output, "wb") as wav:
        wav.setparams((1, 2, 48000, 0, "NONE", "not compressed"))
        wav.writeframes(pcm)
    return Response(output.getvalue(), media_type="audio/wav")
