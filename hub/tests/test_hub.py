"""Security/policy regressions; cloud protocol tests use explicit mocks, local YOLO test is real."""
import base64
import hashlib
import json
from pathlib import Path
import sys
import time
import pytest
import httpx
from fastapi.testclient import TestClient
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import inference
from inference import Executors, YoloExecutor, blue_image, image_bytes, normalize_cloud_url
from server import create_apps, ModelCreate, Inference, BUILTIN

@pytest.fixture
def setup(tmp_path):
    admin, device, hub = create_apps(tmp_path / 'state', BUILTIN)
    a = TestClient(admin, base_url='http://127.0.0.1:8765')
    d = TestClient(device, base_url='https://127.0.0.1:8766')
    password = (tmp_path / 'state/admin-password.txt').read_text()
    response = a.post('/admin/login', json={'password': password})
    assert response.status_code == 200
    a.headers['X-CSRF-Token'] = response.json()['csrf']
    yield a, d, hub
    a.close(); d.close(); hub.pool.shutdown(wait=True); hub.storage.conn.close()


def cloud_model(hub, tasks=None, reuse=None, base='https://api.x.ai/v1', provider='xai', runtime='xai_responses', images=False):
    return hub.create_model(ModelCreate(name='test-model', provider=provider, base_url=base, runtime=runtime, accepts_images=images, tasks=tasks or ['general_chat'], key='unit-test-only-secret', reuse_model_id=reuse))


def test_admin_auth_and_separate_device_boundary(setup):
    a, d, hub = setup
    assert d.get('/admin/state').status_code == 404
    assert d.get('/api/v1/capabilities').status_code == 401
    assert a.get('/health').status_code == 404
    a.cookies.clear()
    assert a.get('/admin/state').status_code == 401


def test_csrf_required(setup):
    a, _, _ = setup
    a.headers.pop('X-CSRF-Token')
    assert a.put('/admin/policy', json={'policy': 'AUTO'}).status_code == 403


def test_foreign_origin_and_host_rejected(setup):
    a, _, _ = setup
    assert a.get('/admin/state', headers={'Origin': 'https://evil.example'}).status_code == 403
    assert a.get('/admin/state', headers={'Host': 'evil.example'}).status_code == 403


def test_policy_default_and_validation(setup):
    a, _, _ = setup
    assert a.get('/admin/state').json()['policy'] == 'OFFLINE_ONLY'
    assert a.put('/admin/policy', json={'policy': 'AUTO'}).status_code == 200
    assert a.put('/admin/policy', json={'policy': 'anything'}).status_code == 422


def test_invitation_single_use_and_revocation(setup):
    a, d, _ = setup
    invite = a.post('/admin/pairing', json={}).json()['invitation']
    paired = d.post('/api/v1/pair', json={'invitation': invite, 'name': 'Unit test phone'})
    assert paired.status_code == 200
    assert d.post('/api/v1/pair', json={'invitation': invite, 'name': 'Another phone'}).status_code == 403
    device = paired.json()
    d.headers['Authorization'] = 'Bearer ' + device['token']
    assert d.get('/api/v1/capabilities').status_code == 200
    assert a.delete('/admin/devices/' + device['device_id']).status_code == 200
    assert d.get('/api/v1/capabilities').status_code == 401
    state = a.get('/admin/state').text
    assert device['token'] not in state


def test_expired_invitation(setup):
    _, d, hub = setup
    invite = hub.storage.invitation('phone')
    hub.storage.conn.execute('UPDATE invitations SET expires=?', (time.time()-1,)); hub.storage.conn.commit()
    assert d.post('/api/v1/pair', json={'invitation': invite, 'name': 'phone'}).status_code == 403


def test_encrypted_shared_key_reference_cleanup(setup):
    a, _, hub = setup
    one = cloud_model(hub)
    two = cloud_model(hub, reuse=one['id'])
    assert one['credential_id'] == two['credential_id']
    assert hub.storage.credential(one['credential_id']) == 'unit-test-only-secret'
    assert 'unit-test-only-secret' not in a.get('/admin/state').text
    assert b'unit-test-only-secret' not in (hub.storage.state/'hub.sqlite3').read_bytes()
    hub.storage.delete_model(one['id'])
    assert hub.storage.credential(two['credential_id'])
    hub.storage.delete_model(two['id'])
    assert hub.storage.credential(two['credential_id']) == ''


