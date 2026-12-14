"""Bounded, encrypted, device-owned scene inbox for the laptop Hub."""

import base64
import hashlib
import json
import threading
import time

from fastapi import HTTPException


class ReceivedScenes:
    MAX_FILES = 32
    TTL_SECONDS = 24 * 60 * 60

    def __init__(self, storage, process):
        self.storage = storage
        self.process = process
        self.wake = threading.Event()
        self.stopping = threading.Event()
        with storage.lock, storage.conn:
            storage.conn.execute("""CREATE TABLE IF NOT EXISTS received_scenes(
                id TEXT PRIMARY KEY, owner TEXT NOT NULL, created REAL NOT NULL, expires REAL NOT NULL,
                status TEXT NOT NULL, next_attempt REAL NOT NULL, attempts INTEGER NOT NULL,
                image TEXT NOT NULL, media_type TEXT NOT NULL, content_hash TEXT NOT NULL,
                prompt TEXT NOT NULL, offline_only INTEGER NOT NULL, size_bytes INTEGER NOT NULL,
                result TEXT, source TEXT, detail TEXT NOT NULL, task TEXT NOT NULL DEFAULT 'scene_description'
            )""")
            if not any(row["name"] == "task" for row in storage.conn.execute("PRAGMA table_info(received_scenes)")):
                storage.conn.execute("ALTER TABLE received_scenes ADD COLUMN task TEXT NOT NULL DEFAULT 'scene_description'")
            storage.conn.execute("UPDATE received_scenes SET status='WAITING', next_attempt=0 WHERE status='PROCESSING'")

    def seal(self, value):
        return self.storage.protector.protect(value)

    def open(self, value):
        return self.storage.protector.reveal(value)

    def accept(self, id, owner, image, media_type, prompt, offline_only, task="scene_description"):
        now = time.time()
        fingerprint = hashlib.sha256(image + json.dumps([prompt, offline_only]).encode()).hexdigest()
        with self.storage.lock, self.storage.conn:
            conn = self.storage.conn
            conn.execute("DELETE FROM received_scenes WHERE expires<=?", (now,))
            existing = conn.execute("SELECT * FROM received_scenes WHERE id=?", (id,)).fetchone()
            if existing:
                if existing["owner"] != owner or existing["content_hash"] != fingerprint or existing["task"] != task:
                    raise HTTPException(409, "This request ID is already in use.")
                return self.public(existing)
            if conn.execute("SELECT count(*) FROM received_scenes").fetchone()[0] >= self.MAX_FILES:
                raise HTTPException(507, "Received Files is full. Remove an older file on the Hub.")
            conn.execute("""INSERT INTO received_scenes (
                id, owner, created, expires, status, next_attempt, attempts, image, media_type,
                content_hash, prompt, offline_only, size_bytes, detail, task
            ) VALUES (?, ?, ?, ?, 'WAITING', 0, 0, ?, ?, ?, ?, ?, ?, ?, ?)""",
                (id, owner, now, now + self.TTL_SECONDS, self.seal(base64.b64encode(image).decode("ascii")),
                 media_type, fingerprint, self.seal(prompt), int(offline_only), len(image),
                 "Request received by the Hub.", task))
        self.wake.set()
        return self.read(id, owner)

    def public(self, row):
        return {**{field: row[field] for field in (
            "id", "created", "expires", "status", "size_bytes", "source", "detail", "task",
        )}, "text": self.open(row["result"]) if row["result"] else ""}

    def read(self, id, owner=None):
        with self.storage.lock:
            row = self.storage.conn.execute("SELECT * FROM received_scenes WHERE id=? AND expires>?",
                                            (id, time.time())).fetchone()
        if row is None or (owner is not None and row["owner"] != owner):
            raise HTTPException(404, "Received file is unavailable.")
        return self.public(row)

    def files(self):
        with self.storage.lock:
            rows = self.storage.conn.execute("""SELECT f.*,d.name AS device FROM received_scenes f
                JOIN devices d ON d.id=f.owner WHERE f.expires>? ORDER BY f.created DESC""", (time.time(),)).fetchall()
        return [{**self.public(row), "device": row["device"]} for row in rows]

    def image(self, id):
        with self.storage.lock:
            row = self.storage.conn.execute("SELECT image,media_type FROM received_scenes WHERE id=? AND expires>? AND size_bytes>0",
                                            (id, time.time())).fetchone()
        if row is None:
            raise HTTPException(404, "Received file is unavailable.")
        return base64.b64decode(self.open(row["image"])), row["media_type"]

    def remove(self, id, owner=None):
        with self.storage.lock, self.storage.conn:
            if owner is None:
                cursor = self.storage.conn.execute("DELETE FROM received_scenes WHERE id=?", (id,))
            else:
                cursor = self.storage.conn.execute("DELETE FROM received_scenes WHERE id=? AND owner=?", (id, owner))
        if not cursor.rowcount:
            raise HTTPException(404, "Received file is unavailable.")

    def revoke(self, owner):
        with self.storage.lock, self.storage.conn:
            self.storage.conn.execute("DELETE FROM received_scenes WHERE owner=?", (owner,))

    def work_once(self):
        now = time.time()
        with self.storage.lock, self.storage.conn:
            conn = self.storage.conn
            conn.execute("DELETE FROM received_scenes WHERE expires<=? OR owner IN (SELECT id FROM devices WHERE revoked=1)",
                         (now,))
            row = conn.execute("""SELECT * FROM received_scenes WHERE status='WAITING' AND next_attempt<=?
                ORDER BY next_attempt, created LIMIT 1""", (now,)).fetchone()
            if row is None:
                return False
            conn.execute("UPDATE received_scenes SET status='PROCESSING',detail=? WHERE id=?",
                         ("The Hub is processing this request.", row["id"]))
        try:
            result = self.process(row["id"], self.open(row["prompt"]), base64.b64decode(self.open(row["image"])),
                                  bool(row["offline_only"]), row["task"])
        except Exception:
            result = {"ok": False, "detail": "The Hub could not process this request. It will retry."}
        with self.storage.lock, self.storage.conn:
            conn = self.storage.conn
            if result["ok"]:
                conn.execute("""UPDATE received_scenes SET status='READY',result=?,source=?,detail=?
                    WHERE id=? AND status='PROCESSING'""",
                             (self.seal(result["text"]), result["source"], "Description ready.", row["id"]))
            else:
                attempts = row["attempts"] + 1
                conn.execute("""UPDATE received_scenes SET status='WAITING',attempts=?,next_attempt=?,detail=?
                    WHERE id=? AND status='PROCESSING'""",
                             (attempts, time.time() + min(120, 5 * 2 ** min(attempts, 5)), result["detail"], row["id"]))
        return True

    def can_process(self, id):
        with self.storage.lock:
            return self.storage.conn.execute("""SELECT 1 FROM received_scenes f JOIN devices d ON d.id=f.owner
                WHERE f.id=? AND f.expires>? AND d.revoked=0""", (id, time.time())).fetchone() is not None

    def run(self):
        while not self.stopping.is_set():
            if not self.work_once():
                self.wake.wait(1)
                self.wake.clear()
