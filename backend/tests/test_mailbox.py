import base64
import hashlib
import io
import json
import os
from uuid import uuid4

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from fastapi.testclient import TestClient
from PIL import Image
import pytest

from backend.mailbox import DAY, base64url, create_app, decode_radio_part, now_ms


PASSWORD = "valid-test-password"
SECRET = "fixture-enrollment-secret"


@pytest.fixture(params=("sqlite", "postgres"))
def storage(request, tmp_path):
    if request.param == "sqlite":
        yield {"database_path": tmp_path / "mailbox.db"}
        return
    url = os.getenv("VSENSE_TEST_POSTGRES_URL")
    if not url:
        pytest.skip("Set VSENSE_TEST_POSTGRES_URL to verify PostgreSQL.")
    import psycopg
    from psycopg import sql
    from psycopg.conninfo import make_conninfo

    schema = "vsense_test_" + uuid4().hex
    with psycopg.connect(url, autocommit=True) as connection:
        connection.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            yield {"database_url": make_conninfo(url, options=f"-c search_path={schema}")}
        finally:
            connection.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


def create_account(web, name, role):
    response = web.post("/v1/accounts", json={"username": name, "password": PASSWORD, "name": name,
                                              "role": role, "device": "fixture", "enrollment": SECRET})
    assert response.status_code == 201, response.text
    return {"Authorization": "Bearer " + response.json()["token"]}


def link(web, sender, guardian, guardian_name, **sharing):
    invite = web.post("/v1/invitations", headers=sender, json={"guardian": guardian_name, **sharing})
    assert invite.status_code == 201, invite.text
    code = {"code": invite.json()["code"]}
    accepted = web.post("/v1/invitations/accept", headers=guardian, json=code)
    assert accepted.status_code == 200, accepted.text
    assert web.post("/v1/invitations/accept", headers=guardian, json=code).status_code == 404
    return accepted.json()["id"]


def test_guardian_delivery_restarts_receipts_and_revocation(storage):
    with TestClient(create_app(**storage, enrollment_key=SECRET)) as web:
        sender = create_account(web, "blind-fixture", "BLIND")
        guardian = create_account(web, "guardian-fixture", "GUARDIAN")
        stranger = create_account(web, "another-fixture", "GUARDIAN")
        link_id = link(web, sender, guardian, "guardian-fixture", share_location=True)
        alert = {"id": str(uuid4()), "link_id": link_id, "kind": "SOS", "body": "Simulated alert.",
                 "sent_at": now_ms(), "location": {"latitude": 1.0, "longitude": 2.0, "captured_at": 123,
                                                   "accuracy_m": 5.0}}
        first = web.post("/v1/messages", headers=sender, json=alert)
        assert first.status_code == 200, first.text
        duplicate = web.post("/v1/messages", headers=sender, json=alert)
        assert duplicate.json() == first.json()
        assert web.get("/v1/inbox").status_code == 401
        assert not web.get("/v1/inbox", headers=stranger).json()["items"]

    with TestClient(create_app(**storage, enrollment_key=SECRET)) as web:
        inbox = web.get("/v1/inbox", headers=guardian).json()
        assert len(inbox["items"]) == 1
        assert inbox["items"][0]["location"]["latitude"] == 1.0
        assert inbox["items"][0]["acknowledged_at"] is None
        assert web.get("/v1/inbox", headers=guardian, params={"after": inbox["cursor"]}).json()["items"] == []
        path = f"{link_id}/{alert['id']}"
        assert web.get(f"/v1/inbox/{path}", headers=stranger).status_code == 404
        assert web.post(f"/v1/inbox/{path}/received", headers=guardian, json={}).status_code == 200
        assert web.post(f"/v1/inbox/{path}/acknowledged", headers=guardian, json={}).status_code == 200
        receipt = web.get(f"/v1/sent/{path}", headers=sender).json()
        assert receipt["accepted_at"] <= receipt["received_at"] <= receipt["acknowledged_at"]
        assert web.delete(f"/v1/links/{link_id}", headers=sender).status_code == 200
        assert web.get(f"/v1/inbox/{path}", headers=guardian).status_code == 404
        assert web.post("/v1/messages", headers=sender, json=alert).status_code == 403


def test_intended_invitee_and_per_recipient_location_consent(storage):
    with TestClient(create_app(**storage, enrollment_key=SECRET)) as web:
        sender = create_account(web, "sender-fixture", "BLIND")
        first = create_account(web, "first-fixture", "GUARDIAN")
        second = create_account(web, "second-fixture", "GUARDIAN")
        invited = web.post("/v1/invitations", headers=sender, json={"guardian": "first-fixture"}).json()
        code = {"code": invited["code"]}
        assert web.post("/v1/invitations/accept", headers=second, json=code).status_code == 404
        accepted = web.post("/v1/invitations/accept", headers=first, json=code).json()["id"]
        shared = link(web, sender, second, "second-fixture", share_location=True)
        alert = {"id": str(uuid4()), "kind": "SOS", "body": "Simulated alert.", "sent_at": now_ms(),
                 "location": {"latitude": 1, "longitude": 2, "captured_at": 123, "accuracy_m": 5}}
        for recipient in (accepted, shared):
            assert web.post("/v1/messages", headers=sender, json={**alert, "link_id": recipient}).status_code == 200
        assert web.get("/v1/inbox", headers=first).json()["items"][0]["location"] is None
        assert web.get("/v1/inbox", headers=second).json()["items"][0]["location"]["accuracy_m"] == 5
        assert web.delete("/v1/session", headers=first).status_code == 200
        assert web.get("/v1/inbox", headers=first).status_code == 401


