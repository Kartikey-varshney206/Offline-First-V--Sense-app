import { FormEvent, useEffect, useMemo, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import './styles.css';
import InferenceConsole from './InferenceConsole';
import ReceivedFiles from './ReceivedFiles';

type Policy = 'OFFLINE_ONLY' | 'AUTO';
type ModelStatus = 'UNTESTED' | 'READY' | 'FAILED';
type Provider = 'local' | 'nvidia' | 'gemini' | 'xai' | 'custom';
type Runtime = 'tflite_yolo' | 'openai_chat' | 'xai_responses' | 'ollama_vision';
type Task = 'general_chat' | 'scene_description' | 'vqa' | 'ocr' | 'object_detection';

interface HubModel {
  id: string; name: string; provider: Provider; base_url: string; runtime: Runtime;
  accepts_images: boolean; tasks: Task[]; status: ModelStatus; active: boolean;
  version?: number; detail?: string; last_test?: number; has_key: boolean; file_name?: string;
}
interface HubState {
  policy: Policy;
  csrf?: string;
  health: { status: string; hostname: string; uptime_s: number; platform: string; cpu_count: number; ram_total_mb: number; ram_available_mb: number };
  models: HubModel[];
  devices: { id: string; name?: string; created?: number; last_seen?: number; revoked?: number }[];
  logs: { time?: number; task?: string; source?: string; ok?: number; elapsed_ms?: number; detail?: string }[];
  network: { device_port: number; certificate_sha256: string; addresses: string[]; wifi_direct: string; bluetooth: string };
  capabilities: { task: Task; source: string; model_id: string }[];
}
interface PairingInvite { invitation: string; certificate_sha256: string; expires_in: number; addresses: string[]; port: number }
interface ApiFailure { message: string; status?: number }

const TASKS: { id: Task; label: string; description: string }[] = [
  { id: 'general_chat', label: 'General chat', description: 'Text reasoning and assistance' },
  { id: 'scene_description', label: 'Scene description', description: 'Describe an image or detected objects' },
  { id: 'vqa', label: 'Visual Q&A', description: 'Answer questions about an image' },
  { id: 'ocr', label: 'OCR', description: 'Read text from an image' },
  { id: 'object_detection', label: 'Object detection', description: 'Find supported objects in an image' },
];
const PROVIDERS: { id: Provider; label: string; hint: string; base: string; runtime: Runtime }[] = [
  { id: 'nvidia', label: 'NVIDIA', hint: 'OpenAI-compatible endpoint', base: 'https://integrate.api.nvidia.com/v1', runtime: 'openai_chat' },
  { id: 'gemini', label: 'Gemini', hint: 'Google OpenAI-compatible endpoint', base: 'https://generativelanguage.googleapis.com/v1beta/openai/', runtime: 'openai_chat' },
  { id: 'xai', label: 'xAI', hint: 'Grok Responses endpoint', base: 'https://api.x.ai/v1', runtime: 'xai_responses' },
  { id: 'custom', label: 'Custom', hint: 'Your OpenAI-compatible base URL', base: '', runtime: 'openai_chat' },
  { id: 'local', label: 'Local Ollama vision', hint: 'Uses an installed model on this laptop', base: 'http://127.0.0.1:11434', runtime: 'ollama_vision' },
];

function Icon({ name, size = 18 }: { name: string; size?: number }) {
  const common = { width: size, height: size, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 1.8, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const };
  const paths: Record<string, JSX.Element> = {
    grid: <><rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/></>,
    cpu: <><rect x="5" y="5" width="14" height="14" rx="2"/><rect x="9" y="9" width="6" height="6"/><path d="M9 1v4M15 1v4M9 19v4M15 19v4M1 9h4M1 15h4M19 9h4M19 15h4"/></>,
    shield: <><path d="M12 3 20 6v5c0 5-3.4 8.4-8 10-4.6-1.6-8-5-8-10V6l8-3Z"/><path d="m8.5 12 2.2 2.2 4.8-5"/></>,
    nodes: <><circle cx="6" cy="12" r="3"/><circle cx="18" cy="6" r="3"/><circle cx="18" cy="18" r="3"/><path d="m8.7 10.6 6.6-3.2M8.7 13.4l6.6 3.2"/></>,
    network: <><rect x="3" y="4" width="7" height="5" rx="1"/><rect x="14" y="15" width="7" height="5" rx="1"/><path d="M10 6.5h2a4 4 0 0 1 4 4v4.5M14 17.5h-2a4 4 0 0 1-4-4V9"/></>,
    plus: <><path d="M12 5v14M5 12h14"/></>,
    logout: <><path d="M10 17l5-5-5-5M15 12H3"/><path d="M14 4h5v16h-5"/></>,
    refresh: <><path d="M20 11a8 8 0 0 0-14.6-4L3 10"/><path d="M3 5v5h5M4 13a8 8 0 0 0 14.6 4L21 14"/><path d="M21 19v-5h-5"/></>,
    trash: <><path d="M4 7h16M10 11v6M14 11v6M6 7l1 14h10l1-14M9 7V4h6v3"/></>,
    copy: <><rect x="9" y="9" width="11" height="11" rx="2"/><path d="M15 9V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h4"/></>,
    lock: <><rect x="5" y="10" width="14" height="11" rx="2"/><path d="M8 10V7a4 4 0 0 1 8 0v3"/></>,
    check: <><path d="m5 12 4 4L19 6"/></>,
    warning: <><path d="M12 3 2.7 20h18.6L12 3Z"/><path d="M12 9v5M12 17h.01"/></>,
    eye: <><path d="M2 12s3.5-6 10-6 10 6 10 6-3.5 6-10 6S2 12 2 12Z"/><circle cx="12" cy="12" r="2.5"/></>,
    upload: <><path d="M12 16V4M7 9l5-5 5 5M4 20h16"/></>,
    x: <><path d="m6 6 12 12M18 6 6 18"/></>,
    link: <><path d="M10 13a5 5 0 0 0 7.1.1l2-2a5 5 0 0 0-7.1-7.1l-1.2 1.2"/><path d="M14 11a5 5 0 0 0-7.1-.1l-2 2a5 5 0 0 0 7.1 7.1l1.2-1.2"/></>,
  };
  return <svg {...common} aria-hidden="true">{paths[name] || paths.grid}</svg>;
}

async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const response = await fetch(path, { credentials: 'include', ...options, headers: { Accept: 'application/json', ...(options.headers || {}) } });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) throw { message: body.detail || body.message || `Request failed (${response.status})`, status: response.status } as ApiFailure;
  return body as T;
}

