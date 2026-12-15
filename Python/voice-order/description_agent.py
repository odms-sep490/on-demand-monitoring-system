"""Local AI worker: conversation, speech, landing chat, reports and geo search."""
import json
import os
import re
import secrets
from pathlib import Path

from fastapi import FastAPI, Header, HTTPException, Request
from pydantic import BaseModel, Field


app = FastAPI(title='OnDemand AI Worker')
from inspection_report import router as inspection_report_router
app.include_router(inspection_report_router)

from conversation_agent import TurnInput, converse

@app.get('/conversation/health')
def conversation_health():
    from speech_transcription import configured
    from voice_stt_engine import stt_health_summary
    return {'protocolVersion':1,'model':os.getenv('ORDER_AGENT_MODEL','qwen2.5:3b'),
            'asrConfigured':configured(),'sttEngine':stt_health_summary()}

@app.post('/conversation/transcribe')
async def conversation_transcribe(
    request: Request,
    x_internal_token: str = Header(default=''),
    x_voice_context: str = Header(default=''),
):
    token = os.getenv('DESCRIPTION_AI_TOKEN', '')
    if not token or not secrets.compare_digest(token, x_internal_token):
        raise HTTPException(401)
    from speech_transcription import transcribe
    data = await request.body()
    if not data or len(data) > 10 * 1024 * 1024:
        raise HTTPException(413)
    context_hint = None
    if x_voice_context:
        try:
            parsed = json.loads(x_voice_context)
            if isinstance(parsed, dict):
                context_hint = parsed
        except Exception:
            context_hint = None
    from starlette.concurrency import run_in_threadpool
    if context_hint is not None:
        return await run_in_threadpool(transcribe, data, request.headers.get('content-type', ''), context_hint)
    return await run_in_threadpool(transcribe, data, request.headers.get('content-type', ''))


from fastapi import WebSocket, WebSocketDisconnect
from fastapi.responses import StreamingResponse


@app.websocket('/conversation/ws/voice')
async def conversation_voice_ws(websocket: WebSocket):
    """
    Bidirectional WebSocket streaming voice endpoint:
      - Client sends JSON control frames: {"type":"config","contextHint":{...}},
        {"type":"end_of_speech","utteranceId":"..."}, {"type":"cancel"}
      - Client sends binary PCM16 16kHz mono audio chunks
      - Server emits: {"type":"ready"}, {"type":"partial_transcript",...},
        {"type":"final_transcript",...}, {"type":"cancelled"}, {"type":"error",...}
    """
    token = os.getenv('DESCRIPTION_AI_TOKEN', '')
    provided = websocket.headers.get('x-internal-token', '') or websocket.query_params.get('token', '')
    if not token or not secrets.compare_digest(token, provided):
        await websocket.close(code=4401)
        return
    await websocket.accept()
    from starlette.concurrency import run_in_threadpool
    import numpy as np
    from voice_stt_engine import get_persistent_stt_engine

    engine = get_persistent_stt_engine()
    pcm_chunks: list[bytes] = []
    context_hint: dict | None = None
    last_partial_bytes = 0
    await websocket.send_json({'type': 'ready', 'backend': 'faster_whisper', 'installed': engine.is_available()})

    try:
        while True:
            msg = await websocket.receive()
            if msg.get('type') == 'websocket.disconnect':
                break
            if msg.get('bytes') is not None:
                chunk = msg['bytes']
                if chunk:
                    pcm_chunks.append(chunk)
                    total_bytes = sum(len(c) for c in pcm_chunks)
                    # Emit partial transcript every ~0.8s (25,600 bytes of PCM16 16kHz) when engine is loaded
                    if engine.is_available() and engine.is_loaded() and (total_bytes - last_partial_bytes) >= 25600:
                        last_partial_bytes = total_bytes
                        pcm = np.frombuffer(b''.join(pcm_chunks), dtype=np.int16)
                        try:
                            res = await run_in_threadpool(engine.transcribe_pcm16, pcm, context_hint, False)
                            if res.text:
                                await websocket.send_json({
                                    'type': 'partial_transcript',
                                    'text': res.text,
                                    'latencyMs': res.latency_ms,
                                    'isFinal': False,
                                })
                        except Exception:
                            pass
            elif msg.get('text') is not None:
                try:
                    evt = json.loads(msg['text'])
                except Exception:
                    continue
                etype = evt.get('type')
                if etype == 'config':
                    ch = evt.get('contextHint')
                    context_hint = ch if isinstance(ch, dict) else None
                elif etype == 'cancel':
                    pcm_chunks.clear()
                    last_partial_bytes = 0
                    await websocket.send_json({'type': 'cancelled'})
                elif etype == 'end_of_speech':
                    utterance_id = str(evt.get('utteranceId') or '')
                    raw = b''.join(pcm_chunks)
                    pcm_chunks.clear()
                    last_partial_bytes = 0
                    if not raw:
                        await websocket.send_json({'type': 'final_transcript', 'utteranceId': utterance_id, 'text': '', 'isFinal': True})
                        continue
                    pcm = np.frombuffer(raw, dtype=np.int16)
                    try:
                        res = await run_in_threadpool(engine.transcribe_pcm16, pcm, context_hint, True)
                        await websocket.send_json({
                            'type': 'final_transcript',
                            'utteranceId': utterance_id,
                            'text': res.text,
                            'latencyMs': res.latency_ms,
                            'backend': res.backend,
                            'model': res.model,
                            'isFinal': True,
                        })
                    except Exception as exc:
                        await websocket.send_json({'type': 'error', 'utteranceId': utterance_id, 'code': 'STT_FAILED', 'message': str(exc)[:200]})
    except WebSocketDisconnect:
        return


