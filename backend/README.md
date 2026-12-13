# Guardian relay fixture

This Phase 1A baseline imports the prototype's in-memory HTTP relay for synthetic tests. The authenticated Guardian mailbox is planned for Phase 1C.

With the Python environment described in the [Hub setup](../hub/README.md), run from the repository root.

```powershell
python -m pytest backend/tests -q
python -m uvicorn backend.relay:app --host 127.0.0.1 --port 8000
```

For a USB test, connect the dedicated test phone and use `adb -s <test-device-serial> reverse tcp:8000 tcp:8000`. Set its relay URL to `http://127.0.0.1:8000` and use synthetic profiles and messages. Restarting the service clears the inbox and presence. The fixture has no account authentication or durable storage.
