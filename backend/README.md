# Guardian mailbox

The Phase 1C service accepts authenticated Guardian accounts, one-use invitations, messages, SOS alerts and receipts over HTTPS. Run the service independently of the laptop AI Hub.

## Laptop Wi-Fi pilot

From the repository root with the Hub Python environment installed:

```powershell
$ip = (Get-NetIPConfiguration -InterfaceAlias 'Wi-Fi').IPv4Address.IPAddress
.\.venv\Scripts\python.exe -m backend.start_pilot --host $ip
```

Read `backend/state/connection.txt` on the laptop for the HTTPS address and SHA-256 pin. Read `backend/state/enrollment-code.txt` when you need to create an account. The pin secures the phone-to-laptop connection. Keep the enrollment code, database and signing key private. If the laptop address changes, use the new endpoint and pin. The service uses port 8767, and the AI Hub keeps its separate endpoints.

The launcher uses PostgreSQL when `VSENSE_MAILBOX_DATABASE_URL` or the ignored `backend/state/postgres-url.txt` provides a connection URL. Install `backend/requirements-postgres.txt` for that mode. Without a URL it uses a durable SQLite database for local fixtures and pilots. Keep the dedicated PostgreSQL port on laptop loopback. The mailbox API is the only service phones should reach.

## Hosted service

Set `VSENSE_MAILBOX_DATABASE_URL` to the dedicated PostgreSQL connection URL and use a browser-trusted HTTPS certificate on the sign-in endpoint. Set a strong private `VSENSE_MAILBOX_ENROLLMENT` to enable pilot registration. Keep backend startup, database credentials, proxy configuration, backups and firewall policy on the approved host. Use `backend.mailbox:create_app` as an ASGI factory, put it behind HTTPS, disable access logs containing private URLs, and keep the database listener private.

The hosted service accepts encrypted SOS and messages carried by nearby V-Sense phones. Keep the `mailbox_radio_key` table in database backups. It contains the private decryption key. Restoring the same key preserves the ability to accept alerts already in transit. The radio endpoint requires `cryptography`, which is included in the Hub Python environment. See [relay setup and acceptance tests](../docs/guardian-radio.md).

[Android pilot walkthrough](../docs/guardian-pilot.md)

## Synthetic legacy relay

The in-memory HTTP relay supports the Phase 1A synthetic tests. Use the authenticated mailbox for the online pilot.

With the Python environment described in the [Hub setup](../hub/README.md), run from the repository root.

```powershell
python -m pytest backend/tests -q
python -m uvicorn backend.relay:app --host 127.0.0.1 --port 8000
```

For a USB test, connect the dedicated test phone and use `adb -s <test-device-serial> reverse tcp:8000 tcp:8000`. Set its relay URL to `http://127.0.0.1:8000` and use synthetic profiles and messages. Restarting the service clears the inbox and presence. The fixture has no account authentication or durable storage.
