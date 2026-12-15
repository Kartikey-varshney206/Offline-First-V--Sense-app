import base64
import json
import secrets
import time
import uuid

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from test_hub import cloud_model, setup
from inference import blue_image
from radio_mesh import OAEP, TTL, decode, encode, header
from server import ModelCreate


def seal_scene(capsule, jpg, *, expires=None, task="scene_description", offline_only=True):
    request = uuid.uuid4().hex
    recipient = uuid.uuid4().hex
    reply_key, key = secrets.token_bytes(32), secrets.token_bytes(32)
    protected = encode(json.dumps({
        "v": 1, "alg": "RSA-OAEP-256", "enc": "A256GCM", "type": "scene",
        "id": request, "kid": capsule["hub"], "exp": expires or int(time.time()) + TTL,
    }).encode())
    body = {
        "ticket": capsule["ticket"], "return": recipient, "reply_key": encode(reply_key),
        "prompt": "Describe the blue shape.", "task": task, "offline_only": offline_only,
    }
    if jpg is not None:
        body["image"] = base64.b64encode(jpg).decode()
    data = json.dumps(body).encode()
    wrapped = serialization.load_der_public_key(decode(capsule["pk"])).encrypt(key, OAEP)
    nonce = secrets.token_bytes(12)
    encrypted = AESGCM(key).encrypt(nonce, data, protected.encode())
    jwe = ".".join((protected, encode(wrapped), encode(nonce), encode(encrypted[:-16]), encode(encrypted[-16:])))
    return {"jwe": jwe, "hops": 0}, request, recipient, reply_key


def carried(packet):
    return {"jwe": packet["jwe"], "hops": packet["hops"] + 1}


def test_routerless_round_trip_and_access_controls(setup):
    admin, device, hub = setup
    assert device.post("/radio/exchange", json={}).status_code == 404
    assert device.post("/api/v1/received", json={}).status_code == 404
    assert admin.post("/radio/exchange", json={}).status_code == 401
    headers = {"X-VSense-Bridge": hub.mesh.bridge_token}
    enrollment = admin.post("/admin/mesh/enroll", json={"name": "Offline test phone"})
    assert enrollment.status_code == 200
    capsule = json.loads(decode(enrollment.json()["enrollment"]))
    jpg = blue_image()
    packet, request, recipient, reply_key = seal_scene(capsule, jpg)
    assert "Describe" not in packet["jwe"] and capsule["ticket"] not in packet["jwe"]
    relay_a = carried(packet)
    relay_b = carried(relay_a)
    assert relay_b["jwe"] == packet["jwe"] and relay_b["hops"] == 2

    expired, *_ = seal_scene(capsule, jpg, expires=int(time.time()) - 1)
    unauthorized, *_ = seal_scene({**capsule, "ticket": "wrong"}, jpg)
    assert admin.post("/radio/exchange", headers=headers, json={
        "packets": [packet, carried(expired), carried(unauthorized), relay_b],
    }).json() == {"packets": []}
    files = admin.get("/admin/received").json()
    assert len(files) == 1 and files[0]["device"] == "Offline test phone"
    assert admin.get(f"/admin/received/{files[0]['id']}/image").content == jpg

    # A powered-off Hub simply cannot accept a handoff. After the carrier reaches it,
    # a delayed executor result can be collected in a separate radio encounter.
    assert admin.post("/radio/exchange", headers=headers, json={"packets": [relay_a, relay_b]}).json() == {"packets": []}
    calls = []

    def process(id, prompt, image, offline_only, task):
        calls.append((id, prompt, image, offline_only, task))
        return {"ok": True, "source": "LOCAL_HUB", "text": "A blue shape is visible."}

    hub.received.process = process
    assert hub.received.work_once()
    assert calls == [(files[0]["id"], "Describe the blue shape.", jpg, True, "scene_description")]
    assert not hub.received.work_once()
    reply, = admin.post("/radio/exchange", headers=headers, json={}).json()["packets"]
    returned = carried(carried(reply))
    fields, info = header(returned["jwe"])
    assert info["kid"] == recipient and returned["hops"] == 2
    aad, wrapped, nonce, ciphertext, tag = fields
    assert wrapped == ""
    response = json.loads(AESGCM(reply_key).decrypt(decode(nonce), decode(ciphertext) + decode(tag), aad.encode()))
    assert response == {"request": request, "text": "A blue shape is visible.", "source": "LOCAL_HUB"}
    assert admin.post("/radio/exchange", headers=headers, json={"seen": [info["id"]]}).json() == {"packets": []}

    assert admin.delete(f"/admin/received/{files[0]['id']}").status_code == 200
    unavailable, = admin.post("/radio/exchange", headers=headers, json={"packets": [relay_b]}).json()["packets"]
    (aad, _, nonce, ciphertext, tag), _ = header(unavailable["jwe"])
    response = json.loads(AESGCM(reply_key).decrypt(decode(nonce), decode(ciphertext) + decode(tag), aad.encode()))
    assert response == {"request": request, "text": "The Hub no longer has this scene. Please ask for a new description.",
                        "source": "LOCAL_HUB"}
    assert admin.get("/admin/received").json() == []

    owner, = hub.storage.devices()
    assert admin.delete(f"/admin/devices/{owner['id']}").status_code == 200
    assert admin.get("/admin/received").json() == []
    assert admin.post("/radio/exchange", headers=headers, json={"packets": [relay_b]}).json() == {"packets": []}


