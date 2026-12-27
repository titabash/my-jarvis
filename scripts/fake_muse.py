"""A stand-in Muse for tests: Meta's own Noise responder and envelopes behind a local WebSocket.

Run through scripts/interop.sh. It checks what the app sends and exits 0 only if everything matched.
"""
import asyncio, base64, io, json, sys, wave

from websockets.asyncio.server import serve
from musegadget.link_client import MessageDecoder, encode_message
from musegadget.noise.envelope import (ApplicationResponse, BodyChunk, ServiceFrame, ServiceType,
                                       decode_service_frame, decode_service_request)
from musegadget.noise.framing import NoiseFrameDecoder, encode_noise_frames
from musegadget.noise.noise_xx import NoiseXXResponder
from musegadget.noise.transport import encode_response_envelope


async def main():
    result = asyncio.get_running_loop().create_future()

    async def muse(ws):
        try:
            assert ws.request.headers["Authorization"] == "Bearer vm-token"
            assert ws.request.path == "/v1/noise?vm_id=vm-1"
            responder = NoiseXXResponder()
            responder.initialize()
            await ws.send(responder.read_message1_and_write_message2(await ws.recv()))
            responder.read_message3(await ws.recv())
            out, into = responder.split()
            frames, messages, queue = NoiseFrameDecoder(), MessageDecoder(), []

            async def frame(service=ServiceType.SERVICE_GADGET):
                while True:
                    whole = frames.decode(into.decrypt_with_ad(b"", await ws.recv()))
                    if whole is not None:
                        request = decode_service_request(whole)
                        assert request.service == service, request.service
                        return decode_service_frame(request.payload)

            async def message():
                while not queue:
                    queue.extend(messages.feed((await frame()).value.data))
                return queue.pop(0)

            async def send(f):
                for chunk in encode_noise_frames(encode_response_envelope(f)):
                    await ws.send(out.encrypt_with_ad(b"", chunk))

            async def say(m):
                await send(ServiceFrame.body_chunk(stream, BodyChunk(data=encode_message(m))))

            opened = await frame()
            assert (opened.kind, opened.value.verb, opened.value.path, opened.value.end_body) == (
                "request", "POST", "/api/gadget/control", False)
            stream = opened.stream_id
            await send(ServiceFrame.response(stream, ApplicationResponse(status=200)))
            register = await message()
            assert register["method"] == "link.register" and register["params"]["node_id"] == "gadget-abcdef"
            await say({"type": "res", "id": register["id"], "ok": True})

            async def invoke(i, command, params=None):
                await say({"method": "link.invoke", "id": i, "command": command, "params": params or {}})

            await invoke("1", "echo", {"text": "こんにちは"})
            assert await message() == {"method": "link.result", "id": "1", "ok": True, "payload": {"text": "こんにちは"}}
            await invoke("2", "big")
            assert len((await message())["payload"]["data"]) == 200_000
            await invoke("3", "too_big")
            assert (await message())["ok"] is False
            await invoke("4", "crash")
            assert (await message()) == {"method": "link.result", "id": "4", "ok": False, "error": "command failed"}
            await invoke("5", "echo", {"text": "x" * 300_000})   # arrives in several chunks
            assert (await message())["id"] == "5"
            await invoke("voice", "voice")   # the app now asks by voice
            assert (await message())["ok"]
            daemon = ServiceType.SERVICE_DAEMON

            async def http(verb, path):
                f = await frame(daemon)
                assert (f.kind, f.value.verb, f.value.path) == ("request", verb, path), f
                headers = {h.key: h.value for h in f.value.headers}
                assert headers["x-app-id"] == "musegadget" and headers["x-request-id"]
                body, ended = f.value.body, f.value.end_body
                while not ended:
                    part = await frame(daemon)
                    assert (part.kind, part.stream_id) == ("body_chunk", f.stream_id)
                    body, ended = body + part.value.data, part.value.end_body
                return f.stream_id, body

            events, body = await http("POST", "/chat/subscribe")
            assert json.loads(body) == {}
            await send(ServiceFrame.response(events, ApplicationResponse(status=200)))
            posted, body = await http("POST", "/chat/stream")
            asked = json.loads(body)
            assert (asked["device_id"], asked["output_modality"]) == ("gadget-abcdef", "voice")
            with wave.open(io.BytesIO(base64.b64decode(asked["items"][0]["data_base64"]))) as w:
                assert (w.getframerate(), w.getnchannels(), w.getsampwidth(), w.getnframes()) == (16000, 1, 2, 48000)

            async def tell(event, **payload):
                line = json.dumps({"type": "event", "event": event, "payload": payload}, ensure_ascii=False).encode() + b"\n"
                for part in (line[:25], line[25:]):   # lines arrive in pieces
                    await send(ServiceFrame.body_chunk(events, BodyChunk(data=part)))

            await tell("delta.message_start", message_id="r1", reply_to_message_id="note")   # before the ack
            await send(ServiceFrame.response(posted, ApplicationResponse(
                status=200, body=json.dumps({"result": {"message_id": "note"}}).encode(), end_body=True)))
            await tell("message.assistant", message_id="x", reply_to_message_id="other", display_text="not yours")
            await tell("delta.text_append", message_id="r1", text="時計を")
            await tell("delta.message_done", message_id="r1", display_text="時計を開きます")
            tts, _ = await http("GET", "/api/voice/tts-stream?message_id=r1")
            await send(ServiceFrame.response(tts, ApplicationResponse(status=404, end_body=True)))
            tts, _ = await http("GET", "/voice/tts-stream?message_id=r1")
            await send(ServiceFrame.response(tts, ApplicationResponse(status=200, body=b"mp3-")))
            await send(ServiceFrame.body_chunk(tts, BodyChunk(data=b"data", end_body=True)))
            await tell("task.status", task_id="t", status="completed", reply_to_message_id="note")
            closed = await frame(daemon)
            assert (closed.kind, closed.stream_id) == ("reset", events)

            await invoke("6", "slow")
            await invoke("7", "never")   # still waiting when the Muse removes the device
            await asyncio.sleep(0.3)
            await say({"type": "evt", "event": "link.unpaired"})
            await ws.wait_closed()
            result.set_result(None)
        except BaseException as e:
            if not result.done():
                result.set_exception(e)
            raise

    async with serve(muse, "127.0.0.1", 0) as server:
        print(server.sockets[0].getsockname()[1], flush=True)
        await asyncio.wait_for(result, 60)
    print("fake Muse: everything matched", file=sys.stderr)


asyncio.run(main())