def test_reuse_cannot_cross_provider_endpoint(setup):
    _, _, hub = setup
    one = cloud_model(hub)
    with pytest.raises(ValueError, match='exact same'):
        cloud_model(hub, reuse=one['id'], base='https://integrate.api.nvidia.com/v1', provider='nvidia', runtime='openai_chat')


def test_one_model_many_tasks(setup):
    a, _, hub = setup
    model = cloud_model(hub, tasks=['general_chat','vqa','scene_description','ocr'], images=True)
    assert len([m for m in hub.storage.models() if m['id'] == model['id']]) == 1
    response = a.patch('/admin/models/' + model['id'], json={'tasks':['vqa','general_chat']})
    assert response.status_code == 200 and response.json()['tasks'] == ['vqa','general_chat']
    assert hub.storage.credential(model['credential_id'])


def test_text_model_cannot_become_vision(setup):
    a, _, hub = setup
    model = cloud_model(hub)
    assert a.patch('/admin/models/'+model['id'], json={'tasks':['ocr']}).status_code == 422
    assert a.patch('/admin/models/builtin-yolov8n', json={'tasks':['vqa']}).status_code == 422


def test_untested_model_cannot_activate(setup):
    a, _, _ = setup
    assert a.patch('/admin/models/builtin-yolov8n', json={'active':True}).status_code == 409


def test_offline_cloud_test_cannot_dns_or_http(setup, monkeypatch):
    a, _, hub = setup
    model = cloud_model(hub)
    monkeypatch.setattr(inference, 'verify_public_dns', lambda _: pytest.fail('Offline DNS call'))
    response = a.post('/admin/models/'+model['id']+'/test')
    assert response.json()['status'] == 'FAILED'
    assert 'Offline-only' in response.json()['detail']


def test_device_offline_override_even_when_hub_online(setup, monkeypatch):
    _, _, hub = setup
    model = cloud_model(hub)
    model.update(status='READY',active=True); hub.storage.put_model(model)
    hub.storage.set('policy','AUTO')
    monkeypatch.setattr(inference, 'verify_public_dns', lambda _: pytest.fail('Offline DNS call'))
    result = hub.inference(Inference(task='general_chat',prompt='test',offline_only=True))
    assert result['ok'] is False and result['source'] == 'UNAVAILABLE'
    assert hub.capabilities(offline=True) == []


def test_offline_dispatch_gate_precedes_dns():
    model = {'runtime':'openai_chat','accepts_images':False,'base_url':'https://example.com/v1','name':'test','id':'test'}
    with pytest.raises(ValueError,match='Offline-only'):
        Executors().run(model,'general_chat','hi',None,'secret',False)

@pytest.mark.parametrize('url',['http://api.x.ai/v1','https://localhost/v1','https://192.168.1.2/v1','https://user:pass@example.com/v1','https://example.com/v1?key=x','https://example.com:8000/v1','https://example.com/v1/chat/completions'])
def test_invalid_cloud_urls(url):
    with pytest.raises(ValueError): normalize_cloud_url(url)


def test_provider_presets():
    assert normalize_cloud_url('https://generativelanguage.googleapis.com/v1beta/openai/') == 'https://generativelanguage.googleapis.com/v1beta/openai'


def test_invalid_image_and_body_limit(setup):
    a, _, _ = setup
    with pytest.raises(ValueError): image_bytes('notbase64!!')
    assert a.post('/admin/inference',content=b'x'*1_500_001,headers={'Content-Type':'application/json'}).status_code == 413


def test_invalid_upload_rejected(setup):
    a, _, _ = setup
    response = a.post('/admin/models/upload',files={'file':('bad.tflite',b'notamodel')},data={'name':'bad','tasks':'["object_detection"]'})
    assert response.status_code == 422


def test_logs_do_not_store_prompts_or_images(setup):
    _, _, hub = setup
    hub.inference(Inference(task='general_chat',prompt='PRIVATE_PROMPT'))
    assert 'PRIVATE_PROMPT' not in json.dumps(hub.storage.logs())


