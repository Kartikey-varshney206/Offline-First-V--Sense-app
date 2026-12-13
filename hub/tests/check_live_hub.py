"""Explicit live-local integration check. No cloud request; no credential values printed."""
import base64
import json
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import httpx
from inference import blue_image

ROOT = Path(__file__).resolve().parents[1]
with httpx.Client(base_url='http://127.0.0.1:8765', trust_env=False, timeout=65) as admin:
    password = (ROOT/'state/admin-password.txt').read_text(encoding='utf-8')
    login = admin.post('/admin/login',json={'password':password})
    login.raise_for_status()
    admin.headers['X-CSRF-Token']=login.json()['csrf']
    state=admin.get('/admin/state').json()
    assert state['policy']=='OFFLINE_ONLY', 'Run this check in Offline-only mode.'
    model=admin.post('/admin/models/builtin-yolov8n/test'); model.raise_for_status()
    assert model.json()['status']=='READY', model.json()['detail']
    active=admin.patch('/admin/models/builtin-yolov8n',json={'active':True}); active.raise_for_status()
    invite=admin.post('/admin/pairing',json={'name':'Local TLS integration check'}); invite.raise_for_status()
    invitation=invite.json()
    endpoint='https://'+invitation['addresses'][0]+':'+str(invitation['port'])
    with httpx.Client(base_url=endpoint,verify=str(ROOT/'state/device-cert.pem'),trust_env=False,timeout=25) as device:
        health=device.get('/health'); health.raise_for_status()
        pair=device.post('/api/v1/pair',json={'invitation':invitation['invitation'],'name':'Local TLS test (not a phone)'}); pair.raise_for_status()
        paired=pair.json()
        try:
            device.headers['Authorization']='Bearer '+paired['token']
            caps=device.get('/api/v1/capabilities'); caps.raise_for_status()
            assert any(c['task']=='scene_description' and c['source']=='LOCAL_HUB' for c in caps.json()['capabilities'])
            response=device.post('/api/v1/inference',json={'task':'scene_description','prompt':'Describe briefly.','image_b64':base64.b64encode(blue_image()).decode(),'offline_only':True}); response.raise_for_status()
            result=response.json()
            assert result['ok'] and result['source']=='LOCAL_HUB'
            print(json.dumps({'tls_health':'passed','pairing':'passed','capability_discovery':'passed','real_local_inference':'passed','source':result['source'],'elapsed_ms':result['elapsed_ms']}))
        finally:
            revoked=admin.delete('/admin/devices/'+paired['device_id']); revoked.raise_for_status()
            assert device.get('/api/v1/capabilities').status_code==401
            print('Device revocation: passed. Test device is labelled non-phone and revoked.')
    admin.post('/admin/logout').raise_for_status()
