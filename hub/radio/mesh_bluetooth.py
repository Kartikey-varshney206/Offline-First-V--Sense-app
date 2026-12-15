"""Expose the Hub exchange on paired Windows Bluetooth Classic RFCOMM."""

import argparse
import asyncio
import json
import struct
import uuid
from pathlib import Path

import httpx
from winrt.windows.devices.bluetooth.rfcomm import RfcommServiceId, RfcommServiceProvider
from winrt.windows.networking.sockets import SocketProtectionLevel, StreamSocketListener
from winrt.windows.storage.streams import DataReader, DataWriter

SERVICE = uuid.UUID("1d7b9848-c391-4db1-9f33-c2bcec771676")
MAX_FRAME = 1_390_000


async def read_exact(reader, length):
    if await reader.load_async(length) != length:
        raise EOFError("Bluetooth peer disconnected")
    data = bytearray(length)
    reader.read_bytes(data)
    return data


async def receive(reader):
    length, = struct.unpack(">I", await read_exact(reader, 4))
    if not 2 <= length <= MAX_FRAME:
        raise ValueError("Invalid exchange frame")
    data = json.loads(await read_exact(reader, length))
    if not isinstance(data, dict) or data.get("v") != 1:
        raise ValueError("Unsupported exchange frame")
    return data


async def send(writer, data):
    encoded = json.dumps(data, separators=(",", ":")).encode()
    if len(encoded) > MAX_FRAME:
        raise ValueError("Exchange frame exceeds limit")
    writer.write_bytes(struct.pack(">I", len(encoded)) + encoded)
    await writer.store_async()
    await writer.flush_async()


async def exchange(socket, client):
    reader = DataReader(socket.input_stream)
    writer = DataWriter(socket.output_stream)
    try:
        hello = await receive(reader)
        seen = hello.get("seen")
        if not isinstance(seen, list):
            raise ValueError("Missing peer inventory")
        seen = [item for item in seen[:64] if isinstance(item, str) and len(item) == 32]
        await send(writer, {"v": 1, "seen": []})
        incoming = await receive(reader)
        items = incoming.get("packets")
        if not isinstance(items, list) or len(items) > 4:
            raise ValueError("Invalid peer packet batch")
        valid = [item for item in items if isinstance(item, dict) and isinstance(item.get("jwe"), str)
                 and len(item["jwe"]) <= 320_000 and type(item.get("hops")) is int]
        response = await client.post("/radio/exchange", json={"packets": valid, "seen": seen})
        response.raise_for_status()
        packets = response.json()["packets"]
        await send(writer, {"v": 1, "packets": packets})
        print(f"Radio exchange completed. Offered to Hub: {len(valid)}. Returned: {len(packets)}.", flush=True)
    finally:
        reader.close()
        writer.close()


async def serve(port, state):
    token = (state / "mesh-bridge-token.txt").read_text(encoding="utf-8").strip()
    loop = asyncio.get_running_loop()
    locked = asyncio.Lock()
    async with httpx.AsyncClient(base_url=f"http://127.0.0.1:{port}", trust_env=False,
                                 headers={"X-VSense-Bridge": token}, timeout=12) as client:
        async def handle(socket):
            try:
                if locked.locked():
                    return
                async with locked:
                    await asyncio.wait_for(exchange(socket, client), timeout=45)
            except (ValueError, OSError, EOFError, TimeoutError, httpx.HTTPError) as exc:
                print(f"Bluetooth exchange ended: {type(exc).__name__}", flush=True)
            finally:
                socket.close()

        def connected(_listener, event):
            try:
                socket = event.socket
            except OSError as exc:
                code = getattr(exc, "winerror", None)
                if code in (995, -2147023901):
                    print("Windows canceled the Bluetooth connection before handing it to V-Sense. Waiting for the next attempt.",
                          flush=True)
                else:
                    print(f"Windows could not open the incoming Bluetooth socket (error {code}).", flush=True)
                return
            asyncio.run_coroutine_threadsafe(handle(socket), loop)

        provider = await RfcommServiceProvider.create_async(RfcommServiceId.from_uuid(SERVICE))
        if provider is None:
            raise RuntimeError("Windows could not allocate the V-Sense Bluetooth service")
        listener = StreamSocketListener()
        subscription = listener.add_connection_received(connected)
        try:
            await listener.bind_service_name_with_protection_level_async(
                provider.service_id.as_string(), SocketProtectionLevel.BLUETOOTH_ENCRYPTION_WITH_AUTHENTICATION
            )
            provider.start_advertising(listener)
            print("V-Sense Bluetooth bridge ready for paired devices.", flush=True)
            await asyncio.Future()
        finally:
            provider.stop_advertising()
            listener.remove_connection_received(subscription)
            listener.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765, help="Loopback Hub admin port")
    parser.add_argument("--state", type=Path, default=Path(__file__).resolve().parents[1] / "state")
    args = parser.parse_args()
    try:
        asyncio.run(serve(args.port, args.state))
    except KeyboardInterrupt:
        pass
