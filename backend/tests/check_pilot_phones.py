"""Controlled two-phone HTTPS test. Uses standalone storage and synthetic accounts only."""

from argparse import ArgumentParser
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import hashlib
import json
import math
import os
from pathlib import Path
import secrets
import ssl
import subprocess
import sys
import tempfile
import time
from uuid import uuid4

import httpx


CLASS = "com.vsense.app.MailboxDeviceTest"
RUNNER = "com.vsense.app.pilot.test/androidx.test.runner.AndroidJUnitRunner"


@contextmanager
def isolated_database(config):
    if config is None:
        yield None
        return
    import psycopg
    from psycopg import sql
    from psycopg.conninfo import make_conninfo

    url = Path(config).read_text().strip()
    schema = "vsense_phone_test_" + secrets.token_hex(12)
    with psycopg.connect(url, autocommit=True) as connection:
        connection.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            yield make_conninfo(url, options=f"-c search_path={schema}")
        finally:
            connection.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


def start_server(host, port, state, log, database_url):
    env = os.environ.copy()
    env.pop("VSENSE_MAILBOX_DATABASE_URL", None)
    env.pop("VSENSE_MAILBOX_ENROLLMENT", None)
    if database_url:
        env["VSENSE_MAILBOX_DATABASE_URL"] = database_url
    process = subprocess.Popen([sys.executable, "-m", "backend.start_pilot", "--host", host,
                                "--port", str(port), "--state", str(state)], stdout=log, stderr=log, env=env)
    try:
        for _ in range(80):
            if process.poll() is not None:
                raise RuntimeError("Fixture server exited.")
            cert = state / "mailbox-cert.pem"
            if cert.exists():
                verify = ssl.create_default_context(cafile=str(cert))
                url = f"https://{host}:{port}"
                try:
                    with httpx.Client(verify=verify, timeout=1, trust_env=False) as probe:
                        probe.get(url + "/v1/health").raise_for_status()
                    return process, httpx.Client(base_url=url + "/v1", verify=verify, timeout=10, trust_env=False)
                except httpx.TransportError:
                    pass
            time.sleep(.25)
        raise RuntimeError("Fixture server failed readiness.")
    except BaseException:
        process.terminate()
        process.wait(timeout=10)
        raise


def wait_for_handset(adb, serial, role, wait_seconds):
    if wait_seconds:
        deadline = time.monotonic() + wait_seconds
        print(f"Waiting for the {role} handset.", flush=True)
        while time.monotonic() < deadline:
            state = subprocess.run([adb, "-s", serial, "get-state"], capture_output=True, text=True, timeout=10)
            if state.returncode == 0 and state.stdout.strip() == "device":
                break
            time.sleep(2)
        else:
            raise RuntimeError(f"The {role} handset did not become available.")


def install_receiver(adb, serial, apk, test_apk):
    for artifact in (apk, test_apk):
        subprocess.run([adb, "-s", serial, "install", "-r", artifact], check=True, timeout=70)
    package = subprocess.check_output([adb, "-s", serial, "shell", "pm", "path", "com.vsense.app.pilot"], text=True)
    base = next(line.removeprefix("package:") for line in package.splitlines() if line.endswith("/base.apk"))
    actual = subprocess.check_output([adb, "-s", serial, "shell", "sha256sum", base], text=True).split()[0]
    with Path(apk).open("rb") as file:
        expected = hashlib.file_digest(file, "sha256").hexdigest()
    if actual != expected:
        raise RuntimeError("The installed Guardian APK does not match the test artifact.")
    print("Receiving handset APK installed and checksum-verified.", flush=True)


def wait_for_guardian_sign_in(database_url, username, watch):
    if not database_url:
        time.sleep(3)
        return
    import psycopg

    deadline = time.monotonic() + 25
    with psycopg.connect(database_url, autocommit=True) as connection:
        while time.monotonic() < deadline:
            if watch.done():
                watch.result()
            active = connection.execute(
                "SELECT count(*) FROM mailbox_sessions s JOIN mailbox_accounts a ON a.id=s.account_id WHERE a.username=%s",
                (username,),
            ).fetchone()[0]
            if active >= 2:  # The coordinator and the receiving Android installation.
                return
            time.sleep(.25)
    raise RuntimeError("Guardian handset did not sign in before the timing run.")


def instrument(adb, serial, name, role, password, endpoint, pin, stage, samples=12):
    args = [adb, "-s", serial, "shell", "am", "instrument", "-w", "-e", "class", CLASS]
    for key, value in {"endpoint": endpoint, "pin": pin, "username": name,
                       "role": role, "password": password, "stage": stage, "samples": str(samples)}.items():
        args.extend(["-e", "mailbox_" + key, value])
    result = subprocess.run([*args, RUNNER], capture_output=True, text=True, timeout=100)
    if result.returncode or "OK (1 test)" not in result.stdout or "AssumptionViolated" in result.stdout:
        diagnostics = [line for line in (result.stdout + result.stderr).splitlines() if
                       any(pattern in line for pattern in ("Exception:", "Error:", "FAILURES", "offline", "unauthorized", "not found"))]
        raise RuntimeError(f"{role} handset {stage} failed: " + " | ".join(diagnostics[-8:]))
    for line in result.stdout.splitlines():
        if "Guardian accessibility labels observed:" in line:
            print(line[line.index("Guardian accessibility labels observed:"):], flush=True)
    print(f"{role} handset {stage} passed.", flush=True)


