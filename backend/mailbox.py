"""Authenticated Guardian mailbox. Serve through HTTPS with access logging disabled."""

from collections import OrderedDict
from contextlib import contextmanager
from dataclasses import dataclass
import base64
import binascii
import hashlib
import hmac
import io
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
from threading import Lock
import time
from typing import Literal
from uuid import UUID

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.exceptions import InvalidTag
from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from PIL import Image, UnidentifiedImageError
from pydantic import BaseModel, Field


DAY = 86_400_000
SCHEMA = Path(__file__).with_name("mailbox_schema.sql").read_text(encoding="utf-8")


def now_ms():
    return time.time_ns() // 1_000_000


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def password_hash(password, salt):
    return hashlib.scrypt(password.encode(), salt=salt, n=32768, r=8, p=1, maxmem=64 << 20).hex()


class MailboxDB:
    def __init__(self, url, path):
        self.url = url
        self.path = Path(path)

    @contextmanager
    def connect(self):
        if self.url:
            import psycopg
            from psycopg.rows import dict_row

            with psycopg.connect(self.url, row_factory=dict_row) as connection:
                yield lambda sql, args=(): connection.execute(sql.replace("?", "%s"), args)
        else:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            connection = sqlite3.connect(self.path, timeout=10)
            connection.row_factory = sqlite3.Row
            connection.execute("PRAGMA foreign_keys=ON")
            try:
                with connection:
                    yield connection.execute
            finally:
                connection.close()

    def migrate(self):
        with self.connect() as execute:
            for statement in SCHEMA.split(";"):
                if statement.strip():
                    execute(statement)


class AbuseLimit:
    def __init__(self):
        self.entries = OrderedDict()
        self.lock = Lock()

    def check(self, key, maximum):
        minute = int(time.monotonic() // 60)
        with self.lock:
            previous, count = self.entries.pop(key, (minute, 0))
            count = count + 1 if previous == minute else 1
            self.entries[key] = (minute, count)
            if len(self.entries) > 4096:
                self.entries.popitem(last=False)
            if count > maximum:
                raise HTTPException(429, "Too many requests. Try again shortly.")


class Credentials(BaseModel):
    username: str = Field(pattern=r"^[a-z0-9][a-z0-9_.-]{2,31}$")
    password: str = Field(min_length=12, max_length=128)
    device: str = Field(min_length=1, max_length=80)


class Registration(Credentials):
    name: str = Field(min_length=1, max_length=80)
    role: Literal["BLIND", "GUARDIAN"]
    enrollment: str = Field(max_length=256)


class Invitation(BaseModel):
    guardian: str = Field(pattern=r"^[a-z0-9][a-z0-9_.-]{2,31}$")
    share_location: bool = False
    share_snapshot: bool = False


class InviteCode(BaseModel):
    code: str = Field(min_length=24, max_length=80)


class Location(BaseModel):
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)
    captured_at: int = Field(ge=0)
    accuracy_m: float = Field(ge=0, le=100_000)


class Message(BaseModel):
    id: UUID
    link_id: UUID
    kind: Literal["MESSAGE", "SOS"]
    body: str = Field(min_length=1, max_length=2000)
    sent_at: int = Field(ge=0)
    location: Location | None = None


class Snapshot(BaseModel):
    jpeg: str = Field(min_length=4, max_length=24_000)


class RadioEnvelope(BaseModel):
    envelope: str = Field(min_length=100, max_length=24_000)


def base64url(value):
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")


def decode_radio_part(part):
    if not re.fullmatch(r"[A-Za-z0-9_-]+", part):
        raise ValueError("Invalid radio encoding")
    return base64.b64decode(part + "=" * (-len(part) % 4), altchars=b"-_", validate=True)


