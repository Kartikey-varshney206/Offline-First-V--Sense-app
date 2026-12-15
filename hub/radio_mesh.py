"""Routerless store-and-forward scene gateway.

Only the local Bluetooth bridge calls exchange. Phone packets use compact JWE
with RSA-OAEP-256/A256GCM on ingress and a per-request A256GCM key on return.
"""

import base64
import hashlib
import json
import secrets
import time
import uuid

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from inference import image_bytes

MAX_PACKET = 320_000
MAX_HOPS = 6
TTL = 2 * 60 * 60
OAEP = padding.OAEP(mgf=padding.MGF1(hashes.SHA256()), algorithm=hashes.SHA256(), label=None)


def encode(data):
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")


def decode(value):
    return base64.b64decode(value + "=" * (-len(value) % 4), altchars=b"-_", validate=True)


def header(jwe):
    if not isinstance(jwe, str) or len(jwe) > MAX_PACKET:
        raise ValueError("Packet exceeds size limit")
    fields = jwe.split(".")
    if len(fields) != 5 or len(fields[0]) > 1400:
        raise ValueError("Invalid JWE packet")
    value = json.loads(decode(fields[0]))
    if (value["enc"] != "A256GCM" or value["v"] != 1 or value["type"] not in ("scene", "description")
            or uuid.UUID(value["id"]).hex != value["id"] or uuid.UUID(value["kid"]).hex != value["kid"]
            or type(value["exp"]) is not int):
        raise ValueError("Invalid JWE header")
    return fields, value


def encrypt_reply(id, recipient, expires, key, content):
    aad = encode(json.dumps({"alg": "dir", "enc": "A256GCM", "v": 1, "type": "description",
                             "id": id, "kid": recipient, "exp": expires}, separators=(",", ":")).encode())
    nonce = secrets.token_bytes(12)
    combined = AESGCM(key).encrypt(nonce, json.dumps(content, separators=(",", ":")).encode(), aad.encode())
    return ".".join((aad, "", encode(nonce), encode(combined[:-16]), encode(combined[-16:])))