def test_mocked_xai_responses_adapter(monkeypatch):
    seen = {}
    original_client = httpx.Client
    def responder(request):
        seen.update(json.loads(request.content))
        assert request.url.path == '/v1/responses'
        return httpx.Response(200,json={'output':[{'type':'message','content':[{'type':'output_text','text':'Hello.'}]}]})
    monkeypatch.setattr(inference,'verify_public_dns',lambda _:None)
    monkeypatch.setattr(inference.httpx,'Client',lambda **kw:original_client(transport=httpx.MockTransport(responder),**kw))
    model={'runtime':'xai_responses','accepts_images':False,'base_url':'https://api.x.ai/v1','name':'unit-model','id':'unit'}
    result=Executors().run(model,'general_chat','hello',None,'test-key',True)
    assert result['text']=='Hello.' and result['source']=='CLOUD_VIA_HUB'
    assert seen['store'] is False


def test_real_local_yolo_offline(setup, monkeypatch):
    a, _, hub = setup
    monkeypatch.setattr(inference,'verify_public_dns',lambda _:pytest.fail('Local inference contacted network'))
    tested = a.post('/admin/models/builtin-yolov8n/test')
    assert tested.status_code == 200 and tested.json()['status'] == 'READY', tested.text
    assert a.patch('/admin/models/builtin-yolov8n',json={'active':True}).status_code==200
    data=base64.b64encode(blue_image()).decode()
    result=a.post('/admin/inference',json={'task':'scene_description','image_b64':data,'offline_only':True})
    assert result.status_code == 200 and result.json()['ok'], result.text
    assert result.json()['source']=='LOCAL_HUB'
    assert 'Detection-only' in result.json()['text']
    assert a.get('/admin/state').json()['capabilities']


def test_certificate_identity_is_stable(setup):
    _, _, hub = setup
    assert len(hub.storage.cert_fingerprint)==64
    assert hub.storage.ensure_certificate()==hub.storage.cert_fingerprint


def test_real_compatible_upload(setup):
    a, _, hub = setup
    with BUILTIN.open('rb') as file:
        response = a.post('/admin/models/upload',files={'file':('yolov8n.tflite',file,'application/octet-stream')},data={'name':'Uploaded real YOLO','tasks':'["object_detection"]'})
    assert response.status_code == 200 and response.json()['status'] == 'READY', response.text
    model = hub.storage.model(response.json()['id'])
    assert Path(model['file_path']).is_file()
    assert model['sha256'] == hashlib.sha256(BUILTIN.read_bytes()).hexdigest()


def test_scene_prefers_vision_model_only_when_online_processing_allowed(setup, monkeypatch):
    _, _, hub = setup
    local = hub.storage.model('builtin-yolov8n'); local.update(status='READY',active=True); hub.storage.put_model(local)
    remote = cloud_model(hub,tasks=['scene_description'],images=True); remote.update(status='READY',active=True); hub.storage.put_model(remote)
    hub.storage.set('policy','AUTO')
    chosen=[]
    def execute(model,*args):
        chosen.append(model['id'])
        source = 'LOCAL_HUB' if model['runtime'] == 'tflite_yolo' else 'CLOUD_VIA_HUB'
        return {'ok':True,'text':'unit result','source':source,'model_id':model['id'],'detail':'unit routing mock'}
    monkeypatch.setattr(hub.executors,'run',execute)
    result=hub.inference(Inference(task='scene_description',image_b64=base64.b64encode(blue_image()).decode()))
    assert result['source']=='CLOUD_VIA_HUB' and chosen==[remote['id']]
    chosen.clear()
    result=hub.inference(Inference(task='scene_description',image_b64=base64.b64encode(blue_image()).decode(),offline_only=True))
    assert result['source']=='LOCAL_HUB' and chosen==['builtin-yolov8n']


