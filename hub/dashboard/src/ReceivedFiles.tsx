import { useEffect, useState } from 'react';

type Scene = {
  id: string; device: string; created: number; size_bytes: number;
  status: 'WAITING' | 'PROCESSING' | 'READY'; source: string | null; detail: string; text: string;
};

export default function ReceivedFiles({ csrf, afterEnroll }: { csrf: string; afterEnroll: () => void }) {
  const [scenes, setScenes] = useState<Scene[]>([]);
  const [preview, setPreview] = useState<string | null>(null);
  const [refreshError, setRefreshError] = useState('');
  const [actionError, setActionError] = useState('');
  const [removing, setRemoving] = useState<string | null>(null);
  const [name, setName] = useState('V-Sense sender');
  const [code, setCode] = useState('');
  const [mailboxCode, setMailboxCode] = useState('');
  const [enrolling, setEnrolling] = useState(false);

  useEffect(() => {
    const abort = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function refresh() {
      try {
        const response = await fetch('/admin/received', { signal: abort.signal });
        if (!response.ok) throw new Error('Could not load received files.');
        const files: Scene[] = await response.json();
        if (abort.signal.aborted) return;
        setScenes(files);
        setRefreshError('');
      } catch {
        if (!abort.signal.aborted) setRefreshError('Could not load received files.');
      } finally {
        if (!abort.signal.aborted) timer = setTimeout(refresh, 3000);
      }
    }
    void refresh();
    return () => { abort.abort(); clearTimeout(timer); };
  }, []);

  async function enroll() {
    setEnrolling(true);
    setCode('');
    setActionError('');
    try {
      const response = await fetch('/admin/mesh/enroll', {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf },
        body: JSON.stringify({ name: name.trim() }),
      });
      if (!response.ok) throw new Error();
      setCode((await response.json()).enrollment);
      afterEnroll();
    } catch {
      setActionError('Could not enroll the phone.');
    } finally {
      setEnrolling(false);
    }
  }

  async function remove(id: string) {
    setRemoving(id);
    setActionError('');
    try {
      const response = await fetch('/admin/received/' + id, {
        method: 'DELETE', headers: { 'X-CSRF-Token': csrf },
      });
      if (!response.ok && response.status !== 404) throw new Error();
      setScenes(current => current.filter(file => file.id !== id));
      if (preview === id) setPreview(null);
    } catch {
      setActionError('Could not remove the received file.');
    } finally {
      setRemoving(null);
    }
  }

  async function showMailboxCode() {
    setActionError('');
    try {
      const response = await fetch('/admin/mailbox-setup');
      if (!response.ok) throw new Error();
      setMailboxCode(btoa(JSON.stringify(await response.json())));
    } catch {
      setActionError('Start the laptop mailbox to generate its connection code.');
    }
  }

  return <section className="section-block" id="received">
    <div className="section-heading"><div><h2>Received Files</h2>
      <p className="muted">Requests delivered by nearby radio relays. Hub files expire after 24 hours.</p></div></div>
    <form className="runtime-card" onSubmit={event => { event.preventDefault(); void enroll(); }}>
      <h3>Set up a sender phone</h3>
      <label>Phone name <input required maxLength={60} value={name} onChange={event => setName(event.target.value)} /></label>
      <button className="button subtle" disabled={enrolling || name.trim().length < 2}>Create Hub setup code</button>
      {code && <div>
        <p>Paste the private code into Radio files on the sender. It fills in the Hub connection and radio enrollment.</p>
        <textarea aria-label="Hub enrollment code" readOnly value={code} rows={3} onFocus={event => event.target.select()} />
        <button className="button subtle" type="button" onClick={() => {
          void navigator.clipboard.writeText(code).catch(() => setActionError('Select and copy the code from the text field.'));
        }}>Copy code</button>
        <button className="button subtle" type="button" onClick={() => setCode('')}>Hide code</button>
      </div>}
    </form>
    <div className="runtime-card">
      <h3>Set up a Guardian mailbox</h3>
      <button className="button subtle" type="button" onClick={() => { void showMailboxCode(); }}>Show mailbox setup code</button>
      {mailboxCode && <div>
        <textarea aria-label="Mailbox setup code" readOnly value={mailboxCode} rows={2} onFocus={event => event.target.select()} />
        <button className="button subtle" type="button" onClick={() => {
          void navigator.clipboard.writeText(mailboxCode).catch(() => setActionError('Select and copy the mailbox setup code.'));
        }}>Copy mailbox code</button>
      </div>}
    </div>
    {actionError && <p role="alert">{actionError}</p>}
    {refreshError && <p role="alert">{refreshError}</p>}
    {scenes.length === 0 && <div className="runtime-card"><p>No phone images received yet.</p></div>}
    {scenes.map(file => <article className="runtime-card received-file" key={file.id}>
      <div className="panel-heading"><div><h3>{file.device}</h3>
        <p className="muted">{new Date(file.created * 1000).toLocaleString()} · {file.size_bytes > 0 ? `${Math.ceil(file.size_bytes / 1024)} KB` : 'Text request'}</p></div>
        <span className="status-pill">{file.status === 'READY' ? 'Ready' : file.status === 'PROCESSING' ? 'Processing' : 'Waiting'}</span></div>
      <p className="muted">{file.detail}</p>
      {file.text && <p>{file.text}</p>}
      {file.source && <p className="muted">{file.source === 'CLOUD_VIA_HUB' ? 'NVIDIA via Hub internet' : 'Local Hub vision model'}</p>}
      <div className="heading-actions">
        {file.size_bytes > 0 && <button className="button subtle" onClick={() => setPreview(preview === file.id ? null : file.id)}>{preview === file.id ? 'Hide image' : 'View image'}</button>}
        <button className="button subtle danger-text" disabled={removing !== null} onClick={() => void remove(file.id)}>Remove file</button>
      </div>
      {preview === file.id && <img className="received-preview" src={'/admin/received/' + file.id + '/image'} alt="Scene image received from the paired phone" />}
    </article>)}
  </section>;
}