def test_setup_code_pairs_https_and_carries_a_text_request(setup):
    admin, device, hub = setup
    hub.device_host = "192.168.1.10"
    enrollment = admin.post("/admin/mesh/enroll", json={"name": "Configured test phone"})
    capsule = json.loads(decode(enrollment.json()["enrollment"]))
    assert capsule["v"] == 2
    assert capsule["https"]["endpoint"] == "https://192.168.1.10:8766"
    device.headers["Authorization"] = "Bearer " + capsule["https"]["token"]
    assert device.get("/api/v1/capabilities").status_code == 200

    packet, *_ = seal_scene(capsule, None, task="general_chat")
    headers = {"X-VSense-Bridge": hub.mesh.bridge_token}
    admin.post("/radio/exchange", headers=headers, json={"packets": [carried(packet)]}).raise_for_status()
    file, = admin.get("/admin/received").json()
    assert file["task"] == "general_chat" and file["size_bytes"] == 0
    assert admin.get(f"/admin/received/{file['id']}/image").status_code == 404
    assert admin.delete("/admin/devices/" + capsule["https"]["device"]).status_code == 200
    assert device.get("/api/v1/capabilities").status_code == 401


@pytest.mark.parametrize("task,offline_only,failures,providers", [
    ("scene_description", False, set(), ["nvidia"]),
    ("vqa", False, {"nvidia"}, ["nvidia", "custom"]),
    ("vqa", False, {"nvidia", "custom"}, ["nvidia", "custom", "local"]),
    ("ocr", True, set(), ["local"]),
])
def test_radio_vision_provider_order(setup, monkeypatch, task, offline_only, failures, providers):
    admin, _, hub = setup
    local = hub.create_model(ModelCreate(name="moondream:latest", provider="local", runtime="ollama_vision", tasks=[task]))
    nvidia = cloud_model(hub, tasks=[task], provider="nvidia", base="https://integrate.api.nvidia.com/v1",
                         runtime="openai_chat", images=True)
    groq = cloud_model(hub, tasks=[task], provider="custom", base="https://api.groq.com/openai/v1",
                       runtime="openai_chat", images=True)
    for model in (local, nvidia, groq):
        model.update(status="READY", active=True)
        hub.storage.put_model(model)
    admin.put("/admin/policy", json={"policy": "AUTO"}).raise_for_status()
    calls = []

    def run(model, requested_task, _prompt, image, _key, allow_cloud, **timing):
        assert requested_task == task and image == blue_image()
        assert allow_cloud is not offline_only
        calls.append(model["provider"])
        assert timing == ({"read_timeout": 8.} if model["id"] in (nvidia["id"], groq["id"]) else {})
        if model["provider"] in failures:
            raise OSError("Simulated provider outage")
        source = "LOCAL_HUB" if model["provider"] == "local" else "CLOUD_VIA_HUB"
        return {"ok": True, "text": "A blue image.", "source": source}

    monkeypatch.setattr(hub.executors, "run", run)
    enrollment = admin.post("/admin/mesh/enroll", json={"name": "Radio vision test"}).json()["enrollment"]
    packet, request, _, key = seal_scene(json.loads(decode(enrollment)), blue_image(), task=task, offline_only=offline_only)
    headers = {"X-VSense-Bridge": hub.mesh.bridge_token}
    admin.post("/radio/exchange", headers=headers, json={"packets": [carried(packet)]}).raise_for_status()
    assert hub.received.work_once()
    assert calls == providers
    reply, = admin.post("/radio/exchange", headers=headers, json={}).json()["packets"]
    (aad, _, nonce, ciphertext, tag), _ = header(reply["jwe"])
    body = json.loads(AESGCM(key).decrypt(decode(nonce), decode(ciphertext) + decode(tag), aad.encode()))
    assert body["request"] == request
    assert body["source"] == ("LOCAL_HUB" if providers[-1] == "local" else "CLOUD_VIA_HUB")