class MailboxRadioKey:
    def __init__(self, private_key):
        self.key = serialization.load_pem_private_key(private_key.encode(), password=None)
        self.grant_key = hashlib.sha256(b"vsense-mailbox-radio-grant-v1\0" + private_key.encode()).digest()
        public = self.key.public_key().public_bytes(serialization.Encoding.DER,
                                                  serialization.PublicFormat.SubjectPublicKeyInfo)
        self.public = {"kid": hashlib.sha256(public).hexdigest()[:32], "key": base64url(public)}

    def grant(self, token_hash):
        return f"{token_hash}.{hmac.digest(self.grant_key, token_hash.encode(), 'sha256').hex()}"

    def open(self, envelope):
        header, wrapped, nonce, ciphertext, tag = envelope.split(".")
        meta = json.loads(decode_radio_part(header))
        wrapped, nonce, ciphertext, tag = map(decode_radio_part, (wrapped, nonce, ciphertext, tag))
        if (not isinstance(meta, dict) or len(header) > 512 or len(nonce) != 12 or len(tag) != 16 or
                meta.get("kid") != self.public["kid"] or meta.get("v") != 1 or
                meta.get("alg") != "RSA-OAEP-256" or meta.get("enc") != "A256GCM" or
                meta.get("type") not in ("guardian_sos", "guardian_message") or
                type(meta.get("exp")) is not int or meta["exp"] <= now_ms() // 1000):
            raise ValueError("Invalid radio header")
        key = self.key.decrypt(wrapped, padding.OAEP(mgf=padding.MGF1(hashes.SHA256()),
                                                      algorithm=hashes.SHA256(), label=None))
        if len(key) != 32:
            raise ValueError("Invalid radio key")
        data = json.loads(AESGCM(key).decrypt(nonce, ciphertext + tag, header.encode()))
        if not isinstance(data, dict) or not isinstance(data.get("grant"), str):
            raise ValueError("Invalid radio payload")
        grant = data["grant"]
        token_hash = grant.partition(".")[0]
        if not re.fullmatch(r"[0-9a-f]{64}", token_hash) or not grant.isascii() or not hmac.compare_digest(grant, self.grant(token_hash)):
            raise ValueError("Invalid radio grant")
        body = Message.model_validate(data.get("message"))
        packet_id = digest(f"{body.id}/{body.link_id.hex}")[:32]
        if (meta.get("id") != packet_id or meta["type"] != f"guardian_{body.kind.lower()}" or
                meta["exp"] != (body.sent_at + (DAY if body.kind == "SOS" else 7 * DAY)) // 1000):
            raise ValueError("Radio metadata mismatch")
        return token_hash, body


@dataclass(frozen=True)
class Identity:
    id: str
    role: str
    token_hash: str
    expires: int


def public_account(account):
    return {key: account[key] for key in ("id", "username", "name", "role")}


def public_link(link):
    result = {key: link[key] for key in ("id", "blind_id", "guardian_id", "state", "peer", "peer_name")}
    result["share_location"] = bool(link["share_location"])
    result["share_snapshot"] = bool(link["share_snapshot"])
    return result


def public_message(row, include_snapshot=False):
    result = {key: row[key] for key in (
        "id", "link_id", "sequence", "kind", "body", "sent_at", "accepted_at",
        "expires_at", "received_at", "acknowledged_at",
    )}
    result["location"] = json.loads(row["location"]) if row["location"] else None
    result["has_snapshot"] = bool(row["snapshot"])
    if include_snapshot:
        result["snapshot"] = row["snapshot"]
    return result


def message_sequence(execute):
    # One transactional counter makes cursor order agree with commit order on PostgreSQL.
    return execute("UPDATE mailbox_sequence SET value=value+1 WHERE id=1 RETURNING value").fetchone()["value"]


def create_app(database_url=None, database_path=None, enrollment_key=None):
    db = MailboxDB(database_url or os.getenv("VSENSE_MAILBOX_DATABASE_URL"),
                   database_path or os.getenv("VSENSE_MAILBOX_DB_PATH", "backend/state/mailbox.sqlite3"))
    enrollment = enrollment_key if enrollment_key is not None else os.getenv("VSENSE_MAILBOX_ENROLLMENT")
    db.migrate()
    limits = AbuseLimit()
    radio_key = None
    key_lock = Lock()
    app = FastAPI(title="V-Sense Guardian mailbox", version="1", docs_url=None, redoc_url=None)

    def mailbox_radio_key():
        nonlocal radio_key
        with key_lock:
            if radio_key is None:
                with db.connect() as execute:
                    row = execute("SELECT private_key FROM mailbox_radio_key WHERE id=1").fetchone()
                    if row is None:
                        generated = rsa.generate_private_key(public_exponent=65537, key_size=2048)
                        pem = generated.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                                      serialization.NoEncryption()).decode("ascii")
                        execute("INSERT INTO mailbox_radio_key VALUES(1,?) ON CONFLICT(id) DO NOTHING", (pem,))
                        row = execute("SELECT private_key FROM mailbox_radio_key WHERE id=1").fetchone()
                radio_key = MailboxRadioKey(row["private_key"])
            return radio_key

    @app.exception_handler(RequestValidationError)
    async def invalid_request(_request, _error):
        return JSONResponse({"detail": "Check the information you entered."}, status_code=422,
                            headers={"Cache-Control": "no-store"})

    @app.middleware("http")
    async def protected_responses(request: Request, call_next):
        if request.method in {"POST", "PUT"}:
            length = request.headers.get("content-length", "")
            if not length.isdigit() or int(length) > 32_000:
                return JSONResponse({"detail": "Request size limit exceeded."}, status_code=413)
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        return response

    @app.get("/v1/health")
    def health():
        with db.connect() as execute:
            execute("SELECT value FROM mailbox_sequence WHERE id=1").fetchone()
        return {"ok": True}

    def identity(authorization: str = Header(default="")):
        if not authorization.startswith("Bearer ") or not 30 <= len(authorization) <= 100:
            raise HTTPException(401, "Sign in to your Guardian mailbox.")
        token = digest(authorization[7:])
        with db.connect() as execute:
            row = execute(
                "SELECT a.id, a.role, s.expires FROM mailbox_sessions s JOIN mailbox_accounts a ON a.id=s.account_id "
                "WHERE s.token_hash=? AND s.expires>?", (token, now_ms()),
            ).fetchone()
        if row is None:
            raise HTTPException(401, "Session expired. Sign in again.")
        return Identity(row["id"], row["role"], token, row["expires"])

    def session(execute, account, device):
        token = secrets.token_urlsafe(32)
        execute("INSERT INTO mailbox_sessions VALUES(?, ?, ?, ?)",
                (digest(token), account["id"], device, now_ms() + 30 * DAY))
        return {"token": token, "account": public_account(account)}

    @app.post("/v1/accounts", status_code=201)
    def register(body: Registration, request: Request):
        limits.check(("registration", request.client.host), 10)
        if not enrollment or not hmac.compare_digest(digest(body.enrollment), digest(enrollment)):
            raise HTTPException(403, "A valid pilot enrollment code is required.")
        if not body.name.strip():
            raise HTTPException(422, "Enter a display name.")
        salt = secrets.token_bytes(16)
        account = {"id": secrets.token_hex(16), "username": body.username, "name": body.name.strip(), "role": body.role}
        with db.connect() as execute:
            inserted = execute(
                "INSERT INTO mailbox_accounts VALUES(?, ?, ?, ?, ?) ON CONFLICT(username) DO NOTHING",
                (*account.values(), salt.hex() + ":" + password_hash(body.password, salt)),
            )
            if not inserted.rowcount:
                raise HTTPException(409, "That username is already registered.")
            return session(execute, account, body.device)

    @app.post("/v1/sessions")
    def login(body: Credentials, request: Request):
        limits.check(("login-address", request.client.host), 30)
        limits.check(("login-user", body.username), 8)
        with db.connect() as execute:
            account = execute("SELECT * FROM mailbox_accounts WHERE username=?", (body.username,)).fetchone()
            salt, expected = account["password_hash"].split(":") if account else ("00" * 16, "00" * 32)
            supplied = password_hash(body.password, bytes.fromhex(salt))
            if account is None or not hmac.compare_digest(expected, supplied):
                raise HTTPException(401, "Incorrect username or password.")
            return session(execute, account, body.device)

    @app.delete("/v1/session")
    def logout(me: Identity = Depends(identity)):
        with db.connect() as execute:
            execute("DELETE FROM mailbox_sessions WHERE token_hash=?", (me.token_hash,))
        return {"ok": True}

    @app.get("/v1/links")
    def links(me: Identity = Depends(identity)):
        if me.role == "BLIND":
            own, peer = "blind_id", "guardian_id"
        else:
            own, peer = "guardian_id", "blind_id"
        with db.connect() as execute:
            rows = execute(
                f"SELECT l.*, a.username AS peer,a.name AS peer_name FROM mailbox_links l "
                f"JOIN mailbox_accounts a ON a.id=l.{peer} WHERE l.{own}=? AND l.state='ACTIVE' ORDER BY a.name,l.id",
                (me.id,),
            ).fetchall()
        return {"links": [public_link(row) for row in rows]}

    @app.post("/v1/invitations", status_code=201)
    def invite(body: Invitation, me: Identity = Depends(identity)):
        if me.role != "BLIND":
            raise HTTPException(403, "Only a sender can invite a guardian.")
        limits.check(("invite", me.id), 15)
        code = secrets.token_urlsafe(24)
        expires = now_ms() + 15 * 60_000
        with db.connect() as execute:
            message_sequence(execute)
            guardian = execute("SELECT id FROM mailbox_accounts WHERE username=? AND role='GUARDIAN'",
                               (body.guardian,)).fetchone()
            if guardian is None:
                raise HTTPException(404, "Guardian account was not found.")
            prior = execute("SELECT id FROM mailbox_links WHERE blind_id=? AND guardian_id=? AND state='ACTIVE'",
                            (me.id, guardian["id"])).fetchone()
            if prior:
                raise HTTPException(409, "This guardian is already linked.")
            execute("UPDATE mailbox_links SET state='REVOKED',invite_hash=NULL "
                    "WHERE blind_id=? AND guardian_id=? AND state='PENDING'", (me.id, guardian["id"]))
            execute("INSERT INTO mailbox_links VALUES(?, ?, ?, 'PENDING', ?, ?, ?, ?)",
                    (secrets.token_hex(16), me.id, guardian["id"], digest(code), expires,
                     int(body.share_location), int(body.share_snapshot)))
        return {"code": code, "expires_at": expires}

    @app.post("/v1/invitations/accept")
    def accept(body: InviteCode, me: Identity = Depends(identity)):
        with db.connect() as execute:
            message_sequence(execute)
            row = execute(
                "UPDATE mailbox_links SET state='ACTIVE',invite_hash=NULL WHERE invite_hash=? AND guardian_id=? "
                "AND state='PENDING' AND invite_expires>? RETURNING id", (digest(body.code), me.id, now_ms()),
            ).fetchone()
            if row is None:
                raise HTTPException(404, "Invitation expired or belongs to another account.")
            return {"id": row["id"]}

    @app.delete("/v1/links/{link_id}")
    def revoke(link_id: str, me: Identity = Depends(identity)):
        with db.connect() as execute:
            message_sequence(execute)
            changed = execute("UPDATE mailbox_links SET state='REVOKED',invite_hash=NULL WHERE id=? "
                              "AND (blind_id=? OR guardian_id=?) AND state!='REVOKED'", (link_id, me.id, me.id))
            if not changed.rowcount:
                raise HTTPException(404, "Guardian link was not found.")
        return {"ok": True}

    def accept_message(body: Message, sender_id: str):
        key = (str(body.id), body.link_id.hex)
        moment = now_ms()
        expires = body.sent_at + (DAY if body.kind == "SOS" else 7 * DAY)
        if not body.body.strip() or body.sent_at > moment + 300_000 or expires <= moment:
            raise HTTPException(422, "Message is empty, expired or has an invalid timestamp.")
        with db.connect() as execute:
            sequence = message_sequence(execute)
            link = execute("SELECT * FROM mailbox_links WHERE id=? AND blind_id=? AND state='ACTIVE'",
                           (key[1], sender_id)).fetchone()
            if link is None:
                raise HTTPException(403, "Recipient is no longer linked.")
            location = (body.location.model_dump_json() if body.kind == "SOS" and body.location
                        and link["share_location"] and body.location.captured_at <= moment + 300_000 else None)
            execute(
                "INSERT INTO mailbox_messages(id,link_id,sequence,kind,body,sent_at,accepted_at,expires_at,location) "
                "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(id,link_id) DO NOTHING",
                (*key, sequence, body.kind, body.body.strip(), body.sent_at, moment, expires, location),
            )
            return public_message(execute("SELECT * FROM mailbox_messages WHERE id=? AND link_id=?", key).fetchone())

    @app.post("/v1/messages")
    def send(body: Message, me: Identity = Depends(identity)):
        return accept_message(body, me.id)

    @app.get("/v1/radio/key")
    def radio_public_key(request: Request):
        limits.check(("radio-key", request.client.host), 120)
        return mailbox_radio_key().public

    @app.get("/v1/radio/grant")
    def radio_grant(me: Identity = Depends(identity)):
        if me.role != "BLIND":
            raise HTTPException(403, "Only a sender can prepare Guardian alerts.")
        key = mailbox_radio_key()
        return {**key.public, "grant": key.grant(me.token_hash), "expires_at": me.expires}

    @app.post("/v1/radio/messages")
    def radio_send(packet: RadioEnvelope, request: Request):
        limits.check(("radio-ingress", request.client.host), 60)
        try:
            token_hash, body = mailbox_radio_key().open(packet.envelope)
        except (ValueError, TypeError, RecursionError, InvalidTag):
            raise HTTPException(422, "Invalid or expired radio alert.") from None
        with db.connect() as execute:
            session_row = execute(
                "SELECT a.id FROM mailbox_sessions s JOIN mailbox_accounts a ON a.id=s.account_id "
                "WHERE s.token_hash=? AND s.expires>? AND a.role='BLIND'", (token_hash, now_ms()),
            ).fetchone()
        if session_row is None:
            raise HTTPException(403, "Radio alert authorization expired or was revoked.")
        accept_message(body, session_row["id"])
        return {"ok": True}

    @app.put("/v1/messages/{link_id}/{message_id}/snapshot")
    def attach(link_id: str, message_id: str, body: Snapshot, me: Identity = Depends(identity)):
        try:
            decoded = base64.b64decode(body.jpeg, validate=True)
        except (ValueError, binascii.Error):
            raise HTTPException(422, "Invalid JPEG attachment.") from None
        if len(decoded) > 16_000 or not decoded.startswith(b"\xff\xd8\xff") or not decoded.endswith(b"\xff\xd9"):
            raise HTTPException(422, "Invalid JPEG attachment.")
        try:
            with Image.open(io.BytesIO(decoded), formats=["JPEG"]) as image:
                if image.width > 1600 or image.height > 1600:
                    raise ValueError("Image dimensions exceed limit.")
                image.verify()
        except (UnidentifiedImageError, Image.DecompressionBombError, OSError, ValueError):
            raise HTTPException(422, "Invalid JPEG attachment.") from None
        with db.connect() as execute:
            sequence = message_sequence(execute)
            changed = execute(
                "UPDATE mailbox_messages SET snapshot=?,sequence=? WHERE id=? AND link_id=? AND expires_at>? "
                "AND kind='SOS' AND EXISTS(SELECT 1 FROM mailbox_links l WHERE l.id=link_id "
                "AND l.blind_id=? AND l.state='ACTIVE' AND l.share_snapshot=1)",
                (body.jpeg, sequence, message_id, link_id, now_ms(), me.id),
            )
            if not changed.rowcount:
                raise HTTPException(403, "Snapshot sharing is unavailable for this alert.")
        return {"ok": True}

    @app.get("/v1/inbox")
    def inbox(after: int = Query(default=0, ge=0, le=2**63-1), me: Identity = Depends(identity)):
        with db.connect() as execute:
            rows = execute(
                "SELECT m.* FROM mailbox_messages m JOIN mailbox_links l ON l.id=m.link_id "
                "WHERE l.guardian_id=? AND l.state='ACTIVE' AND m.sequence>? AND m.expires_at>? "
                "ORDER BY m.sequence LIMIT 51", (me.id, after, now_ms()),
            ).fetchall()
        page = rows[:50]
        return {"items": [public_message(row) for row in page],
                "cursor": page[-1]["sequence"] if page else after, "more": len(rows) > len(page)}

    @app.get("/v1/inbox/{link_id}/{message_id}")
    def detail(link_id: str, message_id: str, me: Identity = Depends(identity)):
        with db.connect() as execute:
            row = execute(
                "SELECT m.* FROM mailbox_messages m JOIN mailbox_links l ON l.id=m.link_id "
                "WHERE l.guardian_id=? AND l.state='ACTIVE' AND m.link_id=? AND m.id=? AND m.expires_at>?",
                (me.id, link_id, message_id, now_ms()),
            ).fetchone()
            if row is None:
                raise HTTPException(404, "Alert is unavailable.")
            return public_message(row, include_snapshot=True)

    @app.post("/v1/inbox/{link_id}/{message_id}/{action}")
    def acknowledge(link_id: str, message_id: str, action: Literal["received", "acknowledged"],
                    me: Identity = Depends(identity)):
        moment = now_ms()
        with db.connect() as execute:
            changed = execute(
                "UPDATE mailbox_messages SET received_at=COALESCE(received_at,?),"
                "acknowledged_at=CASE WHEN ?='acknowledged' THEN COALESCE(acknowledged_at,?) ELSE acknowledged_at END "
                "WHERE id=? AND link_id=? AND expires_at>? AND EXISTS(SELECT 1 FROM mailbox_links l "
                "WHERE l.id=link_id AND l.guardian_id=? AND l.state='ACTIVE')",
                (moment, action, moment, message_id, link_id, moment, me.id),
            )
            if not changed.rowcount:
                raise HTTPException(404, "Alert is unavailable.")
        return {"ok": True}

    @app.get("/v1/sent/{link_id}/{message_id}")
    def receipt(link_id: str, message_id: str, me: Identity = Depends(identity)):
        with db.connect() as execute:
            row = execute(
                "SELECT m.* FROM mailbox_messages m JOIN mailbox_links l ON l.id=m.link_id "
                "WHERE l.blind_id=? AND m.link_id=? AND m.id=?", (me.id, link_id, message_id),
            ).fetchone()
            if row is None:
                raise HTTPException(404, "Message was not found.")
            return {key: row[key] for key in ("accepted_at", "received_at", "acknowledged_at", "expires_at")}

    return app
