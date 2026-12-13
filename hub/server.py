"""V-Sense plain-local Hub. Admin loopback HTTP, device pinned TLS on a selected local IP."""
from __future__ import annotations
import argparse
import asyncio
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import secrets
import socket
import threading
import time
import uuid
from fastapi import FastAPI, Request, HTTPException, UploadFile, File, Form, Depends
from fastapi.responses import JSONResponse, FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field
from starlette.concurrency import run_in_threadpool
from storage import Storage, private_addresses
from inference import Executors, TASKS, LOCAL_TASKS, image_bytes, normalize_cloud_url, blue_image, YoloExecutor

ROOT = Path(__file__).resolve().parent
BUILTIN = ROOT.parent / 'android/app/src/main/assets/yolov8n.tflite'


class Login(BaseModel):
    password: str = Field(min_length=1, max_length=256)

class Policy(BaseModel):
    policy: str

class ModelCreate(BaseModel):
    name: str = Field(min_length=1, max_length=160)
    provider: str
    base_url: str = ''
    runtime: str
    accepts_images: bool = False
    tasks: list[str]
    key: str = Field(default='', max_length=4096)
    reuse_model_id: str | None = None

class ModelPatch(BaseModel):
    tasks: list[str] | None = None
    active: bool | None = None

class Pair(BaseModel):
    invitation: str = Field(min_length=20, max_length=100)
    name: str = Field(min_length=1, max_length=80)

class PairCreate(BaseModel):
    name: str = Field(default='V-Sense phone', max_length=80)

class Inference(BaseModel):
    task: str
    prompt: str = Field(default='', max_length=8000)
    image_b64: str | None = None
    offline_only: bool = False