def test_paired_scene_uses_nvidia_vision_adapter(setup, monkeypatch):
    admin, device, hub = setup
    model_id = cloud_model(
        hub, tasks=['scene_description'], base='https://integrate.api.nvidia.com/v1',
        provider='nvidia', runtime='openai_chat', images=True,
    )['id']
    sample = base64.b64encode(blue_image()).decode()
    outbound = []
    original_client = httpx.Client

    def respond(request):
        assert str(request.url) == 'https://integrate.api.nvidia.com/v1/chat/completions'
        body = json.loads(request.content)
        assert body['model'] == 'test-model'
        image, = [part for part in body['messages'][1]['content'] if part['type'] == 'image_url']
        assert image['image_url']['url'] == 'data:image/jpeg;base64,' + sample
        outbound.append(body['messages'][1]['content'][0]['text'])
        text = 'Blue' if len(outbound) == 1 else 'A blue image fills the view. It appears to be a test scene.'
        return httpx.Response(200, json={'choices': [{'message': {'content': text}}]})

    monkeypatch.setattr(inference, 'verify_public_dns', lambda _: None)
    monkeypatch.setattr(inference.httpx, 'Client', lambda **kwargs: original_client(
        transport=httpx.MockTransport(respond), **kwargs,
    ))
    assert admin.put('/admin/policy', json={'policy': 'AUTO'}).status_code == 200
    tested = admin.post(f'/admin/models/{model_id}/test')
    assert tested.json()['status'] == 'READY', tested.text
    assert admin.patch(f'/admin/models/{model_id}', json={'active': True}).status_code == 200

    invitation = admin.post('/admin/pairing', json={}).json()['invitation']
    paired = device.post('/api/v1/pair', json={'invitation': invitation, 'name': 'Scene fixture'})
    assert paired.status_code == 200
    device.headers['Authorization'] = 'Bearer ' + paired.json()['token']
    assert device.get('/api/v1/capabilities').json()['capabilities'] == [
        {'task': 'scene_description', 'source': 'CLOUD_VIA_HUB', 'model_id': model_id},
    ]
    scene = {'task': 'scene_description', 'image_b64': sample, 'prompt': 'Describe this view.'}
    response = device.post('/api/v1/inference', json=scene)
    result = response.json()
    assert response.status_code == 200 and result['ok'], response.text
    assert result['source'] == 'CLOUD_VIA_HUB' and result['model_id'] == model_id
    assert result['text'] == 'A blue image fills the view. It appears to be a test scene.'

    blocked = device.post('/api/v1/inference', json={**scene, 'offline_only': True})
    assert blocked.json()['source'] == 'UNAVAILABLE'
    assert outbound == ['What single color is this image? Reply in one word.', 'Describe this view.']


def test_admin_reload_restores_csrf_and_real_listener_address(setup):
    a, _, hub = setup
    hub.device_host='192.168.50.1'
    state=a.get('/admin/state').json()
    assert state['csrf']==a.headers['X-CSRF-Token']
    assert state['network']['addresses']==['192.168.50.1']


def test_local_scene_retries_empty_moondream_response(monkeypatch):
    original_client = httpx.Client
    prompts = []
    image = blue_image()

    def respond(request):
        assert request.url.host == '127.0.0.1'
        if request.url.path == '/api/tags':
            return httpx.Response(200, json={'models': [
                {'name': 'moondream:latest', 'size': 30_000_000, 'digest': 'fixture'},
            ]})
        assert request.url.path == '/api/generate'
        data = json.loads(request.content)
        assert base64.b64decode(data['images'][0]) == image
        prompts.append(data['prompt'])
        response = '!!!IMAGE!!!' if len(prompts) == 1 else '!!!IMAGE!!! A blue cup sits beside a notebook.'
        return httpx.Response(200, json={'response': response})

    monkeypatch.setattr(inference.httpx, 'Client', lambda **kw: original_client(
        transport=httpx.MockTransport(respond), **kw,
    ))
    original = 'Describe the visible scene in detail.'
    result = Executors().ollama_vision({'id': 'fixture', 'name': 'moondream:latest'},
                                       'scene_description', original, image)
    assert len(prompts) == 2 and prompts[0] == original and prompts[1] != original
    assert result['source'] == 'LOCAL_HUB'
    assert result['text'] == 'A blue cup sits beside a notebook.'