function formatUptime(seconds: number) {
  if (!Number.isFinite(seconds)) return '—';
  const days = Math.floor(seconds / 86400); const hours = Math.floor((seconds % 86400) / 3600); const mins = Math.floor((seconds % 3600) / 60);
  return days ? `${days}d ${hours}h` : hours ? `${hours}h ${mins}m` : `${mins}m`;
}
function prettyTask(task: string) { return TASKS.find((item) => item.id === task)?.label || task.replace(/_/g, ' '); }
function copyText(value: string, setNotice: (message: string) => void) { navigator.clipboard?.writeText(value).then(() => setNotice('Copied to clipboard')).catch(() => setNotice('Copy unavailable in this browser')); }

function Login({ onLogin, error, busy }: { onLogin: (password: string) => void; error: string; busy: boolean }) {
  const [password, setPassword] = useState('');
  return <main className="login-shell"><div className="login-card">
    <div className="brand-mark large">VS</div><p className="eyebrow">LOCAL HUB / ADMIN</p><h1>Welcome back.</h1><p className="muted">Sign in to manage your V-Sense Hub on this computer.</p>
    <form onSubmit={(event) => { event.preventDefault(); onLogin(password); }} className="login-form"><label>Admin password<input type="password" autoFocus value={password} onChange={(event) => setPassword(event.target.value)} placeholder="Enter your password" autoComplete="current-password" /></label>{error && <div className="inline-error"><Icon name="warning" size={16}/>{error}</div>}<button className="button primary full" disabled={busy || !password}>{busy ? 'Signing in…' : 'Sign in'}<span>→</span></button></form>
    <div className="login-note"><Icon name="lock" size={16}/><span>Loopback admin access only. Your password stays with the local Hub.</span></div>
  </div></main>;
}

function StatusPill({ status }: { status: ModelStatus }) {
  const labels: Record<ModelStatus, string> = { READY: 'Ready', UNTESTED: 'Not tested', FAILED: 'Failed' };
  return <span className={`status-pill ${status.toLowerCase()}`}><span className="status-dot" />{labels[status]}</span>;
}

