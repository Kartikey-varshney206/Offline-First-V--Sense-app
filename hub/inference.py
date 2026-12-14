"""Capability-specific executors. No model download, cloud probe or telemetry upload."""
from __future__ import annotations
import base64
import io
import ipaddress
import os
import socket
import threading
import time
from urllib.parse import urlsplit
from PIL import Image, ImageOps
import numpy as np
import httpx

TASKS = {'general_chat', 'scene_description', 'vqa', 'ocr', 'object_detection'}
LOCAL_TASKS = {'object_detection', 'scene_description'}
LABELS = ('person bicycle car motorcycle airplane bus train truck boat traffic_light fire_hydrant stop_sign parking_meter bench bird cat dog horse sheep cow elephant bear zebra giraffe backpack umbrella handbag tie suitcase frisbee skis snowboard sports_ball kite baseball_bat baseball_glove skateboard surfboard tennis_racket bottle wine_glass cup fork knife spoon bowl banana apple sandwich orange broccoli carrot hot_dog pizza donut cake chair couch potted_plant bed dining_table toilet tv laptop mouse remote keyboard cell_phone microwave oven toaster sink refrigerator book clock vase scissors teddy_bear hair_drier toothbrush').split()
IMAGE_LIMIT = 1_048_576


def image_bytes(value: str | None) -> bytes | None:
    if not value:
        return None
    if len(value) > (IMAGE_LIMIT * 4 // 3 + 8):
        raise ValueError('Image exceeds 1 MB.')
    try:
        data = base64.b64decode(value, validate=True)
    except Exception as exc:
        raise ValueError('Invalid base64 image.') from exc
    if len(data) > IMAGE_LIMIT:
        raise ValueError('Image exceeds 1 MB.')
    with Image.open(io.BytesIO(data)) as image:
        if image.format not in {'JPEG', 'PNG'} or image.width > 4096 or image.height > 4096 or image.width * image.height > 8_000_000:
            raise ValueError('Use a JPEG/PNG image no larger than 4096 px / 8 megapixels.')
        image.verify()
    return data


def normalize_cloud_url(raw: str) -> str:
    p = urlsplit(raw.strip().rstrip('/'))
    if p.scheme != 'https' or not p.hostname or p.username or p.password or p.query or p.fragment or p.port not in {None, 443}:
        raise ValueError('Cloud API requires HTTPS, no credentials/query/fragment, standard port.')
    if p.path.endswith('/chat/completions') or p.path.endswith('/responses'):
        raise ValueError('Enter a base URL, not a request endpoint.')
    host = p.hostname.lower()
    if host == 'localhost' or '.' not in host:
        raise ValueError('Cloud hostname must be public.')
    try:
        if not ipaddress.ip_address(host).is_global:
            raise ValueError('Private/reserved cloud address is forbidden.')
    except ValueError as exc:
        if 'forbidden' in str(exc):
            raise
    return f'https://{host}{p.path}'


def verify_public_dns(base: str) -> None:
    # Called ONLY after the offline gate. No DNS/network activity in offline mode.
    host = urlsplit(base).hostname
    addresses = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
    if not addresses or any(not ipaddress.ip_address(a[4][0]).is_global for a in addresses):
        raise ValueError('Cloud DNS resolved to a non-public address.')


class YoloExecutor:
    def __init__(self, path: str):
        os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
        import tensorflow as tf
        self.interpreter = tf.lite.Interpreter(model_path=path, num_threads=2)
        self.interpreter.allocate_tensors()
        self.input = self.interpreter.get_input_details()[0]
        self.output = self.interpreter.get_output_details()[0]
        if list(self.input['shape']) != [1, 640, 640, 3] or self.input['dtype'] != np.float32 or list(self.output['shape']) != [1, 84, 8400]:
            raise ValueError('Expected float32 YOLOv8n [1,640,640,3] -> [1,84,8400].')
        self.lock = threading.Lock()

    def detect(self, data: bytes) -> list[dict]:
        with Image.open(io.BytesIO(data)) as original:
            image = ImageOps.exif_transpose(original).convert('RGB')
            w, h = image.size
            scale = min(640 / w, 640 / h)
            rw, rh = round(w * scale), round(h * scale)
            px, py = (640 - rw) // 2, (640 - rh) // 2
            canvas = Image.new('RGB', (640, 640), (114, 114, 114))
            canvas.paste(image.resize((rw, rh), Image.Resampling.BILINEAR), (px, py))
            tensor = np.asarray(canvas, dtype=np.float32)[None, ...] / 255.0
        with self.lock:
            self.interpreter.set_tensor(self.input['index'], tensor)
            self.interpreter.invoke()
            rows = self.interpreter.get_tensor(self.output['index'])[0].T.copy()
        if not np.isfinite(rows).all():
            raise ValueError('Model returned non-finite detections.')
        classes = rows[:, 4:].argmax(axis=1)
        confidence = rows[np.arange(len(rows)), classes + 4]
        selected = np.flatnonzero(confidence >= .35)
        selected = selected[np.argsort(-confidence[selected])][:300]
        results = []
        for index in selected:
            x, y, bw, bh = (float(v) for v in rows[index, :4])
            box = [max(0., min(1., (x - bw / 2 - px) / scale / w)), max(0., min(1., (y - bh / 2 - py) / scale / h)), max(0., min(1., (x + bw / 2 - px) / scale / w)), max(0., min(1., (y + bh / 2 - py) / scale / h))]
            if box[2] <= box[0] or box[3] <= box[1]:
                continue
            cls = int(classes[index])
            if any(r['class_id'] == cls and self.iou(box, r['box']) > .45 for r in results):
                continue
            center = (box[0] + box[2]) / 2
            results.append({'class_id': cls, 'label': LABELS[cls].replace('_', ' '), 'score': round(float(confidence[index]), 4), 'box': box, 'zone': 'left' if center < .33 else 'right' if center > .67 else 'ahead'})
            if len(results) >= 30:
                break
        return results

    @staticmethod
    def iou(a, b):
        inter = max(0., min(a[2], b[2]) - max(a[0], b[0])) * max(0., min(a[3], b[3]) - max(a[1], b[1]))
        union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return inter / union if union > 0 else 0.


class Executors:
    def __init__(self):
        self.local = {}
        self.lock = threading.Lock()

    def local_executor(self, model):
        with self.lock:
            key = model['id']
            if key not in self.local:
                self.local[key] = YoloExecutor(model['file_path'])
            return self.local[key]

    def run(self, model, task: str, prompt: str, data: bytes | None, key: str, allow_cloud: bool) -> dict:
        if model['runtime'] == 'tflite_yolo':
            if task not in LOCAL_TASKS or data is None:
                raise ValueError('Local YOLO requires an image and supports detection / detection-only scene summaries, not OCR/VQA/chat.')
            detections = self.local_executor(model).detect(data)
            text = 'Detected: ' + ', '.join(f"{d['label']} {d['zone']}" for d in detections[:5]) + '.' if detections else 'No objects were detected in this frame.'
            if task == 'scene_description':
                text += ' Detection-only summary; other scene details are unavailable.'
            return {'ok': True, 'text': text, 'source': 'LOCAL_HUB', 'model_id': model['id'], 'detail': 'Real YOLOv8n inference; view-relative positions, no measured distance.', 'detections': detections}
        if model['runtime'] == 'ollama_vision':
            return self.ollama_vision(model, task, prompt, data)
        # This guard precedes URL resolution, credential use and HTTP client construction.
        if not allow_cloud:
            raise ValueError('Cloud calls are blocked by Offline-only policy.')
        if task == 'object_detection' or (data and not model['accepts_images']):
            raise ValueError('Model input/task modality is incompatible.')
        base = normalize_cloud_url(model['base_url'])
        verify_public_dns(base)
        content = prompt or 'Describe essential surroundings in two short sentences.'
        if data:
            with Image.open(io.BytesIO(data)) as img:
                mime = 'image/png' if img.format == 'PNG' else 'image/jpeg'
            url = f'data:{mime};base64,' + base64.b64encode(data).decode()
        system = 'You assist a visually impaired person. Be factual and useful. Never invent distances, safety guarantees or unseen details.'
        if task == 'scene_description':
            system += " Describe the camera view in three to five short sentences. Use the viewer's left and right. Distinguish visible details from uncertain interpretations."
        elif task != 'ocr':
            system += ' Use at most two short sentences.'
        if model['runtime'] == 'xai_responses':
            user = [{'type': 'input_text', 'text': content}]
            if data:
                user.append({'type': 'input_image', 'image_url': url})
            body = {'model': model['name'], 'instructions': system, 'input': [{'role': 'user', 'content': user}], 'max_output_tokens': 1024, 'store': False}
            path = '/responses'
        else:
            user = content if data is None else [{'type': 'text', 'text': content}, {'type': 'image_url', 'image_url': {'url': url}}]
            body = {'model': model['name'], 'messages': [{'role': 'system', 'content': system}, {'role': 'user', 'content': user}], 'max_tokens': 1024, 'stream': False}
            if model['provider'] == 'nvidia' and model['name'] == 'nvidia/nemotron-3.5-super-vl-120b-a12b':
                body['chat_template_kwargs'] = {'enable_thinking': False}
            path = '/chat/completions'
        with httpx.Client(timeout=httpx.Timeout(15., connect=5.), follow_redirects=False, trust_env=False) as client:
            with client.stream('POST', base + path, json=body, headers={'Authorization': 'Bearer ' + key}) as response:
                payload = bytearray()
                for chunk in response.iter_bytes():
                    payload.extend(chunk)
                    if len(payload) > 1_048_576:
                        raise ValueError('Provider response exceeded limit.')
                if response.status_code not in range(200, 300):
                    # Never expose upstream bodies; they may echo private prompts/credentials.
                    raise ValueError(f'Provider HTTP {response.status_code}; verify key, quota, model ID and API compatibility.')
                import json
                obj = json.loads(payload)
        if path == '/responses':
            text = '\n'.join(c.get('text', '') for o in obj.get('output', []) if o.get('type') == 'message' for c in o.get('content', []) if c.get('type') == 'output_text').strip()
        else:
            text = obj['choices'][0]['message'].get('content', '').strip()
        if not text:
            raise ValueError('Provider returned no visible text; check model API/reasoning budget.')
        return {'ok': True, 'text': text[:12000], 'source': 'CLOUD_VIA_HUB', 'model_id': model['id'], 'detail': 'Internet provider processed this request; not offline inference.'}

    def ollama_vision(self, model, task, prompt, data):
        if task == 'object_detection' or (task in {'scene_description', 'vqa', 'ocr'} and data is None):
            raise ValueError('This local model requires an image for visual requests.')
        if model['name'].lower().endswith(('-cloud', ':cloud')):
            raise ValueError('Cloud model tags are unavailable in the local connector.')
        request = {
            'model': model['name'],
            'prompt': prompt or 'Describe the view clearly using only visible details.',
            'stream': False,
            'options': {'temperature': 0, 'num_predict': 192},
            'keep_alive': '10m',
        }
        if data:
            request['images'] = [base64.b64encode(data).decode('ascii')]
        with httpx.Client(base_url='http://127.0.0.1:11434', timeout=httpx.Timeout(120., connect=2.),
                          trust_env=False, follow_redirects=False) as client:
            installed = client.get('/api/tags')
            installed.raise_for_status()
            model_name = model['name']
            accepted_names = {model_name} if ':' in model_name else {model_name, model_name + ':latest'}
            if not any(entry.get('name') in accepted_names and not entry.get('remote_model')
                       and entry.get('digest') and entry.get('size', 0) > 20_000_000
                       for entry in installed.json().get('models', [])):
                raise ValueError('Install the local vision model in Ollama before testing.')
            prompts = [request['prompt']]
            if task == 'scene_description':
                prompts.append('Describe this image in a short paragraph. Include the most visible objects and where they are.')
            for candidate in dict.fromkeys(prompts):
                response = client.post('/api/generate', json={**request, 'prompt': candidate})
                response.raise_for_status()
                text = response.json()['response'].strip().removeprefix('!!!IMAGE!!!').strip()
                if text:
                    return {'ok': True, 'text': text[:12000], 'source': 'LOCAL_HUB', 'model_id': model['id'],
                            'detail': 'Local Hub vision model.'}
        raise ValueError('The local model returned no description.')


def blue_image() -> bytes:
    out = io.BytesIO()
    Image.new('RGB', (32, 32), 'blue').save(out, format='JPEG')
    return out.getvalue()