class Hub:
    def __init__(self, state: Path, builtin=BUILTIN):
        self.storage = Storage(state, builtin)
        self.executors = Executors()
        self.started = time.monotonic()
        self.sessions = {}
        self.device_host = '127.0.0.1'
        self.rates = {}
        self.rate_lock = threading.Lock()
        self.pool = ThreadPoolExecutor(max_workers=2, thread_name_prefix='vsense-inference')
        self.slots = threading.BoundedSemaphore(2)

    def limited(self, category, id, limit=20):
        now = time.monotonic()
        with self.rate_lock:
            if len(self.rates) > 1024:
                self.rates = {k: v for k, v in self.rates.items() if v and now - v[-1] < 60}
            key = (category, id)
            times = [t for t in self.rates.get(key, []) if now - t < 60]
            if len(times) >= limit:
                raise HTTPException(429, 'Rate limit reached; retry in one minute.')
            self.rates[key] = times + [now]

    def capabilities(self, offline=False):
        allow = self.storage.get('policy') == 'AUTO' and not offline
        return [{'task': task, 'model_id': m['id'], 'source': 'LOCAL_HUB' if m['runtime'] == 'tflite_yolo' else 'CLOUD_VIA_HUB'} for m in self.storage.models() if m['active'] and m['status'] == 'READY' and (m['runtime'] == 'tflite_yolo' or allow) for task in m['tasks']]

    def validate_tasks(self, runtime, images, tasks):
        if not tasks or len(tasks) != len(set(tasks)) or any(t not in TASKS for t in tasks):
            raise ValueError('Choose at least one unique supported task.')
        if runtime == 'tflite_yolo':
            if any(t not in LOCAL_TASKS for t in tasks):
                raise ValueError('YOLO supports detection / detection-only summaries, not OCR/VQA/chat.')
        elif 'object_detection' in tasks or (any(t in {'scene_description', 'ocr', 'vqa'} for t in tasks) and not images):
            raise ValueError('Visual tasks require an image-capable model; chat providers are not YOLO detectors.')

    def create_model(self, body):
        if body.runtime not in {'openai_chat', 'xai_responses'} or body.provider not in {'nvidia', 'gemini', 'xai', 'custom'}:
            raise ValueError('Upload a local model or use a supported cloud connector.')
        self.validate_tasks(body.runtime, body.accepts_images, body.tasks)
        base = normalize_cloud_url(body.base_url)
        presets = {'nvidia': 'https://integrate.api.nvidia.com/v1', 'gemini': 'https://generativelanguage.googleapis.com/v1beta/openai', 'xai': 'https://api.x.ai/v1'}
        if body.provider in presets and base != presets[body.provider]:
            raise ValueError('Provider preset base URL does not match. Select Custom for another compatible endpoint.')
        if body.provider == 'xai' and body.runtime != 'xai_responses':
            raise ValueError('Use the xAI Responses adapter for new xAI connectors.')
        reused = self.storage.model(body.reuse_model_id) if body.reuse_model_id else None
        if body.reuse_model_id and (not reused or reused['base_url'] != base or not reused.get('credential_id')):
            raise ValueError('Credential reuse is only allowed within the exact same provider endpoint.')
        if not reused and not body.key.strip():
            raise ValueError('Enter this provider API key.')
        cid = reused['credential_id'] if reused else self.storage.save_credential(body.key.strip())
        version = 1 + max([m['version'] for m in self.storage.models() if m['name'] == body.name.strip() and m['base_url'] == base] or [0])
        model = {'id': uuid.uuid4().hex, 'name': body.name.strip(), 'provider': body.provider, 'base_url': base, 'runtime': body.runtime, 'accepts_images': body.accepts_images, 'tasks': body.tasks, 'status': 'UNTESTED', 'active': False, 'version': version, 'detail': 'Saved. Explicitly Test before activation. Cloud testing requires Automatic mode.', 'last_test': None, 'credential_id': cid, 'file_path': None, 'file_name': None}
        self.storage.put_model(model)
        return model

    def test(self, id):
        model = self.storage.model(id)
        if not model:
            raise HTTPException(404, 'Model not found.')
        model.update(status='UNTESTED', active=False, detail='Testing actual executor…')
        self.storage.put_model(model)
        try:
            data = blue_image() if model['accepts_images'] else None
            task = 'object_detection' if model['runtime'] == 'tflite_yolo' else 'general_chat'
            result = self.executors.run(model, task, 'What single color is this image? Reply in one word.' if data else 'Reply with the word ok.', data, self.storage.credential(model.get('credential_id')), self.storage.get('policy') == 'AUTO')
            if data and model['runtime'] != 'tflite_yolo' and 'blue' not in result['text'].lower():
                raise ValueError('Image test did not identify the blue test image; vision capability is unverified.')
            model.update(status='READY', detail='Real local YOLO invocation succeeded.' if model['runtime'] == 'tflite_yolo' else ('Real image input test succeeded.' if data else 'Real text input test succeeded.'))
        except Exception as exc:
            model.update(status='FAILED', detail=self.safe_error(exc))
        model['last_test'] = time.time()
        self.storage.put_model(model)
        return self.storage.public_model(model)

    @staticmethod
    def safe_error(exc):
        if isinstance(exc, ValueError):
            return str(exc)[:240]
        return f'{type(exc).__name__}: request/runtime failed. Check local runtime or provider configuration.'

    def inference(self, body):
        started = time.monotonic()
        if body.task not in TASKS:
            raise ValueError('Unsupported task.')
        data = image_bytes(body.image_b64)
        if body.task in {'object_detection', 'scene_description', 'vqa', 'ocr'} and data is None:
            raise ValueError('This task requires an image.')
        allow = self.storage.get('policy') == 'AUTO' and not body.offline_only
        models = [m for m in self.storage.models() if m['active'] and m['status'] == 'READY' and body.task in m['tasks'] and (m['runtime'] == 'tflite_yolo' or allow)]
        if body.task == 'scene_description':
            # A vision-language model can describe context. YOLO can only list objects.
            models.sort(key=lambda m: m['runtime'] == 'tflite_yolo')
        errors = []
        result = None
        for model in models[:2]:
            if time.monotonic() - started > 18:
                break
            try:
                # Re-read policy immediately before dispatch, not just at queue time.
                allow_now = self.storage.get('policy') == 'AUTO' and not body.offline_only
                result = self.executors.run(model, body.task, body.prompt, data, self.storage.credential(model.get('credential_id')), allow_now)
                break
            except Exception as exc:
                errors.append(self.safe_error(exc))
        elapsed = round((time.monotonic() - started) * 1000, 1)
        result = result or {'ok': False, 'text': '', 'source': 'UNAVAILABLE', 'detail': '; '.join(errors) if errors else 'No active compatible executor. Use the phone fallback; cloud is blocked in Offline-only.'}
        result['elapsed_ms'] = elapsed
        self.storage.log(body.task, result['source'], result['ok'], elapsed)
        return result

    async def bounded(self, fn, *args, timeout=22):
        if not self.slots.acquire(blocking=False):
            raise HTTPException(503, 'Hub busy; use fallback or retry.')
        loop = asyncio.get_running_loop()
        future = self.pool.submit(fn, *args)
        future.add_done_callback(lambda _: self.slots.release())
        try:
            return await asyncio.wait_for(asyncio.shield(asyncio.wrap_future(future, loop=loop)), timeout=timeout)
        except asyncio.TimeoutError:
            # Worker retains its slot until done; timed-out work cannot create an unbounded queue.
            raise HTTPException(504, 'Hub deadline exceeded; use fallback.')

    def state(self):
        ram_total = ram_available = None
        try:
            import psutil
            memory = psutil.virtual_memory()
            ram_total, ram_available = round(memory.total / 1048576), round(memory.available / 1048576)
        except ImportError:
            pass
        return {'policy': self.storage.get('policy'), 'health': {'status': 'ok', 'hostname': socket.gethostname(), 'uptime_s': round(time.monotonic() - self.started), 'platform': os.name, 'cpu_count': os.cpu_count(), 'ram_total_mb': ram_total, 'ram_available_mb': ram_available}, 'models': [self.storage.public_model(m) for m in self.storage.models()], 'devices': self.storage.devices(), 'logs': self.storage.logs(), 'capabilities': self.capabilities(), 'network': {'device_port': 8766, 'certificate_sha256': self.storage.cert_fingerprint, 'addresses': [self.device_host], 'available_addresses': private_addresses(), 'wifi_direct': 'NOT_TESTED', 'bluetooth': 'NOT_IMPLEMENTED'}}


