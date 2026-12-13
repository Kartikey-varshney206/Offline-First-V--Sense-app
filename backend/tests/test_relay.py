from fastapi.testclient import TestClient

from backend import relay


def test_synthetic_alert_smoke(monkeypatch):
    monkeypatch.setattr(relay, "INBOX", {})
    monkeypatch.setattr(relay, "LAST_POLL", {})
    alert = {"id": "test-1", "to": "test-guardian", "time": 1000, "text": "Fixture alert"}

    with TestClient(relay.app) as client:
        assert client.get("/health").json()["ok"] is True
        for _ in range(2):
            assert client.post("/alerts", json=alert).json() == {"ok": True}
        assert client.get("/alerts", params={"to": "test-guardian"}).json() == [alert]
        assert client.get("/alerts", params={"to": "test-other"}).json() == []