def test_sos_text_survives_media_failure_and_snapshot_is_authorized(storage):
    with TestClient(create_app(**storage, enrollment_key=SECRET)) as web:
        sender = create_account(web, "sender-media", "BLIND")
        guardian = create_account(web, "guardian-media", "GUARDIAN")
        stranger = create_account(web, "stranger-media", "GUARDIAN")
        link_id = link(web, sender, guardian, "guardian-media", share_snapshot=True)
        message_id = str(uuid4())
        delivery = {"id": message_id, "link_id": link_id, "kind": "SOS", "body": "Synthetic alert.", "sent_at": now_ms()}
        assert web.post("/v1/messages", headers=sender, json=delivery).status_code == 200
        attachment = f"/v1/messages/{link_id}/{message_id}/snapshot"
        assert web.put(attachment, headers=sender, json={"jpeg": "not-an-image"}).status_code == 422
        page = web.get("/v1/inbox", headers=guardian).json()
        assert page["items"][0]["body"] == delivery["body"]
        assert not page["items"][0]["has_snapshot"]
        image = io.BytesIO()
        Image.new("RGB", (24, 24), "blue").save(image, "JPEG")
        jpeg = base64.b64encode(image.getvalue()).decode()
        assert web.put(attachment, headers=sender, json={"jpeg": jpeg}).status_code == 200
        after = web.get("/v1/inbox", headers=guardian, params={"after": page["cursor"]}).json()
        assert len(after["items"]) == 1 and after["items"][0]["id"] == message_id
        assert after["items"][0]["has_snapshot"]
        detail = f"/v1/inbox/{link_id}/{message_id}"
        assert web.get(detail, headers=guardian).json()["snapshot"] == jpeg
        assert web.get(detail, headers=stranger).status_code == 404


def radio_packet(grant, alert):
    key = AESGCM.generate_key(bit_length=256)
    nonce = os.urandom(12)
    public = serialization.load_der_public_key(decode_radio_part(grant["key"]))
    wrapped = public.encrypt(key, padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None))
    packet_id = hashlib.sha256(f"{alert['id']}/{alert['link_id']}".encode()).hexdigest()[:32]
    age = DAY if alert["kind"] == "SOS" else 7 * DAY
    header = base64url(json.dumps({"v": 1, "alg": "RSA-OAEP-256", "enc": "A256GCM", "id": packet_id,
                                   "type": f"guardian_{alert['kind'].lower()}", "kid": grant["kid"],
                                   "exp": (alert["sent_at"] + age) // 1000}).encode())
    payload = json.dumps({"grant": grant["grant"], "message": alert}).encode()
    encrypted = AESGCM(key).encrypt(nonce, payload, header.encode())
    return {"envelope": ".".join([header, *map(base64url, (wrapped, nonce, encrypted[:-16], encrypted[-16:]))])}


def test_radio_carrier_uploads_after_restart_without_sender_session_on_carrier(storage):
    with TestClient(create_app(**storage, enrollment_key=SECRET)) as web:
        sender = create_account(web, "blind-radio", "BLIND")
        guardian = create_account(web, "guardian-radio", "GUARDIAN")
        other = create_account(web, "other-radio", "GUARDIAN")
        link_id = link(web, sender, guardian, "guardian-radio")
        grant = web.get("/v1/radio/grant", headers=sender).json()
        assert grant["expires_at"] > now_ms()
        assert set(web.get("/v1/radio/key").json()) == {"key", "kid"}
        assert web.get("/v1/radio/grant", headers=guardian).status_code == 403
        alert = {"id": str(uuid4()), "link_id": link_id, "kind": "SOS", "body": "Synthetic radio alert.",
                 "sent_at": now_ms(), "location": {"latitude": 1, "longitude": 2, "captured_at": 123, "accuracy_m": 5}}
        packet = radio_packet(grant, alert)
        assert web.get("/v1/inbox", headers=guardian).json()["items"] == []
        assert "Synthetic" not in packet["envelope"]

    with TestClient(create_app(**storage, enrollment_key=SECRET)) as web:
        parts = packet["envelope"].split(".")
        tag = decode_radio_part(parts[-1])
        parts[-1] = base64url(bytes([tag[0] ^ 1]) + tag[1:])
        assert web.post("/v1/radio/messages", json={"envelope": ".".join(parts)}).status_code == 422
        expired = radio_packet(grant, {**alert, "sent_at": now_ms() - (DAY + 1000)})
        assert web.post("/v1/radio/messages", json=expired).status_code == 422
        assert web.get("/v1/inbox", headers=guardian).json()["items"] == []
        assert web.post("/v1/radio/messages", json=packet).json() == {"ok": True}
        assert web.post("/v1/radio/messages", json=packet).json() == {"ok": True}
        items = web.get("/v1/inbox", headers=guardian).json()["items"]
        assert len(items) == 1 and items[0]["body"] == alert["body"] and items[0]["location"] is None
        assert web.get("/v1/inbox", headers=other).json()["items"] == []
        receipt = web.get(f"/v1/sent/{link_id}/{alert['id']}", headers=sender).json()
        assert receipt["accepted_at"] and receipt["received_at"] is None
        assert web.delete(f"/v1/links/{link_id}", headers=sender).status_code == 200
        assert web.post("/v1/radio/messages", json=packet).status_code == 403
        assert web.delete("/v1/session", headers=sender).status_code == 200
        assert web.post("/v1/radio/messages", json=packet).status_code == 403