def create_apps(state=None, builtin=BUILTIN):
    hub = Hub(Path(state) if state else ROOT / 'state', builtin)
    @asynccontextmanager
    async def lifespan(app):
        yield
        # CLI owns process lifetime; no forced uninstall, startup task or model download.
    admin = FastAPI(title='V-Sense local administration', docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    device = FastAPI(title='V-Sense device API', docs_url=None, redoc_url=None, openapi_url=None)
    admin.state.hub = device.state.hub = hub
    allowed_hosts = {'127.0.0.1:8765', 'localhost:8765', '127.0.0.1', 'localhost'}
    allowed_origins = {'http://' + h for h in allowed_hosts}

    async def limits(request, call_next):
        limit = 21_000_000 if request.url.path == '/admin/models/upload' else 1_500_000
        try:
            declared = int(request.headers.get('content-length', '0'))
        except ValueError:
            return JSONResponse({'detail': 'Invalid Content-Length.'}, status_code=400)
        if declared > limit:
            return JSONResponse({'detail': 'Request too large.'}, status_code=413)
        if request.method in {'POST', 'PUT', 'PATCH'}:
            received = bytearray()
            async for chunk in request.stream():
                received.extend(chunk)
                if len(received) > limit:
                    return JSONResponse({'detail': 'Request too large.'}, status_code=413)
            request._body = bytes(received)
        response = await call_next(request)
        response.headers['Cache-Control'] = 'no-store'
        response.headers['X-Content-Type-Options'] = 'nosniff'
        response.headers['Referrer-Policy'] = 'no-referrer'
        return response

    admin.middleware('http')(limits)
    device.middleware('http')(limits)
    @admin.middleware('http')
    async def local_admin(request: Request, call_next):
        if request.headers.get('host', '') not in allowed_hosts or (request.headers.get('origin') and request.headers['origin'] not in allowed_origins):
            return JSONResponse({'detail': 'Local administrator origin/host rejected.'}, status_code=403)
        response = await call_next(request)
        response.headers['Content-Security-Policy'] = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"
        return response

    def admin_auth(request: Request):
        token = request.cookies.get('vsense_admin', '')
        session = hub.sessions.get(token)
        if not session or session['expires'] < time.monotonic():
            raise HTTPException(401, 'Sign in to local Hub administration.')
        if request.method not in {'GET', 'HEAD'} and not secrets.compare_digest(request.headers.get('x-csrf-token', ''), session['csrf']):
            raise HTTPException(403, 'CSRF token missing or invalid.')
        return session

    def device_auth(request: Request):
        header = request.headers.get('authorization', '')
        result = hub.storage.authenticate_device(header[7:]) if header.startswith('Bearer ') else None
        if not result:
            raise HTTPException(401, 'Device is unpaired or revoked.')
        hub.limited('device', result['id'], 30)
        return result

    @admin.post('/admin/login')
    async def login(body: Login, request: Request):
        hub.limited('login', request.client.host if request.client else 'local', 6)
        if not await run_in_threadpool(hub.storage.check_password, body.password):
            raise HTTPException(401, 'Incorrect local administrator password.')
        hub.sessions = {k: v for k, v in hub.sessions.items() if v['expires'] > time.monotonic()}
        token, csrf = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        hub.sessions[token] = {'csrf': csrf, 'expires': time.monotonic() + 8 * 3600}
        response = JSONResponse({'csrf': csrf})
        response.set_cookie('vsense_admin', token, httponly=True, samesite='strict', max_age=8*3600)
        return response

    @admin.post('/admin/logout', dependencies=[Depends(admin_auth)])
    async def logout(request: Request):
        hub.sessions.pop(request.cookies.get('vsense_admin', ''), None)
        response = JSONResponse({'ok': True})
        response.delete_cookie('vsense_admin')
        return response

    @admin.get('/admin/state')
    def state_route(session=Depends(admin_auth)):
        return {**hub.state(), 'csrf': session['csrf']}

    @admin.put('/admin/policy', dependencies=[Depends(admin_auth)])
    def set_policy(body: Policy):
        if body.policy not in {'AUTO', 'OFFLINE_ONLY'}:
            raise HTTPException(422, 'Choose AUTO or OFFLINE_ONLY.')
        hub.storage.set('policy', body.policy)
        return {'policy': body.policy}

    @admin.post('/admin/models', dependencies=[Depends(admin_auth)])
    def create_model(body: ModelCreate):
        try:
            return hub.storage.public_model(hub.create_model(body))
        except ValueError as exc:
            raise HTTPException(422, str(exc))

    @admin.patch('/admin/models/{id}', dependencies=[Depends(admin_auth)])
    def patch_model(id: str, body: ModelPatch):
        with hub.storage.lock:
            model = hub.storage.model(id)
            if not model:
                raise HTTPException(404, 'Model not found.')
            if body.tasks is not None:
                try:
                    hub.validate_tasks(model['runtime'], model['accepts_images'], body.tasks)
                except ValueError as exc:
                    raise HTTPException(422, str(exc))
                model['tasks'] = body.tasks
            if body.active is not None:
                if body.active and model['status'] != 'READY':
                    raise HTTPException(409, 'A real successful test is required before activation.')
                model['active'] = body.active
            hub.storage.put_model(model)
            return hub.storage.public_model(model)

    @admin.delete('/admin/models/{id}', dependencies=[Depends(admin_auth)])
    def delete_model(id: str):
        model = hub.storage.delete_model(id)
        if not model:
            raise HTTPException(404, 'Model not found.')
        if model.get('file_path') and Path(model['file_path']).parent == (hub.storage.state / 'models').resolve():
            Path(model['file_path']).unlink(missing_ok=True)
        hub.executors.local.pop(id, None)
        return {'ok': True}

    @admin.post('/admin/models/{id}/test', dependencies=[Depends(admin_auth)])
    async def test_model(id: str):
        # Explicit admin validation can include a cold TensorFlow import.
        return await hub.bounded(hub.test, id, timeout=60)

    @admin.post('/admin/models/upload', dependencies=[Depends(admin_auth)])
    async def upload(file: UploadFile = File(...), name: str = Form(...), tasks: str = Form(...)):
        filename = Path(file.filename or '').name
        if not filename.lower().endswith('.tflite') or not name.strip() or len(name) > 160:
            raise HTTPException(422, 'Upload a compatible .tflite model and provide a name.')
        try:
            selected = json.loads(tasks)
            hub.validate_tasks('tflite_yolo', True, selected)
        except (ValueError, TypeError):
            raise HTTPException(422, 'Select only local detection / detection-only scene description tasks.')
        data = await file.read(20_000_001)
        if len(data) > 20_000_000 or len(data) < 8 or data[4:8] != b'TFL3':
            raise HTTPException(422, 'Invalid TFLite file or file exceeds 20 MB.')
        directory = hub.storage.state / 'models'
        directory.mkdir(exist_ok=True)
        id = uuid.uuid4().hex
        path = (directory / (id + '.tflite')).resolve()
        path.write_bytes(data)
        model = {'id': id, 'name': name.strip(), 'provider': 'local', 'base_url': '', 'runtime': 'tflite_yolo', 'accepts_images': True, 'tasks': selected, 'status': 'UNTESTED', 'active': False, 'version': 1, 'detail': 'Actual file uploaded; Test checks tensor compatibility and runs inference.', 'last_test': None, 'credential_id': None, 'file_path': str(path), 'file_name': filename, 'sha256': hashlib.sha256(data).hexdigest()}
        hub.storage.put_model(model)
        checked = await hub.bounded(hub.test, id, timeout=60)
        if checked['status'] != 'READY':
            hub.storage.delete_model(id)
            hub.executors.local.pop(id, None)
            path.unlink(missing_ok=True)
            raise HTTPException(422, checked['detail'])
        return checked

    @admin.post('/admin/pairing', dependencies=[Depends(admin_auth)])
    def pairing(body: PairCreate):
        return {'invitation': hub.storage.invitation(body.name), 'certificate_sha256': hub.storage.cert_fingerprint, 'expires_in': 120, 'addresses': [hub.device_host], 'port': 8766}

    @admin.delete('/admin/devices/{id}', dependencies=[Depends(admin_auth)])
    def revoke(id: str):
        if not hub.storage.revoke(id):
            raise HTTPException(404, 'Device not found.')
        return {'ok': True}

    @admin.post('/admin/inference', dependencies=[Depends(admin_auth)])
    async def admin_inference(body: Inference):
        try:
            return await hub.bounded(hub.inference, body)
        except ValueError as exc:
            raise HTTPException(422, str(exc))

    @device.get('/health')
    def health():
        return {'status': 'ok', 'protocol': 1, 'policy': hub.storage.get('policy')}

    @device.post('/api/v1/pair')
    def pair(body: Pair, request: Request):
        hub.limited('pair', request.client.host if request.client else 'local', 8)
        result = hub.storage.pair(body.invitation, body.name)
        if not result:
            raise HTTPException(403, 'Invitation expired, invalid or already used.')
        return result

    @device.get('/api/v1/capabilities', dependencies=[Depends(device_auth)])
    def capabilities():
        return {'policy': hub.storage.get('policy'), 'capabilities': hub.capabilities(), 'protocol': 1}

    @device.post('/api/v1/inference', dependencies=[Depends(device_auth)])
    async def inference_route(body: Inference):
        try:
            return await hub.bounded(hub.inference, body)
        except ValueError as exc:
            raise HTTPException(422, str(exc))

    dist = ROOT / 'dashboard/dist'
    if (dist / 'assets').exists():
        admin.mount('/assets', StaticFiles(directory=dist / 'assets'), name='assets')
    @admin.get('/')
    def index():
        if not (dist / 'index.html').exists():
            return JSONResponse({'detail': 'Dashboard not built. Run the local dashboard build first.'}, status_code=503)
        return FileResponse(dist / 'index.html')
    return admin, device, hub


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--device-host', default='127.0.0.1', help='Selected RFC1918 laptop address, or loopback for tests. Never internet-sharing.')
    parser.add_argument('--renew-device-certificate', action='store_true', help='Deliberately rotate local TLS identity and revoke device tokens; re-pair phones afterward.')
    args = parser.parse_args()
    try:
        ip = ipaddress.IPv4Address(args.device_host)
        if not (ip.is_loopback or any(ip in ipaddress.ip_network(n) for n in ['10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16'])):
            raise ValueError()
        if str(ip) not in private_addresses():
            raise ValueError()
    except ValueError:
        parser.error('--device-host must be a private IPv4 address assigned to this laptop.')
    admin, device, hub = create_apps()
    hub.device_host = args.device_host
    if args.renew_device_certificate:
        hub.storage.cert_fingerprint = hub.storage.ensure_certificate(renew=True)
        with hub.storage.lock:
            hub.storage.conn.execute('UPDATE devices SET revoked=1')
            hub.storage.conn.execute('DELETE FROM invitations')
            hub.storage.conn.commit()
        print('Local certificate deliberately renewed; existing device credentials revoked. Re-pair using the new pin.')
    from cryptography import x509
    cert = x509.load_pem_x509_certificate((hub.storage.state / 'device-cert.pem').read_bytes())
    addresses = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName).value.get_values_for_type(x509.IPAddress)
    if ip not in addresses:
        parser.error('This new local address is absent from the certificate. Stop the Hub, then explicitly use --renew-device-certificate and re-pair devices. Never bypass hostname/pin checks.')
    import uvicorn
    print('Chrome dashboard: http://127.0.0.1:8765')
    print('Administrator password is stored locally in hub/state/admin-password.txt (not printed).')
    print('Device TLS listener: https://' + args.device_host + ':8766')
    print('No radio, internet sharing, firewall or startup changes are performed.')
    async def serve():
        common = dict(log_level='warning', access_log=False)
        a = uvicorn.Server(uvicorn.Config(admin, host='127.0.0.1', port=8765, **common))
        d = uvicorn.Server(uvicorn.Config(device, host=args.device_host, port=8766, ssl_certfile=str(hub.storage.state/'device-cert.pem'), ssl_keyfile=str(hub.storage.state/'device-key.pem'), **common))
        await asyncio.gather(a.serve(), d.serve())
    try:
        asyncio.run(serve())
    finally:
        hub.pool.shutdown(wait=False, cancel_futures=True)

if __name__ == '__main__':
    main()