function ModelCard({ model, onTest, onToggle, onDelete, onReuse }: { model: HubModel; onTest: () => void; onToggle: () => void; onDelete: () => void; onReuse: () => void }) {
  const isLocal = model.runtime === 'tflite_yolo';
  return <article className={`model-card ${model.active ? 'is-active' : ''}`}>
    <div className="model-card-top"><div className={`provider-logo ${model.provider}`}>{model.provider === 'nvidia' ? 'N' : model.provider === 'gemini' ? 'G' : model.provider === 'xai' ? 'x' : model.provider === 'local' ? '⌂' : '↗'}</div><div className="model-heading"><div className="model-title-line"><h3>{model.name || 'Unnamed model'}</h3>{model.active && <span className="active-label">ACTIVE</span>}</div><p>{model.provider.toUpperCase()} <span className="separator">·</span> {model.version || (isLocal ? 'TFLite YOLO' : model.runtime)}</p></div><StatusPill status={model.status} /></div>
    <div className="model-details"><div><span>Endpoint</span><strong className="truncate">{isLocal ? (model.file_name || 'Local runtime') : (model.base_url || 'Not configured')}</strong></div><div><span>Access</span><strong>{model.has_key ? 'Credential stored' : isLocal ? 'On-device file' : 'No key'}</strong></div></div>
    <div className="task-row">{model.tasks.length ? model.tasks.map((task) => <span className="task-chip" key={task}>{prettyTask(task)}</span>) : <span className="empty-chip">No tasks assigned</span>}</div>
    {model.detail && <p className={`model-detail ${model.status === 'FAILED' ? 'danger-text' : ''}`}>{model.detail}</p>}
    <div className="model-actions"><button className="button subtle" onClick={onTest}><Icon name="refresh" size={15}/>{model.status === 'UNTESTED' ? 'Test connection' : 'Test again'}</button><button className="button subtle" onClick={onReuse}><Icon name="plus" size={15}/>Use for other tasks</button><button className="icon-button danger-hover" aria-label={`Delete ${model.name}`} onClick={onDelete}><Icon name="trash" size={16}/></button>{model.status === 'READY' && <button className={`button ${model.active ? 'outline' : 'primary'} activate-button`} onClick={onToggle}>{model.active ? 'Deactivate' : 'Activate'}</button>}</div>
  </article>;
}