class RadioMesh:
    def __init__(self, storage, received):
        self.storage = storage
        self.received = received
        with storage.lock, storage.conn:
            pem = storage.get("mesh_private_key")
            if pem:
                self.private = serialization.load_pem_private_key(storage.protector.reveal(pem).encode(), None)
            else:
                self.private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
                private_pem = self.private.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                                         serialization.NoEncryption()).decode()
                storage.set("mesh_private_key", storage.protector.protect(private_pem))
            self.public = self.private.public_key().public_bytes(serialization.Encoding.DER,
                                                                serialization.PublicFormat.SubjectPublicKeyInfo)
            self.id = hashlib.sha256(self.public).hexdigest()[:32]
            storage.conn.executescript("""
                CREATE TABLE IF NOT EXISTS mesh_enrollments(hash TEXT PRIMARY KEY, owner TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS mesh_requests(
                    id TEXT PRIMARY KEY, owner TEXT NOT NULL, recipient TEXT NOT NULL, expires INTEGER NOT NULL,
                    reply_key TEXT NOT NULL, reply TEXT
                );
            """)
        token_path = storage.state / "mesh-bridge-token.txt"
        if not token_path.exists():
            token_path.write_text(secrets.token_urlsafe(32), encoding="utf-8")
            token_path.chmod(0o600)
        self.bridge_token = token_path.read_text(encoding="utf-8").strip()

    def enroll(self, name, endpoint=None, pin=None, policy=None, mailbox=None):
        token = secrets.token_urlsafe(28)
        owner = uuid.uuid4().hex
        https_token = secrets.token_urlsafe(32) if endpoint and pin else None
        now = time.time()
        with self.storage.lock, self.storage.conn:
            self.storage.conn.execute("INSERT INTO devices VALUES(?, ?, ?, ?, ?, 0)",
                                      (owner, name, hashlib.sha256(https_token.encode()).hexdigest() if https_token
                                       else secrets.token_hex(32), now, now))
            self.storage.conn.execute("INSERT INTO mesh_enrollments VALUES(?, ?)",
                                      (hashlib.sha256(token.encode()).hexdigest(), owner))
        capsule = {"v": 1, "hub": self.id, "pk": encode(self.public), "ticket": token}
        if https_token:
            capsule.update(v=2, https={"endpoint": endpoint, "pin": pin, "device": owner,
                                      "token": https_token, "policy": policy})
            if mailbox:
                capsule["mailbox"] = mailbox
        return encode(json.dumps(capsule, separators=(",", ":")).encode())

    def accept(self, packet, now):
        wire = packet["jwe"]
        hops = packet["hops"]
        if type(hops) is not int or not 1 <= hops <= MAX_HOPS:
            return
        fields, info = header(wire)
        if (info["type"] != "scene" or info["kid"] != self.id or info["alg"] != "RSA-OAEP-256"
                or not now < info["exp"] <= now + TTL + 60):
            return
        with self.storage.lock:
            if self.storage.conn.execute("SELECT 1 FROM mesh_requests WHERE id=?", (info["id"],)).fetchone():
                return
        aad, wrapped, nonce, cipher, tag = fields
        key = self.private.decrypt(decode(wrapped), OAEP)
        if len(key) != 32 or len(decode(nonce)) != 12 or len(decode(tag)) != 16:
            raise ValueError("Invalid scene authentication parameters")
        body = json.loads(AESGCM(key).decrypt(decode(nonce), decode(cipher) + decode(tag), aad.encode()))
        ticket = hashlib.sha256(body["ticket"].encode()).hexdigest()
        recipient = uuid.UUID(body["return"]).hex
        reply_key = decode(body["reply_key"])
        if (len(reply_key) != 32 or not isinstance(body["prompt"], str) or not 1 <= len(body["prompt"]) <= 8000
                or type(body["offline_only"]) is not bool):
            raise ValueError("Invalid scene reply parameters")
        task = body.get("task", "scene_description")
        if task not in ("scene_description", "vqa", "ocr", "general_chat"):
            raise ValueError("Unknown radio request")
        image = image_bytes(body.get("image"))
        if (image is None) != (task == "general_chat"):
            raise ValueError("Image does not match the radio request")
        with self.storage.lock:
            conn = self.storage.conn
            if conn.execute("SELECT 1 FROM mesh_requests WHERE id=?", (info["id"],)).fetchone():
                return
            enrolled = conn.execute("""SELECT d.id FROM mesh_enrollments e JOIN devices d ON d.id=e.owner
                WHERE e.hash=? AND d.revoked=0""", (ticket,)).fetchone()
            if enrolled is None:
                return
            owner = enrolled["id"]
            conn.execute("""INSERT OR IGNORE INTO mesh_requests(id,owner,recipient,expires,reply_key)
                VALUES(?,?,?,?,?)""", (info["id"], owner, recipient, info["exp"],
                                        self.storage.protector.protect(encode(reply_key))))
            try:
                media_type = "text/plain" if image is None else ("image/png" if image.startswith(b"\x89PNG") else "image/jpeg")
                self.received.accept(str(uuid.UUID(info["id"])), owner, image or b"", media_type,
                                     body["prompt"], body["offline_only"], task)
            except Exception:
                conn.execute("DELETE FROM mesh_requests WHERE id=?", (info["id"],))
                conn.commit()
                raise
            conn.execute("UPDATE devices SET last_seen=? WHERE id=?", (now, owner))
            conn.commit()

    def exchange(self, packets, seen=()):
        now = int(time.time())
        with self.storage.lock, self.storage.conn:
            self.storage.conn.execute("""DELETE FROM mesh_requests WHERE expires<=? OR owner IN
                (SELECT id FROM devices WHERE revoked=1)""", (now,))
        for packet in packets[:4]:
            try:
                self.accept(packet, now)
            except (ValueError, InvalidTag, KeyError, TypeError, OSError):
                continue
            except Exception as exc:
                from fastapi import HTTPException
                if not isinstance(exc, HTTPException):
                    raise
        with self.storage.lock, self.storage.conn:
            rows = self.storage.conn.execute("SELECT * FROM mesh_requests ORDER BY expires").fetchall()
            replies = []
            for row in rows:
                reply_id = uuid.uuid5(uuid.NAMESPACE_OID, row["id"] + ":description").hex
                if reply_id in seen:
                    continue
                result = self.storage.conn.execute("SELECT status, result, source FROM received_scenes WHERE id=?",
                                                   (str(uuid.UUID(row["id"])),)).fetchone()
                if result is not None and result["status"] != "READY":
                    continue
                wire = row["reply"] if result is not None else None
                if wire is None:
                    text, source = ("The Hub no longer has this scene. Please ask for a new description.", "LOCAL_HUB") if result is None else (
                        self.received.open(result["result"]), result["source"])
                    wire = encrypt_reply(reply_id, row["recipient"], row["expires"],
                                         decode(self.storage.protector.reveal(row["reply_key"])),
                                         {"request": row["id"], "text": text, "source": source})
                    if result is not None:
                        self.storage.conn.execute("UPDATE mesh_requests SET reply=? WHERE id=?", (wire, row["id"]))
                replies.append({"jwe": wire, "hops": 0})
                if len(replies) >= 4:
                    break
            return replies
