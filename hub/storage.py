"""Embedded Hub state, credential protection and local identity. No shared-backend replacement."""
from __future__ import annotations
import base64
import ctypes
import datetime as dt
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import secrets
import socket
import sqlite3
import threading
import time
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.fernet import Fernet
from cryptography.x509.oid import NameOID


def digest(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def private_addresses() -> list[str]:
    try:
        import psutil
        candidates = [a.address for items in psutil.net_if_addrs().values() for a in items if a.family == socket.AF_INET]
    except ImportError:
        candidates = ['127.0.0.1']
    allowed = []
    for raw in candidates:
        ip = ipaddress.ip_address(raw)
        if ip.is_loopback or any(ip in ipaddress.ip_network(n) for n in ['10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16']):
            allowed.append(raw)
    return sorted(set(allowed))


class Protector:
    def __init__(self, state: Path):
        self.fernet = None
        if os.name != 'nt':
            path = state / 'credential.key'
            if not path.exists():
                path.write_bytes(Fernet.generate_key())
                path.chmod(0o600)
            self.fernet = Fernet(path.read_bytes())

    @staticmethod
    def dpapi(data: bytes, encrypt: bool) -> bytes:
        from ctypes import wintypes
        class BLOB(ctypes.Structure):
            _fields_ = [('cbData', wintypes.DWORD), ('pbData', ctypes.POINTER(ctypes.c_byte))]
        buffer = ctypes.create_string_buffer(data)
        source = BLOB(len(data), ctypes.cast(buffer, ctypes.POINTER(ctypes.c_byte)))
        target = BLOB()
        fn = ctypes.windll.crypt32.CryptProtectData if encrypt else ctypes.windll.crypt32.CryptUnprotectData
        fn.argtypes = [ctypes.POINTER(BLOB), ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, wintypes.DWORD, ctypes.POINTER(BLOB)]
        fn.restype = wintypes.BOOL
        if not fn(ctypes.byref(source), None, None, None, None, 1, ctypes.byref(target)):
            raise ctypes.WinError()
        try:
            return ctypes.string_at(target.pbData, target.cbData)
        finally:
            ctypes.windll.kernel32.LocalFree.argtypes = [ctypes.c_void_p]
            ctypes.windll.kernel32.LocalFree(target.pbData)

    def protect(self, text: str) -> str:
        raw = text.encode()
        value = self.dpapi(raw, True) if os.name == 'nt' else self.fernet.encrypt(raw)
        return base64.b64encode(value).decode()

    def reveal(self, value: str) -> str:
        raw = base64.b64decode(value)
        return (self.dpapi(raw, False) if os.name == 'nt' else self.fernet.decrypt(raw)).decode()


class Storage:
    def __init__(self, state: Path, builtin: Path | None):
        self.state = state
        state.mkdir(parents=True, exist_ok=True)
        try:
            state.chmod(0o700)
        except OSError:
            pass
        self.protector = Protector(state)
        self.lock = threading.RLock()
        self.conn = sqlite3.connect(state / 'hub.sqlite3', check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self.conn.executescript('''
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS migrations(version INTEGER PRIMARY KEY);
            INSERT OR IGNORE INTO migrations VALUES(1);
            CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY,value TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS models(id TEXT PRIMARY KEY,data TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS credentials(id TEXT PRIMARY KEY,value TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS devices(id TEXT PRIMARY KEY,name TEXT NOT NULL,hash TEXT NOT NULL,created REAL NOT NULL,last_seen REAL NOT NULL,revoked INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE IF NOT EXISTS invitations(hash TEXT PRIMARY KEY,expires REAL NOT NULL,name TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS logs(id INTEGER PRIMARY KEY AUTOINCREMENT,time REAL NOT NULL,task TEXT NOT NULL,source TEXT NOT NULL,ok INTEGER NOT NULL,elapsed_ms REAL NOT NULL);
        ''')
        self.conn.execute("INSERT OR IGNORE INTO settings VALUES('policy','OFFLINE_ONLY')")
        if self.get('admin_hash') is None:
            password = secrets.token_urlsafe(24)
            salt = secrets.token_hex(16)
            self.set('admin_salt', salt)
            self.set('admin_hash', hashlib.pbkdf2_hmac('sha256', password.encode(), bytes.fromhex(salt), 250000).hex())
            (state / 'admin-password.txt').write_text(password, encoding='utf-8')
            try:
                (state / 'admin-password.txt').chmod(0o600)
            except OSError:
                pass
        if builtin and builtin.exists() and self.get('builtin_registered') != '1':
            self.put_model({'id': 'builtin-yolov8n', 'name': 'YOLOv8n · packaged local detector', 'provider': 'local', 'base_url': '', 'runtime': 'tflite_yolo', 'accepts_images': True, 'tasks': ['object_detection', 'scene_description'], 'status': 'UNTESTED', 'active': False, 'version': 1, 'detail': 'Packaged real model. Test before activation; scene summaries are detection-only.', 'last_test': None, 'credential_id': None, 'file_path': str(builtin.resolve()), 'file_name': builtin.name})
            self.set('builtin_registered', '1')
        self.conn.commit()
        self.cert_fingerprint = self.ensure_certificate()

    def get(self, key):
        with self.lock:
            row = self.conn.execute('SELECT value FROM settings WHERE key=?', (key,)).fetchone()
            return row['value'] if row else None

    def set(self, key, value):
        with self.lock:
            self.conn.execute('INSERT OR REPLACE INTO settings VALUES(?,?)', (key, str(value)))
            self.conn.commit()

    def check_password(self, password):
        salt = bytes.fromhex(self.get('admin_salt'))
        calculated = hashlib.pbkdf2_hmac('sha256', password.encode(), salt, 250000).hex()
        return secrets.compare_digest(calculated, self.get('admin_hash'))

    def models(self):
        with self.lock:
            return [json.loads(r['data']) for r in self.conn.execute('SELECT data FROM models ORDER BY rowid')]

    def model(self, id):
        with self.lock:
            row = self.conn.execute('SELECT data FROM models WHERE id=?', (id,)).fetchone()
            return json.loads(row['data']) if row else None

    def put_model(self, model):
        with self.lock:
            self.conn.execute('INSERT OR REPLACE INTO models VALUES(?,?)', (model['id'], json.dumps(model)))
            self.conn.commit()

    def credential(self, id):
        if not id:
            return ''
        with self.lock:
            row = self.conn.execute('SELECT value FROM credentials WHERE id=?', (id,)).fetchone()
            return self.protector.reveal(row['value']) if row else ''

    def save_credential(self, text):
        id = secrets.token_hex(16)
        with self.lock:
            self.conn.execute('INSERT INTO credentials VALUES(?,?)', (id, self.protector.protect(text)))
            self.conn.commit()
        return id

    def delete_model(self, id):
        with self.lock:
            model = self.model(id)
            if not model:
                return None
            self.conn.execute('DELETE FROM models WHERE id=?', (id,))
            cid = model.get('credential_id')
            if cid and all(m.get('credential_id') != cid for m in self.models()):
                self.conn.execute('DELETE FROM credentials WHERE id=?', (cid,))
            self.conn.commit()
            return model

    @staticmethod
    def public_model(model):
        return {**{k: v for k, v in model.items() if k not in {'credential_id', 'file_path'}}, 'has_key': bool(model.get('credential_id'))}

    def invitation(self, name):
        token = secrets.token_urlsafe(32)
        with self.lock:
            self.conn.execute('DELETE FROM invitations WHERE expires < ?', (time.time(),))
            self.conn.execute('INSERT INTO invitations VALUES(?,?,?)', (digest(token), time.time() + 120, name[:80]))
            self.conn.commit()
        return token

    def pair(self, token, name):
        with self.lock:
            row = self.conn.execute('SELECT * FROM invitations WHERE hash=? AND expires>?', (digest(token), time.time())).fetchone()
            if not row:
                return None
            self.conn.execute('DELETE FROM invitations WHERE hash=?', (digest(token),))
            id, secret = secrets.token_hex(16), secrets.token_urlsafe(32)
            self.conn.execute('INSERT INTO devices VALUES(?,?,?,?,?,0)', (id, name[:80], digest(secret), time.time(), time.time()))
            self.conn.commit()
            return {'device_id': id, 'token': secret, 'policy': self.get('policy')}

    def authenticate_device(self, token):
        with self.lock:
            row = self.conn.execute('SELECT * FROM devices WHERE hash=? AND revoked=0', (digest(token),)).fetchone()
            if row:
                self.conn.execute('UPDATE devices SET last_seen=? WHERE id=?', (time.time(), row['id']))
                self.conn.commit()
            return dict(row) if row else None

    def devices(self):
        with self.lock:
            return [dict(r) for r in self.conn.execute('SELECT id,name,created,last_seen,revoked FROM devices ORDER BY created DESC')]

    def revoke(self, id):
        with self.lock:
            cursor = self.conn.execute('UPDATE devices SET revoked=1 WHERE id=?', (id,))
            self.conn.commit()
            return cursor.rowcount > 0

    def log(self, task, source, ok, elapsed_ms):
        with self.lock:
            self.conn.execute('INSERT INTO logs(time,task,source,ok,elapsed_ms) VALUES(?,?,?,?,?)', (time.time(), task, source, int(ok), elapsed_ms))
            self.conn.execute('DELETE FROM logs WHERE id NOT IN (SELECT id FROM logs ORDER BY id DESC LIMIT 200)')
            self.conn.commit()

    def logs(self):
        with self.lock:
            return [dict(r) for r in self.conn.execute('SELECT * FROM logs ORDER BY id DESC LIMIT 40')]

    def ensure_certificate(self, renew=False):
        key_path, cert_path = self.state / 'device-key.pem', self.state / 'device-cert.pem'
        if renew or not key_path.exists() or not cert_path.exists():
            key = ec.generate_private_key(ec.SECP256R1())
            subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'V-Sense local Hub')])
            now = dt.datetime.now(dt.timezone.utc)
            cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject).public_key(key.public_key()).serial_number(x509.random_serial_number()).not_valid_before(now - dt.timedelta(days=1)).not_valid_after(now + dt.timedelta(days=3650)).add_extension(x509.SubjectAlternativeName([x509.DNSName('localhost')] + [x509.IPAddress(ipaddress.ip_address(a)) for a in private_addresses()]), critical=False).sign(key, hashes.SHA256()))
            key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
            cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
            try:
                key_path.chmod(0o600)
            except OSError:
                pass
        cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
        return cert.fingerprint(hashes.SHA256()).hex()