function ModelModal({ mode, models, initialModelId, onClose, onSaved, csrf, notice }: { mode: 'new' | 'reuse'; models: HubModel[]; initialModelId?: string; onClose: () => void; onSaved: () => void; csrf: string; notice: (message: string) => void }) {
  const reusable = models;
  const source = mode === 'reuse' ? (reusable.find((model) => model.id === initialModelId) || reusable[0]) : undefined;
  const [provider, setProvider] = useState<Provider>(source?.provider || 'nvidia');
  const [reuseId, setReuseId] = useState(source?.id || '');
  const [name, setName] = useState(mode === 'reuse' && source ? source.name : '');
  const [baseUrl, setBaseUrl] = useState(source?.base_url || PROVIDERS[0].base);
  const [runtime, setRuntime] = useState<Runtime>(source?.runtime || 'openai_chat');
  const [key, setKey] = useState('');
  const [credentialSource, setCredentialSource] = useState('');
  const credentialOptions = models.filter(m => m.has_key && m.base_url.replace(/\/$/, '') === baseUrl.trim().replace(/\/$/, ''));
  const [tasks, setTasks] = useState<Task[]>(source?.tasks || ['general_chat']);
  const [acceptsImages, setAcceptsImages] = useState(source?.accepts_images || false);
  const [busy, setBusy] = useState(false);
  const selectedSource = models.find((model) => model.id === reuseId);
  const chooseProvider = (next: Provider) => { setCredentialSource(''); setProvider(next); const preset = PROVIDERS.find((item) => item.id === next)!; setBaseUrl(preset.base); setRuntime(preset.runtime); setAcceptsImages(next === 'local'); if (next === 'local') setTasks(['scene_description', 'vqa', 'ocr']); };
  const toggleTask = (task: Task) => setTasks((current) => current.includes(task) ? current.filter((item) => item !== task) : [...current, task]);
  const submit = async (event: FormEvent) => { event.preventDefault(); setBusy(true); try {
    const payload: Record<string, unknown> = { name: name.trim(), provider, base_url: baseUrl.trim(), runtime, accepts_images: acceptsImages, tasks };
    if (key.trim()) payload.key = key.trim(); if (mode === 'reuse') payload.reuse_model_id = reuseId; else if (credentialSource && credentialOptions.some(m => m.id === credentialSource)) payload.reuse_model_id = credentialSource;
    if (mode === 'reuse') {
      await request(`/admin/models/${reuseId}`, { method: 'PATCH', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf }, body: JSON.stringify({ tasks }) });
    } else {
      await request('/admin/models', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf }, body: JSON.stringify(payload) });
    } notice(mode === 'reuse' ? 'Tasks added to the model' : 'Model saved'); onSaved();
  } catch (error) { notice((error as ApiFailure).message || 'Could not save model'); } finally { setBusy(false); } };
  return <div className="modal-backdrop" role="presentation" onMouseDown={(event) => event.target === event.currentTarget && onClose()}><section className="modal" role="dialog" aria-modal="true" aria-labelledby="model-modal-title"><div className="modal-header"><div><p className="eyebrow">MODEL CONNECTOR</p><h2 id="model-modal-title">{mode === 'reuse' ? 'Use a model for more tasks' : 'Add a model'}</h2></div><button className="icon-button" onClick={onClose} aria-label="Close"><Icon name="x"/></button></div><form onSubmit={submit}>
    {mode === 'reuse' ? <label>Existing ready model<select value={reuseId} onChange={(event) => { setReuseId(event.target.value); const item = models.find((model) => model.id === event.target.value); if (item) { setTasks(item.tasks); setProvider(item.provider); setName(item.name); setBaseUrl(item.base_url); setRuntime(item.runtime); setAcceptsImages(item.accepts_images); } }}>{reusable.map((model) => <option key={model.id} value={model.id}>{model.name} · {model.provider}</option>)}</select></label> : <div className="provider-grid">{PROVIDERS.map((item) => <button type="button" className={`provider-option ${provider === item.id ? 'selected' : ''}`} key={item.id} onClick={() => chooseProvider(item.id)}><span className={`provider-logo small ${item.id}`}>{item.id === 'nvidia' ? 'N' : item.id === 'gemini' ? 'G' : item.id === 'xai' ? 'x' : item.id === 'local' ? '⌂' : '↗'}</span><span><strong>{item.label}</strong><small>{item.hint}</small></span></button>)}</div>}
    <div className="form-grid"><label>Model name<input required value={name} onChange={(event) => setName(event.target.value)} placeholder={mode === 'reuse' ? selectedSource?.name : 'e.g. meta/llama-3.1-8b-instruct'} /></label><label>Runtime<select value={runtime} onChange={(event) => setRuntime(event.target.value as Runtime)}><option value="openai_chat">OpenAI-compatible chat</option><option value="xai_responses">xAI Responses</option><option value="tflite_yolo">TFLite YOLO</option><option value="ollama_vision">Local Ollama vision</option></select></label></div>
    <label>Base URL<input value={baseUrl} onChange={(event) => setBaseUrl(event.target.value)} placeholder="https://…" disabled={provider === 'local'} /></label>
    {provider === 'local' && mode === 'new' && <p className="callout">Enter the tag of an installed local model, such as moondream:latest.</p>}{provider !== 'local' && mode === 'new' && credentialOptions.length > 0 && <label>Saved provider credential<select value={credentialSource} onChange={e => setCredentialSource(e.target.value)}><option value="">Enter a new key</option>{credentialOptions.map(m => <option key={m.id} value={m.id}>Reuse key from {m.name}</option>)}</select></label>}{provider !== 'local' && !(mode === 'new' && credentialSource && credentialOptions.some(m => m.id === credentialSource)) && <label>API key <span className="label-hint">optional when reusing a stored credential</span><input type="password" value={key} onChange={(event) => setKey(event.target.value)} placeholder={mode === 'reuse' ? 'Leave blank to reuse securely' : 'Paste key; it is sent only to the Hub'} autoComplete="new-password" /></label>}
    <fieldset><legend>Capabilities</legend><div className="task-selector">{TASKS.map((task) => { const allowed = runtime === 'tflite_yolo' ? task.id === 'object_detection' || task.id === 'scene_description' : task.id !== 'object_detection'; return <label className={`task-option ${tasks.includes(task.id) ? 'selected' : ''} ${!allowed ? 'disabled' : ''}`} key={task.id}><input type="checkbox" checked={tasks.includes(task.id)} disabled={!allowed} onChange={() => toggleTask(task.id)}/><span><strong>{task.label}</strong><small>{task.description}</small></span></label>; })}</div>{runtime === 'tflite_yolo' && <p className="callout"><Icon name="eye" size={16}/>TFLite YOLO supports object detection and detection-only scene summaries. It cannot perform arbitrary VQA, OCR, or chat.</p>}{provider !== 'local' && <label className="check-row"><input type="checkbox" checked={acceptsImages} onChange={(event) => setAcceptsImages(event.target.checked)}/><span>This model accepts image inputs</span></label>}</fieldset>
    <div className="modal-footer"><button type="button" className="button subtle" onClick={onClose}>Cancel</button><button className="button primary" disabled={busy || !name.trim() || !tasks.length || (mode === 'reuse' && !reuseId) || (mode === 'new' && provider === 'local' && runtime !== 'ollama_vision')}>{busy ? 'Saving…' : mode === 'reuse' ? 'Assign tasks' : 'Save model'}</button></div>
  </form></section></div>;
}

