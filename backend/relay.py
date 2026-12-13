"""
V-Sense demo relay (ONLINE path until the full FastAPI + PostgreSQL backend exists).

Run from the workspace root with the Hub Python dependencies installed:
    python -m uvicorn backend.relay:app --host 127.0.0.1 --port 8000
For a connected test phone, use ADB reverse and a loopback relay URL.

DEMO ONLY: no authentication, plain HTTP, in-memory storage. Do not expose to the internet.
"""
import time
from typing import Any, Dict, List

from fastapi import FastAPI, Query

app = FastAPI(title="V-Sense demo relay")
INBOX: Dict[str, List[Dict[str, Any]]] = {}
MAX_PER_GUARDIAN = 100
PRESENCE_SECONDS = 20
LAST_POLL: Dict[str, float] = {}


@app.get("/health")
def health():
    return {"ok": True, "time": int(time.time() * 1000)}


@app.post("/alerts")
def post_alert(alert: Dict[str, Any]):
    to = str(alert.get("to", ""))
    if not to:
        return {"ok": False, "error": "missing 'to'"}
    box = INBOX.setdefault(to, [])
    if not any(a.get("id") == alert.get("id") for a in box):  # idempotent by id
        box.append(alert)
        del box[:-MAX_PER_GUARDIAN]
    return {"ok": True}


@app.get("/alerts")
def get_alerts(to: str, since: int = 0):
    now = time.monotonic()
    for guardian, seen in tuple(LAST_POLL.items()):
        if now - seen >= PRESENCE_SECONDS:
            LAST_POLL.pop(guardian, None)
    if 0 < len(to) <= 128 and (to in LAST_POLL or len(LAST_POLL) < 1024):
        LAST_POLL[to] = now
    return [a for a in INBOX.get(to, []) if int(a.get("time", 0)) > since]


@app.get("/presence")
def presence(guardian: List[str] = Query(max_length=32)):
    now = time.monotonic()
    return {"online": [gid for gid in guardian if now - LAST_POLL.get(gid, float("-inf")) < PRESENCE_SECONDS]}