from landing_assistant import LandingChatInput, answer as landing_answer


@app.post('/landing/chat')
def landing_chat(body: LandingChatInput, x_internal_token: str = Header(default='')):
    token = os.getenv('DESCRIPTION_AI_TOKEN', '')
    if not token or not secrets.compare_digest(token, x_internal_token):
        raise HTTPException(401)
    try:
        return landing_answer(body)
    except Exception:
        raise HTTPException(503, 'LANDING_ASSISTANT_UNAVAILABLE')


@app.post('/landing/chat/stream')
def landing_chat_stream(body: LandingChatInput, x_internal_token: str = Header(default='')):
    """Sentence-level SSE streaming endpoint for Landing Chatbot (reduces TTFA)."""
    token = os.getenv('DESCRIPTION_AI_TOKEN', '')
    if not token or not secrets.compare_digest(token, x_internal_token):
        raise HTTPException(401)

    def event_stream():
        try:
            result = landing_answer(body)
            reply = str(result.get('reply') or '').strip()
            sentences = [s.strip() for s in re.split(r'(?<=[.!?])\s+', reply) if s.strip()] or ([reply] if reply else [])
            for idx, sent in enumerate(sentences):
                yield f"data: {json.dumps({'type': 'sentence', 'index': idx, 'text': sent}, ensure_ascii=False)}\n\n"
            yield f"data: {json.dumps({'type': 'done', 'reply': reply, 'sources': result.get('sources', [])}, ensure_ascii=False)}\n\n"
        except Exception:
            yield f"data: {json.dumps({'type': 'error', 'code': 'LANDING_ASSISTANT_UNAVAILABLE'})}\n\n"

    return StreamingResponse(event_stream(), media_type='text/event-stream')


@app.post('/conversation/turn')
def conversation_endpoint(request: TurnInput, x_internal_token: str = Header(default='')):
    token = os.getenv('DESCRIPTION_AI_TOKEN', '')
    if not token or not secrets.compare_digest(token, x_internal_token):
        raise HTTPException(401)
    try:
        return converse(request)
    except HTTPException:
        raise
    except Exception:
        raise HTTPException(503, 'ORDER_AGENT_UNAVAILABLE')


class ConversationSpeech(BaseModel):
    text: str = Field(min_length=1, max_length=1500)

@app.post('/conversation/speech')
def conversation_speech(body: ConversationSpeech, x_internal_token: str = Header(default='')):
    import urllib.request
    from fastapi.responses import Response
    token = os.getenv('DESCRIPTION_AI_TOKEN', '')
    if not token or not secrets.compare_digest(token, x_internal_token):
        raise HTTPException(401)
    request = urllib.request.Request('http://localhost:8001/speech',
        json.dumps({'text': body.text}, ensure_ascii=False).encode('utf-8'),
        {'Content-Type':'application/json', 'X-Internal-Token':token})
    try:
        with urllib.request.urlopen(request, timeout=240) as response:
            return Response(response.read(), media_type='audio/wav')
    except Exception as error:
        raise HTTPException(503, 'TTS_UNAVAILABLE') from error


# ── Local HCMC GeoAI Endpoints (SQLite FTS5 + R-Tree) ─────────────────────────
_geo_service = None

def _get_geo_service():
    global _geo_service
    if _geo_service is None:
        import sys
        geo_services_dir = str(Path(__file__).resolve().parents[2] / 'mimi-ai' / 'geo' / 'services')
        if geo_services_dir not in sys.path:
            sys.path.insert(0, geo_services_dir)
        from hcmc_geo_service import HcmcGeoService
        _geo_service = HcmcGeoService()
    return _geo_service


@app.get('/geo/search')
def geo_search(q: str, district: str = '', category: str = '', limit: int = 5):
    try:
        svc = _get_geo_service()
        return svc.search(q, district_filter=district, category_filter=category, limit=max(1, min(limit, 15)))
    except FileNotFoundError as error:
        raise HTTPException(503, f'HCMC GeoDB unavailable: {error}') from error


@app.get('/geo/reverse')
def geo_reverse(latitude: float, longitude: float, radius_m: int = 250):
    try:
        svc = _get_geo_service()
        result = svc.reverse(latitude, longitude, radius_m=radius_m)
        if not result:
            raise HTTPException(404, 'No local HCMC place found near coordinates')
        return result
    except FileNotFoundError as error:
        raise HTTPException(503, f'HCMC GeoDB unavailable: {error}') from error


@app.get('/geo/boundary/{place_id}')
def geo_boundary(place_id: str):
    try:
        svc = _get_geo_service()
        row = svc._connect().execute(
            'SELECT place_id, official_name, category, latitude, longitude, bounding_box, geometry, geometry_type FROM places WHERE place_id = ?',
            (place_id,),
        ).fetchone()
        if not row:
            raise HTTPException(404, 'Place not found')
        return {
            'placeId': row['place_id'],
            'officialName': row['official_name'],
            'category': row['category'],
            'latitude': row['latitude'],
            'longitude': row['longitude'],
            'boundingBox': json.loads(row['bounding_box']) if row['bounding_box'] else None,
            'geometry': json.loads(row['geometry']) if row['geometry'] else None,
            'geometryType': row['geometry_type'],
        }
    except FileNotFoundError as error:
        raise HTTPException(503, f'HCMC GeoDB unavailable: {error}') from error


@app.get('/geo/stats')
def geo_stats():
    stats_path = Path(__file__).resolve().parents[2] / 'mimi-ai' / 'geo' / 'data' / 'processed' / 'geo_stats.json'
    if not stats_path.is_file():
        raise HTTPException(503, 'HCMC GeoDB stats unavailable')
    return json.loads(stats_path.read_text(encoding='utf-8'))