function App() {
  const [auth, setAuth] = useState<'checking' | 'loggedout' | 'loggedin'>('checking');
  const [csrf, setCsrf] = useState(''); const [loginError, setLoginError] = useState(''); const [loginBusy, setLoginBusy] = useState(false);
  const [hub, setHub] = useState<HubState | null>(null); const [loading, setLoading] = useState(false); const [refreshing, setRefreshing] = useState(false); const [error, setError] = useState(''); const [noticeText, setNoticeText] = useState('');
  const [modal, setModal] = useState<'new' | 'reuse' | null>(null); const [reuseModelId, setReuseModelId] = useState<string | undefined>(undefined); const [pairing, setPairing] = useState<PairingInvite | null>(null); const [pairingBusy, setPairingBusy] = useState(false); const [uploadBusy, setUploadBusy] = useState(false); const fileRef = useRef<HTMLInputElement>(null);
  const notice = (message: string) => { setNoticeText(message); window.setTimeout(() => setNoticeText(''), 3500); };
  const loadState = async (first = false) => { first ? setLoading(true) : setRefreshing(true); setError(''); try { const state = await request<HubState>('/admin/state'); setHub(state); if (state.csrf) setCsrf(state.csrf); setAuth('loggedin'); } catch (caught) { const failure = caught as ApiFailure; if (failure.status === 401) setAuth('loggedout'); else { setError(failure.message || 'The local Hub could not be reached'); setAuth('loggedin'); } } finally { setLoading(false); setRefreshing(false); } };
  useEffect(() => { loadState(true); }, []);
  const login = async (password: string) => { setLoginBusy(true); setLoginError(''); try { const result = await request<{ csrf: string }>('/admin/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ password }) }); setCsrf(result.csrf); setAuth('loggedin'); await loadState(true); } catch (caught) { setLoginError((caught as ApiFailure).message || 'Incorrect password or login unavailable'); } finally { setLoginBusy(false); } };
  const mutate = async (path: string, options: RequestInit = {}) => request(path, { ...options, headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf, ...(options.headers || {}) } });
  const handlePolicy = async (policy: Policy) => { if (!hub || policy === hub.policy) return; try { await mutate('/admin/policy', { method: 'PUT', body: JSON.stringify({ policy }) }); setHub({ ...hub, policy }); notice(policy === 'OFFLINE_ONLY' ? 'Offline-only mode enabled' : 'Auto mode enabled'); } catch (caught) { notice((caught as ApiFailure).message || 'Could not update policy'); } };
  const handleTest = async (id: string) => { try { const model = await mutate(`/admin/models/${id}/test`, { method: 'POST' }) as HubModel; setHub((current) => current ? { ...current, models: current.models.map((item) => item.id === id ? model : item) } : current); notice(model.status === 'READY' ? 'Model is ready' : 'Model test failed'); } catch (caught) { notice((caught as ApiFailure).message || 'Model test could not run'); } };
  const handleToggle = async (model: HubModel) => { try { const updated = await mutate(`/admin/models/${model.id}`, { method: 'PATCH', body: JSON.stringify({ active: !model.active }) }) as HubModel; setHub((current) => current ? { ...current, models: current.models.map((item) => item.id === model.id ? updated : item) } : current); notice(updated.active ? `${updated.name} activated` : `${updated.name} deactivated`); } catch (caught) { notice((caught as ApiFailure).message || 'Could not update model'); } };
  const handleDelete = async (model: HubModel) => { if (!window.confirm(`Remove ${model.name}? Credential cleanup is reference-aware.`)) return; try { await mutate(`/admin/models/${model.id}`, { method: 'DELETE' }); await loadState(); notice('Model removed'); } catch (caught) { notice((caught as ApiFailure).message || 'Could not remove model'); } };
  const handleUpload = async (event: React.ChangeEvent<HTMLInputElement>) => { const file = event.target.files?.[0]; event.target.value = ''; if (!file) return; const name = file.name.replace(/\.[^.]+$/, '') || 'Local YOLO model'; const form = new FormData(); form.append('file', file); form.append('name', name); form.append('tasks', JSON.stringify(['object_detection', 'scene_description'])); setUploadBusy(true); try { await request('/admin/models/upload', { method: 'POST', headers: { 'X-CSRF-Token': csrf }, body: form }); await loadState(); notice('TFLite model uploaded for validation'); } catch (caught) { notice((caught as ApiFailure).message || 'TFLite upload failed'); } finally { setUploadBusy(false); } };
  const createPairing = async () => { setPairingBusy(true); try { const result = await mutate('/admin/pairing', { method: 'POST', body: JSON.stringify({ name: 'V-Sense Hub' }) }) as PairingInvite; setPairing(result); } catch (caught) { notice((caught as ApiFailure).message || 'Could not create pairing invite'); } finally { setPairingBusy(false); } };
  const revoke = async (id: string) => { if (!window.confirm('Revoke this device immediately?')) return; try { await mutate(`/admin/devices/${id}`, { method: 'DELETE' }); await loadState(); notice('Device revoked'); } catch (caught) { notice((caught as ApiFailure).message || 'Could not revoke device'); } };
  const activeModels = useMemo(() => hub?.models.filter((model) => model.active) || [], [hub]);
  if (auth === 'checking') return <main className="loading-shell"><div className="spinner"/><p>Connecting to local Hub…</p></main>;
  if (auth === 'loggedout') return <Login onLogin={login} error={loginError} busy={loginBusy}/>;
  return <div className="app-shell"><aside className="sidebar"><div className="brand"><div className="brand-mark">VS</div><div><strong>V-Sense</strong><span>LOCAL HUB</span></div></div><div className="sidebar-rule"/><nav><a className="nav-item active" href="#overview"><Icon name="grid"/>Overview</a><a className="nav-item" href="#models"><Icon name="cpu"/>Models<span className="nav-count">{hub?.models.length ?? '—'}</span></a><a className="nav-item" href="#devices"><Icon name="nodes"/>Devices<span className="nav-count">{hub?.devices.length ?? '—'}</span></a><a className="nav-item" href="#network"><Icon name="network"/>Pairing & network</a><a className="nav-item" href="#received"><Icon name="upload"/>Received Files</a></nav><div className="sidebar-bottom"><div className="security-note"><Icon name="shield" size={16}/><div><strong>Private by default</strong><span>Admin is loopback-only</span></div></div><button className="nav-item logout" onClick={async () => { await mutate('/admin/logout', { method: 'POST' }).catch(() => undefined); setAuth('loggedout'); }}><Icon name="logout"/>Sign out</button></div></aside>
    <div className="main-area"><header className="topbar"><div><p className="eyebrow">ADMIN CONSOLE</p><h1 id="overview">Hub overview</h1></div><div className="topbar-actions"><span className="connection-indicator"><span className={`status-dot ${hub?.health.status === 'ok' ? 'online' : ''}`}/>{hub?.health.status === 'ok' ? 'Hub running' : 'Hub status unavailable'}</span><button className="icon-button" onClick={() => loadState()} aria-label="Refresh state" title="Refresh state"><Icon name="refresh" size={17}/></button></div></header>
      {error && <div className="page-error"><Icon name="warning" size={18}/><span>{error}</span><button onClick={() => loadState()}>Retry</button></div>}
      <main className="content"><section className="hero-row"><div><p className="eyebrow amber">PRIVATE COMPUTER RUNTIME</p><h2>Good to see you.</h2><p className="muted">A clear view of what your Hub can do right now.</p></div><div className="policy-switch"><span className="policy-caption">Network policy</span><div className="segmented"><button className={hub?.policy === 'OFFLINE_ONLY' ? 'selected' : ''} onClick={() => handlePolicy('OFFLINE_ONLY')}><span className="policy-dot offline"/>Offline-only</button><button className={hub?.policy === 'AUTO' ? 'selected' : ''} onClick={() => handlePolicy('AUTO')}><span className="policy-dot auto"/>Auto</button></div><p>{hub?.policy === 'OFFLINE_ONLY' ? 'Cloud calls are blocked, even if internet exists.' : 'Cloud calls are allowed through configured providers.'}</p></div></section>
        <section className="metric-grid"><div className="metric-card"><div className="metric-icon amber-bg"><Icon name="cpu" size={19}/></div><div><span>Active models</span><strong>{hub ? activeModels.length : '—'}</strong><small>{hub ? `${hub.models.length} registered` : 'Waiting for state'}</small></div></div><div className="metric-card"><div className="metric-icon green-bg"><Icon name="nodes" size={19}/></div><div><span>Paired devices</span><strong>{hub ? hub.devices.filter(d => !d.revoked).length : '—'}</strong><small>{hub ? 'Authenticated clients' : 'Waiting for state'}</small></div></div><div className="metric-card"><div className="metric-icon blue-bg"><Icon name="shield" size={19}/></div><div><span>Policy</span><strong className="metric-policy">{hub?.policy === 'OFFLINE_ONLY' ? 'Offline' : hub?.policy === 'AUTO' ? 'Auto' : '—'}</strong><small>{hub?.policy === 'OFFLINE_ONLY' ? 'No provider calls' : hub?.policy === 'AUTO' ? 'Online permitted' : 'Waiting for state'}</small></div></div><div className="metric-card"><div className="metric-icon purple-bg"><Icon name="network" size={19}/></div><div><span>Hub uptime</span><strong>{hub ? formatUptime(hub.health.uptime_s) : '—'}</strong><small>{hub?.health.hostname || 'Waiting for state'}</small></div></div></section>
        <section className="section-block" id="models"><div className="section-heading"><div><p className="eyebrow">CONNECTORS</p><h2>Models</h2><p className="muted">Test a connector before activating it. Only ready models can serve devices.</p></div><div className="heading-actions"><button className="button subtle" onClick={() => fileRef.current?.click()} disabled={uploadBusy}><Icon name="upload" size={16}/>{uploadBusy ? 'Uploading…' : 'Upload TFLite'}</button><input ref={fileRef} type="file" hidden accept=".tflite,application/octet-stream" onChange={handleUpload}/><button className="button primary" onClick={() => { setReuseModelId(undefined); setModal('new'); }}><Icon name="plus" size={16}/>Add model</button></div></div>{loading ? <div className="loading-card"><div className="spinner small"/>Loading model registry…</div> : hub?.models.length ? <div className="model-grid">{hub.models.map((model) => <ModelCard key={model.id} model={model} onTest={() => handleTest(model.id)} onToggle={() => handleToggle(model)} onDelete={() => handleDelete(model)} onReuse={() => { setReuseModelId(model.id); setModal('reuse'); }}/>)}</div> : <div className="empty-card"><div className="empty-icon"><Icon name="cpu" size={22}/></div><h3>No models registered</h3><p>Add a provider connector or upload a compatible TFLite YOLO file. The Hub will not show placeholder models.</p><div><button className="button primary" onClick={() => { setReuseModelId(undefined); setModal('new'); }}><Icon name="plus" size={16}/>Add your first model</button></div></div>}</section>
        <section className="two-column"><div className="panel" id="devices"><div className="panel-heading"><div><p className="eyebrow">ACCESS</p><h2>Devices</h2></div><span className="count-badge">{hub?.devices.length ?? '—'}</span></div>{hub?.devices.length ? <div className="device-list">{hub.devices.map((device) => <div className="device-row" key={device.id}><div className="device-avatar"><Icon name="nodes" size={18}/></div><div className="device-info"><strong>{device.name || 'Unnamed device'}</strong><span>{device.revoked ? 'Revoked' : `Last seen ${device.last_seen ? new Date(device.last_seen * 1000).toLocaleString() : 'not reported'}`} </span></div><button className="button subtle danger-text" onClick={() => revoke(device.id)}>Revoke</button></div>)}</div> : <div className="panel-empty"><Icon name="nodes" size={22}/><p>No devices paired yet.</p><span>Pair a phone to expose Hub capabilities.</span></div>}</div><div className="panel" id="network"><div className="panel-heading"><div><p className="eyebrow">LOCAL ACCESS</p><h2>Pairing & network</h2></div><Icon name="lock" size={18}/></div><div className="network-info"><div className="address-block"><span>Private addresses</span>{hub?.network.addresses?.length ? hub.network.addresses.map((address) => <code key={address}>{address}:{hub.network.device_port}</code>) : <em>Not reported by Hub</em>}</div><div className="address-block"><span>Certificate SHA-256</span><code className="hash">{hub?.network.certificate_sha256 || 'Not reported by Hub'}</code></div><div className="radio-status"><span>Wi-Fi Direct <b>{hub?.network.wifi_direct || '—'}</b></span><span>Scene radio <b>Windows Bluetooth bridge</b></span></div><button className="button primary full" onClick={createPairing} disabled={pairingBusy}><Icon name="link" size={16}/>{pairingBusy ? 'Creating invite…' : 'Create pairing invite'}</button>{pairing && <div className="invite-card"><div className="invite-top"><strong>One-use invite</strong><span>Expires in {pairing.expires_in}s</span></div><code>{pairing.invitation}</code><button className="button subtle full" onClick={() => copyText(pairing.invitation, notice)}><Icon name="copy" size={15}/>Copy invitation</button><small>Share this only with the intended V-Sense device. The certificate is pinned by the client.</small></div>}</div></div></section>
        <section className="section-block capability-section"><div className="section-heading"><div><p className="eyebrow">ROUTING</p><h2>Available capabilities</h2><p className="muted">Reported by the Hub; no capability is inferred from a connector label.</p></div></div>{hub?.capabilities.length ? <div className="capability-table"><div className="table-head"><span>Capability</span><span>Source</span><span>Model</span></div>{hub.capabilities.map((capability, index) => <div className="table-row" key={`${capability.task}-${index}`}><strong>{prettyTask(capability.task)}</strong><span className={`source-tag ${capability.source === 'LOCAL_HUB' ? 'local' : 'cloud'}`}>{capability.source === 'LOCAL_HUB' ? 'Local Hub' : 'Cloud via Hub'}</span><span>{hub.models.find((model) => model.id === capability.model_id)?.name || capability.model_id}</span></div>)}</div> : <div className="empty-inline"><Icon name="shield" size={18}/><span>No capabilities reported. Test and activate a compatible model to make one available.</span></div>}</section>
        <ReceivedFiles csrf={csrf} afterEnroll={() => { void loadState(); }}/><InferenceConsole csrf={csrf}/><section className="footer-grid"><div className="runtime-card"><div className="panel-heading"><div><p className="eyebrow">MACHINE</p><h2>Runtime details</h2></div><span className="status-pill ready"><span className="status-dot"/>Reported state</span></div><div className="runtime-grid"><div><span>Platform</span><strong>{hub?.health.platform || '—'}</strong></div><div><span>CPU count</span><strong>{hub?.health.cpu_count ?? '—'}</strong></div><div><span>Memory</span><strong>{hub ? `${Math.round(hub.health.ram_available_mb)} / ${Math.round(hub.health.ram_total_mb)} MB free` : '—'}</strong></div></div></div><div className="runtime-card logs-card"><div className="panel-heading"><div><p className="eyebrow">AUDIT</p><h2>Recent activity</h2></div></div>{hub?.logs.length ? <div className="log-list">{hub.logs.slice(0, 5).map((log, index) => <div className="log-row" key={index}><span>{log.time ? new Date(log.time * 1000).toLocaleTimeString() : '—'}</span><strong>{log.task ? prettyTask(log.task) : 'Hub event'}</strong><span>{log.source || '—'} {log.ok ? 'OK' : 'Failed'}</span><span>{log.elapsed_ms != null ? `${log.elapsed_ms} ms` : '—'}</span></div>)}</div> : <div className="panel-empty compact"><Icon name="check" size={20}/><p>No activity reported yet.</p><span>Inference audit events will appear here.</span></div>}</div></section>
      </main><footer className="page-footer"><span>V-Sense local Hub · No external requests from this dashboard</span><span>{hub?.health.hostname || 'Local runtime'}</span></footer></div>{modal && <ModelModal mode={modal} models={hub?.models || []} initialModelId={reuseModelId} csrf={csrf} onClose={() => setModal(null)} onSaved={() => { setModal(null); loadState(); }} notice={notice}/>} {noticeText && <div className="toast"><Icon name="check" size={16}/>{noticeText}</div>}
  </div>;
}

createRoot(document.getElementById('root')!).render(<App />);