def run_guardian_lifecycle(args, web, sender, guardian, link, guardian_name, password, endpoint, pin):
    def deliver(kind):
        message = {"id": str(uuid4()), "link_id": link, "kind": kind,
                   "body": "Synthetic lifecycle sample.", "sent_at": time.time_ns() // 1_000_000}
        response = web.post("/messages", headers=sender, json=message)
        response.raise_for_status()
        return message["id"]

    subprocess.run([args.adb, "-s", args.guardian, "shell", "input", "keyevent", "KEYCODE_WAKEUP"],
                   check=True, timeout=10)
    first = None
    notification_verified = False
    with ThreadPoolExecutor(max_workers=1) as workers:
        watch = workers.submit(instrument, args.adb, args.guardian, guardian_name, "GUARDIAN",
                               password, endpoint, pin, "watch_background")
        try:
            for _ in range(65):
                if watch.done():
                    watch.result()
                ready = subprocess.run(
                    [args.adb, "-s", args.guardian, "shell", "run-as", "com.vsense.app.pilot",
                     "cat", f"cache/guardian-lifecycle-ready-{guardian_name}"],
                    capture_output=True, text=True, timeout=5)
                if ready.returncode == 0 and ready.stdout.strip() == "ready":
                    first = deliver("MESSAGE")
                    watch.result()
                    notification_verified = True
                    break
                time.sleep(.35)
            else:
                watch.result(timeout=20)
                raise RuntimeError("The Guardian handset did not confirm background sync readiness.")
        except (RuntimeError, TimeoutError) as error:
            print(f"Background check: {error}", flush=True)
    if first is not None:
        receipt = web.get(f"/sent/{link}/{first}", headers=sender)
        receipt.raise_for_status()
        print(f"Background message reported device receipt: {receipt.json()['received_at'] is not None}.", flush=True)
    if notification_verified:
        print("Guardian posted a generic message notification with the app in the background.", flush=True)

    subprocess.run([args.adb, "-s", args.guardian, "shell", "am", "force-stop", "com.vsense.app.pilot"],
                   check=True, timeout=10)
    stopped = subprocess.check_output(
        [args.adb, "-s", args.guardian, "shell", "dumpsys", "package", "com.vsense.app.pilot"],
        text=True, timeout=10)
    assert "stopped=true" in stopped, "The Guardian package was not force-stopped."
    if first is None:
        deliver("MESSAGE")
    second = deliver("SOS")
    time.sleep(6)
    before = web.get(f"/sent/{link}/{second}", headers=sender)
    before.raise_for_status()
    assert before.json()["received_at"] is None
    assert len(web.get("/inbox", headers=guardian).json()["items"]) == 2
    relaunch = subprocess.check_output(
        [args.adb, "-s", args.guardian, "shell", "am", "start", "-W", "-n",
         "com.vsense.app.pilot/com.vsense.app.MainActivity"],
        text=True, timeout=15)
    assert "Status: ok" in relaunch, "The Guardian activity did not relaunch."
    instrument(args.adb, args.guardian, guardian_name, "GUARDIAN", password, endpoint, pin, "receive")
    after = web.get(f"/sent/{link}/{second}", headers=sender)
    after.raise_for_status()
    assert after.json()["received_at"] and after.json()["acknowledged_at"]
    print("Force-stop recovery passed. The server retained the SOS and the phone received it after manual relaunch.", flush=True)
    instrument(args.adb, args.guardian, guardian_name, "GUARDIAN", password, endpoint, pin, "logout")
    if not notification_verified:
        raise RuntimeError("Force-stop recovery passed, but the background notification was not verified.")


def run(args, state, log, database_url):
    endpoint = f"https://{args.host}:{args.port}"
    password = secrets.token_hex(16)
    suffix = secrets.token_hex(4)
    sender_name = "sender-" + suffix
    guardian_name = "guardian-" + suffix
    process, web = start_server(args.host, args.port, state, log, database_url)
    try:
        pin = (state / "connection.txt").read_text().splitlines()[1].split()[-1]
        enrollment = (state / "enrollment-code.txt").read_text().strip()
        registrations = {}
        for name, role in ((sender_name, "BLIND"), (guardian_name, "GUARDIAN")):
            response = web.post("/accounts", json={"username": name, "role": role, "name": name, "password": password,
                                                   "device": "fixture coordinator", "enrollment": enrollment})
            response.raise_for_status()
            registrations[name] = {"Authorization": "Bearer " + response.json()["token"]}
        sender = registrations[sender_name]
        guardian = registrations[guardian_name]
        invite = web.post("/invitations", headers=sender, json={"guardian": guardian_name})
        invite.raise_for_status()
        accepted = web.post("/invitations/accept", headers=guardian, json={"code": invite.json()["code"]})
        accepted.raise_for_status()
        if args.guardian_lifecycle:
            run_guardian_lifecycle(args, web, sender, guardian, accepted.json()["id"], guardian_name,
                                   password, endpoint, pin)
            return
        if args.healthy_samples:
            with ThreadPoolExecutor(max_workers=1) as workers:
                watch = workers.submit(instrument, args.adb, args.guardian, guardian_name, "GUARDIAN",
                                       password, endpoint, pin, "watch_samples", args.healthy_samples)
                wait_for_guardian_sign_in(database_url, guardian_name, watch)
                instrument(args.adb, args.sender, sender_name, "BLIND", password, endpoint, pin,
                           "send_samples", args.healthy_samples)
                watch.result()
            received = web.get("/inbox", headers=guardian)
            received.raise_for_status()
            items = received.json()["items"]
            assert len(items) == args.healthy_samples
            for kind in ("MESSAGE", "SOS"):
                durations = sorted(row["received_at"] - row["accepted_at"] for row in items if row["kind"] == kind)
                count = len(durations)
                print(json.dumps({"kind": kind, "samples": count, "failures": 0,
                                  "accepted_to_received_p50_ms": durations[math.ceil(count * .5) - 1],
                                  "accepted_to_received_p95_ms": durations[math.ceil(count * .95) - 1]}), flush=True)
            instrument(args.adb, args.guardian, guardian_name, "GUARDIAN", password, endpoint, pin, "logout")
            instrument(args.adb, args.sender, sender_name, "BLIND", password, endpoint, pin, "logout")
            return
        instrument(args.adb, args.sender, sender_name, "BLIND", password, endpoint, pin, "send")
        if args.one_usb_cable:
            instrument(args.adb, args.sender, sender_name, "BLIND", password, endpoint, pin, "logout")
        web.close()
        process.terminate()
        process.wait(timeout=10)
        process, web = start_server(args.host, args.port, state, log, database_url)
        print("Mailbox restarted with the same database before the receiving handset signed in.", flush=True)
        wait_for_handset(args.adb, args.guardian, "GUARDIAN", 90 if args.one_usb_cable else 0)
        if args.guardian_apk:
            install_receiver(args.adb, args.guardian, args.guardian_apk, args.guardian_test_apk)
        instrument(args.adb, args.guardian, guardian_name, "GUARDIAN", password, endpoint, pin, "receive")
        if not args.one_usb_cable:
            instrument(args.adb, args.sender, sender_name, "BLIND", password, endpoint, pin, "verify")
        received = web.get("/inbox", headers=guardian)
        received.raise_for_status()
        if args.one_usb_cable:
            for row in received.json()["items"]:
                receipt = web.get(f"/sent/{row['link_id']}/{row['id']}", headers=sender)
                receipt.raise_for_status()
                assert receipt.json()["received_at"] and receipt.json()["acknowledged_at"]
            print("Sender account observed both receipts through the HTTPS API.", flush=True)
        print(json.dumps([{"kind": row["kind"], "sent_at": row["sent_at"], "accepted_at": row["accepted_at"],
                           "received_at": row["received_at"], "acknowledged_at": row["acknowledged_at"]}
                          for row in received.json()["items"]]), flush=True)
        instrument(args.adb, args.guardian, guardian_name, "GUARDIAN", password, endpoint, pin, "logout")
        if not args.one_usb_cable:
            instrument(args.adb, args.sender, sender_name, "BLIND", password, endpoint, pin, "logout")
    finally:
        web.close()
        if process.poll() is None:
            process.terminate()
            process.wait(timeout=10)


if __name__ == "__main__":
    parser = ArgumentParser()
    parser.add_argument("--host", required=True)
    parser.add_argument("--port", type=int, default=8768)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--sender", required=True)
    parser.add_argument("--guardian", required=True)
    parser.add_argument("--postgres-config", help="A local connection URL file. The fixture creates its own temporary schema.")
    parser.add_argument("--one-usb-cable", action="store_true", help="Wait for the receiving phone after sending and verify the sender receipt using HTTPS.")
    parser.add_argument("--guardian-apk")
    parser.add_argument("--guardian-test-apk")
    parser.add_argument("--healthy-samples", type=int, choices=range(2, 49),
                        help="Measure healthy-network receipts with both phones connected.")
    parser.add_argument("--guardian-lifecycle", action="store_true",
                        help="Check Guardian background notifications and force-stop recovery using a synthetic API sender.")
    args = parser.parse_args()
    if bool(args.guardian_apk) != bool(args.guardian_test_apk):
        parser.error("Supply both Guardian APK paths.")
    if args.healthy_samples and (args.sender == args.guardian or args.one_usb_cable):
        parser.error("A healthy-network timing run requires two connected handsets.")
    cache = Path(".cache")
    cache.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="mailbox-device-test-", dir=cache) as folder:
        with (cache / "guardian-device-test.log").open("a", encoding="utf-8") as log, isolated_database(args.postgres_config) as database:
            run(args, Path(folder), log, database)
