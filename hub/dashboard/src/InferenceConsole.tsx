import { useState } from 'react';

export default function InferenceConsole({ csrf }: { csrf: string }) {
  const [task, setTask] = useState('scene_description');
  const [prompt, setPrompt] = useState('Describe essential surroundings concisely.');
  const [image, setImage] = useState<string | null>(null);
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState('');
  const [source, setSource] = useState('');
  const [error, setError] = useState('');
  async function selectImage(file?: File) {
    setError(''); setImage(null); setName('');
    if (!file) return;
    if (!['image/jpeg', 'image/png'].includes(file.type) || file.size > 1_048_576) { setError('Choose a JPEG/PNG image no larger than 1 MB.'); return; }
    const reader = new FileReader();
    reader.onload = () => { setImage(String(reader.result).split(',')[1]); setName(file.name); };
    reader.onerror = () => setError('The selected image could not be read.');
    reader.readAsDataURL(file);
  }
  async function run() {
    setBusy(true); setError(''); setResult(''); setSource('');
    try {
      const response = await fetch('/admin/inference', { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf }, body: JSON.stringify({ task, prompt, image_b64: image }) });
      const data = await response.json();
      if (!response.ok) throw new Error(typeof data.detail === 'string' ? data.detail : 'Request failed.');
      if (!data.ok) throw new Error(data.detail || 'No compatible executor succeeded.');
      setResult(data.text); setSource(`${data.source} · ${data.elapsed_ms} ms · ${data.detail}`);
    } catch (e) { setError(e instanceof Error ? e.message : 'The Hub request failed.'); }
    finally { setBusy(false); }
  }
  return <section className="section-block" id="inference"><div className="section-heading"><div><p className="eyebrow">REAL EXECUTOR TEST</p><h2>Try a request</h2><p className="muted">Only your selected image is sent. No camera stream or automatic upload.</p></div></div><div className="runtime-card"><div className="console-fields"><label>Task<select value={task} onChange={e => setTask(e.target.value)}><option value="scene_description">Scene description</option><option value="object_detection">Object detection</option><option value="ocr">OCR</option><option value="vqa">Visual Q&amp;A</option><option value="general_chat">General chat</option></select></label><label>Prompt<input value={prompt} onChange={e => setPrompt(e.target.value)} maxLength={8000}/></label><label>Image · JPEG/PNG, up to 1 MB<input type="file" accept="image/jpeg,image/png" onChange={e => selectImage(e.target.files?.[0])}/></label></div>{name && <p className="muted">Selected: {name}</p>}<button className="button primary" onClick={run} disabled={busy || (task !== 'general_chat' && !image)}>{busy ? 'Processing…' : 'Run request'}</button>{error && <p role="alert" className="danger-text">{error}</p>}{result && <div role="status"><p>{result}</p><p className="muted">{source}</p></div>}</div></section>;
}
