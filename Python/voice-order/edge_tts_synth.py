import asyncio
import sys
import edge_tts

VOICE = sys.argv[1] if len(sys.argv) > 1 else "vi-VN-HoaiMyNeural"
RATE = sys.argv[2] if len(sys.argv) > 2 else "+6%"


async def main() -> None:
    text = sys.stdin.buffer.read().decode("utf-8", errors="ignore").strip()
    if not text:
        return
    comm = edge_tts.Communicate(text, voice=VOICE, rate=RATE)
    async for chunk in comm.stream():
        if chunk.get("type") == "audio":
            sys.stdout.buffer.write(chunk["data"])
    sys.stdout.buffer.flush()


if __name__ == "__main__":
    asyncio.run(main())
