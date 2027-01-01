package net.thevpc.naru.api.server;

/**
 * The built-in Web client served by {@link NaruHttpTurnServer}. It is deliberately a
 * single dependency-free HTML page: open the server root, paste the bearer token, pick a
 * session and chat. Responses stream over SSE, images can be attached, pending input
 * questions can be answered one by one, approvals can be decided and an active turn can
 * be cancelled. All API calls still go through the authenticated HTTP endpoints.
 */
public final class NaruWebAdapter {

    public static final String CONTENT_TYPE = "text/html; charset=utf-8";

    private NaruWebAdapter() {
    }

    public static boolean serves(String method, String path) {
        return "GET".equalsIgnoreCase(method) && ("/".equals(path) || "/web".equals(path) || "/index.html".equals(path));
    }

    public static String page() {
        return """
                <!doctype html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>NARU</title>
                <style>
                  :root { color-scheme: light dark; font-family: system-ui, -apple-system, "Segoe UI", sans-serif; }
                  body { margin: 0; background: #141518; color: #e9e9ec; display: flex; flex-direction: column; height: 100vh; }
                  header { padding: 12px 16px; border-bottom: 1px solid #2c2e33; display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
                  header strong { margin-right: auto; letter-spacing: .04em; }
                  input, button, textarea, select { font: inherit; border-radius: 6px; border: 1px solid #3a3d45; background: #1d1f24; color: #e9e9ec; padding: 7px 9px; }
                  button { cursor: pointer; background: #2b3445; }
                  button:hover { background: #36435a; }
                  button:disabled { opacity: .55; cursor: default; }
                  main { flex: 1; overflow: auto; padding: 16px; display: flex; flex-direction: column; gap: 10px; }
                  #log { display: flex; flex-direction: column; gap: 10px; }
                  #approvals, #pending { display: flex; flex-direction: column; gap: 6px; }
                  #approvals[hidden], #pending[hidden] { display: none; }
                  .approval, .pending-item { border: 1px solid #5a4a2a; background: #221d12; border-radius: 8px; padding: 8px 10px; display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
                  .pending-item { border-color: #34495e; background: #151d26; }
                  .approval span, .pending-item span { flex: 1; min-width: 240px; white-space: pre-wrap; }
                  .msg { max-width: 820px; padding: 10px 12px; border-radius: 8px; white-space: pre-wrap; line-height: 1.45; }
                  .user { align-self: flex-end; background: #2b3445; }
                  .agent { align-self: flex-start; background: #1d1f24; border: 1px solid #2c2e33; }
                  .agent.tool { border-color: #34495e; background: #151d26; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; }
                  .thinking { align-self: flex-start; color: #9da1aa; font-style: italic; background: transparent; border: 0; padding-left: 2px; }
                  .msg pre { margin: 8px 0; padding: 8px 10px; border-radius: 6px; background: #101216; border: 1px solid #2c2e33; overflow-x: auto; white-space: pre; }
                  .msg code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 90%; background: #101216; padding: 1px 4px; border-radius: 4px; }
                  .msg pre code { padding: 0; background: transparent; }
                  .md-head { font-weight: 700; margin: 6px 0 2px; }
                  .md-li { margin-left: 8px; }
                  .error { color: #ff9c9c; }
                  footer { display: flex; flex-direction: column; gap: 8px; padding: 12px 16px; border-top: 1px solid #2c2e33; }
                  footer textarea { resize: vertical; min-height: 44px; max-height: 180px; width: 100%; box-sizing: border-box; }
                  .composer-row { display: flex; gap: 8px; align-items: center; }
                  .composer-row textarea { flex: 1; }
                  .attach-row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; font-size: 12px; color: #9da1aa; }
                  .chip { display: inline-flex; gap: 4px; align-items: center; border: 1px solid #3a3d45; border-radius: 12px; padding: 2px 6px 2px 9px; color: #d7d9df; }
                  .chip button { padding: 0 5px; border: 0; background: transparent; }
                  label { font-size: 12px; color: #9da1aa; }
                  .section-head { font-size: 12px; color: #9da1aa; letter-spacing: .04em; text-transform: uppercase; }
                </style>
                </head>
                <body>
                <header>
                  <strong>NARU</strong>
                  <label>Token <input id="token" type="password" placeholder="bearer token" size="22"></label>
                  <label>Session <input id="session" list="sessionOptions" placeholder="session id" size="16"></label>
                  <datalist id="sessionOptions"></datalist>
                  <label>Model <select id="model"><option value="">Default model</option></select></label>
                  <button id="connect">Connect</button>
                  <button id="newSession">New</button>
                  <button id="renameSession">Rename</button>
                  <button id="deleteSession">Delete</button>
                  <button id="approvalsBtn">Approvals</button>
                </header>
                <main>
                  <section id="pending" hidden>
                    <div class="section-head">Pending questions</div>
                    <div id="pendingList"></div>
                  </section>
                  <section id="approvals" hidden></section>
                  <div id="log"></div>
                </main>
                <footer>
                  <div class="attach-row">
                    <label>Images <input id="files" type="file" accept="image/*" multiple></label>
                    <span id="filesInfo"></span>
                    <label>Text files <input id="textFiles" type="file" multiple></label>
                    <span id="textFilesInfo"></span>
                  </div>
                  <div class="composer-row">
                    <textarea id="prompt" placeholder="Ask NARU… (Enter to send, Shift+Enter for newline)"></textarea>
                    <button id="send">Send</button>
                    <button id="cancel">Cancel</button>
                  </div>
                </footer>
                <script>
                const $ = id => document.getElementById(id);
                const log = $('log');
                const approvals = $('approvals');
                const pendingSection = $('pending');
                const pendingList = $('pendingList');
                const state = {
                  token: localStorage.getItem('naru.token') || '',
                  session: localStorage.getItem('naru.session') || '',
                  pending: [], answerRequestId: null, images: [], textFiles: [], sending: false
                };
                $('token').value = state.token;
                $('session').value = state.session;
                function escapeHtml(text) {
                  return String(text == null ? '' : text)
                    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
                }
                function renderMarkdown(text) {
                  const codeBlocks = [];
                  let source = String(text == null ? '' : text);
                  source = source.replace(/```[^\\n`]*\\n?([\\s\\S]*?)```/g, (m, code) => {
                    codeBlocks.push('<pre><code>' + escapeHtml(code) + '</code></pre>');
                    return '@@NARU_CODE_' + (codeBlocks.length - 1) + '@@';
                  });
                  source = escapeHtml(source);
                  source = source.replace(/`([^`\\n]+)`/g, '<code>$1</code>');
                  source = source.replace(/\\*\\*([^*\\n]+)\\*\\*/g, '<strong>$1</strong>');
                  source = source.replace(/\\*([^*\\n]+)\\*/g, '<em>$1</em>');
                  source = source.replace(/^#{1,6}\\s+(.+)$/gm, '<div class="md-head">$1</div>');
                  source = source.replace(/^\\s*[-*]\\s+(.+)$/gm, '<div class="md-li">• $1</div>');
                  source = source.replace(/\\n/g, '<br>');
                  source = source.replace(/@@NARU_CODE_(\\d+)@@/g, (m, i) => codeBlocks[Number(i)]);
                  return source;
                }
                function add(cls, text) {
                  const el = document.createElement('div');
                  el.className = 'msg ' + cls;
                  el.textContent = text;
                  log.appendChild(el);
                  log.scrollTop = log.scrollHeight;
                  return el;
                }
                function addMarkdown(cls, text) {
                  const el = document.createElement('div');
                  el.className = 'msg ' + cls;
                  el.innerHTML = renderMarkdown(text);
                  log.appendChild(el);
                  log.scrollTop = log.scrollHeight;
                  return el;
                }
                async function api(path, options = {}) {
                  const headers = Object.assign({ 'Content-Type': 'application/json' }, options.headers || {});
                  if (state.token) headers.Authorization = 'Bearer ' + state.token;
                  const res = await fetch(path, Object.assign({}, options, { headers }));
                  const text = await res.text();
                  let data = null;
                  try { data = JSON.parse(text); } catch (e) {}
                  if (!res.ok) throw new Error((data && data.error) || text || ('HTTP ' + res.status));
                  return data;
                }
                function renderImages() {
                  const info = $('filesInfo');
                  info.replaceChildren();
                  state.images.forEach((img, idx) => {
                    const chip = document.createElement('span');
                    chip.className = 'chip';
                    chip.appendChild(document.createTextNode(img.name + ' '));
                    const remove = document.createElement('button');
                    remove.type = 'button';
                    remove.textContent = '×';
                    remove.title = 'Remove image';
                    remove.onclick = () => { state.images.splice(idx, 1); renderImages(); };
                    chip.appendChild(remove);
                    info.appendChild(chip);
                  });
                }
                function renderTextFiles() {
                  const info = $('textFilesInfo');
                  info.replaceChildren();
                  state.textFiles.forEach((file, idx) => {
                    const chip = document.createElement('span');
                    chip.className = 'chip';
                    chip.appendChild(document.createTextNode(file.name + ' '));
                    const remove = document.createElement('button');
                    remove.type = 'button';
                    remove.textContent = '×';
                    remove.title = 'Remove file';
                    remove.onclick = () => { state.textFiles.splice(idx, 1); renderTextFiles(); };
                    chip.appendChild(remove);
                    info.appendChild(chip);
                  });
                }
                $('textFiles').onchange = async (event) => {
                  const chosen = Array.from(event.target.files || []);
                  for (const file of chosen) {
                    if (state.textFiles.length >= 8) { add('agent error', 'At most 8 text files can be attached.'); break; }
                    if (file.size > 128 * 1024) { add('agent error', 'Text file too large (max 128 KiB): ' + file.name); continue; }
                    const content = await file.text();
                    if (content.indexOf(String.fromCharCode(0)) >= 0) { add('agent error', 'Binary file is not supported: ' + file.name); continue; }
                    const total = state.textFiles.reduce((n, f) => n + f.content.length, 0) + content.length;
                    if (total > 256 * 1024) { add('agent error', 'Attached text files exceed the 256 KiB total limit.'); break; }
                    state.textFiles.push({ name: file.name, content });
                  }
                  event.target.value = '';
                  renderTextFiles();
                };
                $('files').onchange = async (event) => {
                  const chosen = Array.from(event.target.files || []);
                  for (const file of chosen) {
                    if (state.images.length >= 4) { add('agent error', 'At most 4 images can be attached.'); break; }
                    if (file.size > 10 * 1024 * 1024) { add('agent error', 'Image too large: ' + file.name); continue; }
                    const dataUrl = await new Promise((resolve, reject) => {
                      const reader = new FileReader();
                      reader.onload = () => resolve(reader.result);
                      reader.onerror = () => reject(reader.error);
                      reader.readAsDataURL(file);
                    });
                    const text = String(dataUrl);
                    const comma = text.indexOf(',');
                    state.images.push({ name: file.name, base64: comma >= 0 ? text.slice(comma + 1) : text });
                  }
                  event.target.value = '';
                  renderImages();
                };
                function renderPending() {
                  pendingList.replaceChildren();
                  pendingSection.hidden = state.pending.length === 0;
                  if (state.pending.length > 0 && !state.pending.some(p => p.requestId === state.answerRequestId)) {
                    state.answerRequestId = state.pending.length === 1 ? state.pending[0].requestId : null;
                  }
                  for (const p of state.pending) {
                    const row = document.createElement('div');
                    row.className = 'pending-item';
                    const text = document.createElement('span');
                    text.textContent = p.prompt || 'The agent is waiting for input.';
                    row.appendChild(text);
                    const choose = document.createElement('button');
                    choose.type = 'button';
                    choose.textContent = state.answerRequestId === p.requestId ? 'Answering' : 'Answer';
                    choose.onclick = () => { state.answerRequestId = p.requestId; renderPending(); };
                    row.appendChild(choose);
                    pendingList.appendChild(row);
                  }
                }
                async function refreshPending() {
                  if (!state.session || !state.token) { state.pending = []; renderPending(); return; }
                  try {
                    const listing = await api('/sessions/' + encodeURIComponent(state.session) + '/inputs');
                    state.pending = (listing && listing.pendingInputs) || [];
                    renderPending();
                  } catch (e) { state.pending = []; renderPending(); }
                }
                async function refreshModels() {
                  const select = $('model');
                  const previous = select.value || '';
                  try {
                    const listing = await api('/models');
                    select.replaceChildren();
                    const def = document.createElement('option');
                    def.value = '';
                    def.textContent = listing && listing.default ? ('Default (' + listing.default + ')') : 'Default model';
                    select.appendChild(def);
                    for (const m of (listing && listing.models) || []) {
                      const option = document.createElement('option');
                      option.value = m.key;
                      option.textContent = m.key + (m.local ? ' [local]' : '') + (m.free ? ' [free]' : '');
                      select.appendChild(option);
                    }
                    if (previous && Array.from(select.options).some(o => o.value === previous)) select.value = previous;
                  } catch (e) {
                    select.replaceChildren();
                    const fallback = document.createElement('option');
                    fallback.value = '';
                    fallback.textContent = 'Default model';
                    select.appendChild(fallback);
                  }
                }
                async function refreshSessions() {
                  const listing = await api('/sessions');
                  const sessions = (listing && listing.sessions) || [];
                  $('sessionOptions').replaceChildren();
                  for (const s of sessions) {
                    const option = document.createElement('option');
                    option.value = s.id;
                    option.label = s.name ? (s.name + ' (' + s.id + ')') : s.id;
                    $('sessionOptions').appendChild(option);
                  }
                  return sessions;
                }
                function formatToolItem(item) {
                  let args = '';
                  try { args = JSON.stringify(item.arguments || {}); } catch (e) { args = '{}'; }
                  let text = (item.toolName || 'tool') + '(' + args + ')';
                  if (item.result) text += '\\n' + item.result;
                  return text;
                }
                async function loadHistory() {
                  log.replaceChildren();
                  if (!state.session || !state.token) return;
                  try {
                    const data = await api('/sessions/' + encodeURIComponent(state.session) + '/history');
                    for (const item of (data && data.items) || []) {
                      if (item.kind === 'tool') {
                        add('agent tool', formatToolItem(item));
                        continue;
                      }
                      const text = item.text || '';
                      if (!text) continue;
                      if (item.role === 'user') add('user', text);
                      else if (item.mode === 'MODEL_THINKING') add('thinking', text);
                      else if (item.mode === 'PROGRESS') continue;
                      else addMarkdown('agent', text);
                    }
                  } catch (e) {
                    if (!String(e.message || '').includes('unknown session')) {
                      add('agent error', 'History failed: ' + e.message);
                    }
                  }
                }
                $('newSession').onclick = async () => {
                  state.token = $('token').value.trim();
                  localStorage.setItem('naru.token', state.token);
                  try {
                    const created = await api('/sessions', { method: 'POST', body: JSON.stringify({ id: 'web-' + Date.now() }) });
                    state.session = created.id;
                    $('session').value = state.session;
                    localStorage.setItem('naru.session', state.session);
                    state.pending = []; state.answerRequestId = null; renderPending();
                    log.replaceChildren();
                    add('agent', 'Created session: ' + state.session);
                    refreshSessions().catch(() => {});
                  } catch (e) { add('agent error', 'Create failed: ' + e.message); }
                };
                $('renameSession').onclick = async () => {
                  state.token = $('token').value.trim();
                  state.session = $('session').value.trim() || state.session;
                  if (!state.session) return;
                  const name = window.prompt('Session name');
                  if (name === null || !name.trim()) return;
                  try {
                    const renamed = await api('/sessions/' + encodeURIComponent(state.session) + '/rename', {
                      method: 'POST', body: JSON.stringify({ name: name.trim() })
                    });
                    add('agent', 'Renamed session to ' + renamed.name + '.');
                    refreshSessions().catch(() => {});
                  } catch (e) { add('agent error', 'Rename failed: ' + e.message); }
                };
                $('deleteSession').onclick = async () => {
                  state.token = $('token').value.trim();
                  state.session = $('session').value.trim() || state.session;
                  if (!state.session) return;
                  const target = state.session;
                  try {
                    await api('/sessions/' + encodeURIComponent(target), { method: 'DELETE' });
                    log.replaceChildren();
                    add('agent', 'Deleted session ' + target + '.');
                    state.session = '';
                    $('session').value = '';
                    state.pending = []; state.answerRequestId = null; renderPending();
                    localStorage.removeItem('naru.session');
                    refreshSessions().catch(() => {});
                  } catch (e) { add('agent error', 'Delete failed: ' + e.message); }
                };
                $('session').addEventListener('change', async () => {
                  state.session = $('session').value.trim();
                  state.token = $('token').value.trim();
                  if (!state.session) return;
                  localStorage.setItem('naru.session', state.session);
                  localStorage.setItem('naru.token', state.token);
                  await loadHistory();
                  refreshPending();
                  refreshApprovals();
                });
                $('connect').onclick = async () => {
                  state.token = $('token').value.trim();
                  localStorage.setItem('naru.token', state.token);
                  try {
                    await refreshModels();
                    const sessions = await refreshSessions();
                    if (!state.session && sessions.length) state.session = sessions[0].id;
                    if (!state.session) {
                      const created = await api('/sessions', { method: 'POST', body: JSON.stringify({ id: 'web-' + Date.now() }) });
                      state.session = created.id;
                    }
                    $('session').value = state.session;
                    localStorage.setItem('naru.session', state.session);
                    await loadHistory();
                    add('agent', 'Connected. Session: ' + state.session);
                    refreshPending();
                    refreshApprovals();
                  } catch (e) { add('agent error', 'Connection failed: ' + e.message); }
                };
                async function refreshApprovals() {
                  if (!state.session || !state.token) { approvals.hidden = true; return; }
                  try {
                    const listing = await api('/sessions/' + encodeURIComponent(state.session) + '/approvals');
                    const pending = ((listing && listing.tickets) || []).filter(t => t.status === 'PENDING');
                    approvals.replaceChildren();
                    approvals.hidden = pending.length === 0;
                    for (const t of pending) {
                      const row = document.createElement('div');
                      row.className = 'approval';
                      const text = document.createElement('span');
                      text.textContent = t.id + ': ' + (t.actor || 'actor') + ' may ' + t.action + ' ' + t.resourceType + ' ' + t.locator;
                      row.appendChild(text);
                      const addButton = (label, approve, always) => {
                        const b = document.createElement('button');
                        b.textContent = label;
                        b.onclick = async () => {
                          try {
                            await api('/sessions/' + encodeURIComponent(state.session) + '/approvals/' + encodeURIComponent(t.id), {
                              method: 'POST', body: JSON.stringify({ approve, always })
                            });
                            add('agent', 'Approval ' + t.id + ' ' + (approve ? 'approved' : 'denied') + '.');
                            refreshApprovals();
                          } catch (e) { add('agent error', 'Approval failed: ' + e.message); }
                        };
                        row.appendChild(b);
                      };
                      addButton('Approve', true, false);
                      addButton('Always', true, true);
                      addButton('Deny', false, false);
                      approvals.appendChild(row);
                    }
                  } catch (e) { approvals.hidden = true; }
                }
                $('approvalsBtn').onclick = refreshApprovals;
                function applyResult(result) {
                  if (result && result.session) {
                    state.session = result.session;
                    $('session').value = state.session;
                    localStorage.setItem('naru.session', state.session);
                  }
                  if (result && Array.isArray(result.pendingInputs)) {
                    state.pending = result.pendingInputs;
                    renderPending();
                  } else {
                    refreshPending();
                  }
                  refreshApprovals();
                }
                async function postStream(url, body, onChunk) {
                  const res = await fetch(url + (url.includes('?') ? '&' : '?') + 'stream=true', {
                    method: 'POST',
                    headers: {
                      'Content-Type': 'application/json',
                      'Accept': 'text/event-stream',
                      Authorization: 'Bearer ' + state.token
                    },
                    body: JSON.stringify(body)
                  });
                  if (!res.ok) {
                    const text = await res.text();
                    let msg = text;
                    try { msg = JSON.parse(text).error || text; } catch (e) {}
                    throw new Error(msg || ('HTTP ' + res.status));
                  }
                  const contentType = res.headers.get('content-type') || '';
                  if (!contentType.includes('text/event-stream') || !res.body) {
                    return await res.json();
                  }
                  const reader = res.body.getReader();
                  const decoder = new TextDecoder();
                  let buffer = '';
                  let result = null;
                  function processFrame(frame) {
                    let event = 'message';
                    let data = '';
                    for (const line of frame.split('\\n')) {
                      if (line.startsWith('event:')) event = line.slice(6).trim();
                      else if (line.startsWith('data:')) data += line.slice(5).trim();
                    }
                    if (!data) return;
                    if (event === 'chunk') {
                      let text = data;
                      try { const parsed = JSON.parse(data); if (typeof parsed === 'string') text = parsed; } catch (e) {}
                      onChunk(text);
                    } else if (event === 'result') {
                      try { result = JSON.parse(data); } catch (e) {}
                    }
                  }
                  while (true) {
                    const { value, done } = await reader.read();
                    if (value) buffer += decoder.decode(value, { stream: true });
                    let idx;
                    while ((idx = buffer.indexOf('\\n\\n')) >= 0) {
                      const frame = buffer.slice(0, idx);
                      buffer = buffer.slice(idx + 2);
                      processFrame(frame);
                    }
                    if (done) break;
                  }
                  if (buffer.trim()) processFrame(buffer);
                  return result;
                }
                async function send() {
                  const text = $('prompt').value.trim();
                  const images = state.images.map(img => img.base64);
                  const attachedFiles = state.textFiles.slice();
                  if (!text && images.length === 0 && attachedFiles.length === 0) return;
                  const attachedText = attachedFiles.map(f => '### ' + f.name + '\\n```\\n' + f.content + '\\n```').join('\\n\\n');
                  const effectiveText = attachedText ? (attachedText + (text ? '\\n\\n' + text : '')) : text;
                  if (state.sending) { add('agent error', 'A turn is already running in this browser tab.'); return; }
                  state.token = $('token').value.trim();
                  state.session = $('session').value.trim() || state.session;
                  if (!state.session) {
                    try {
                      const created = await api('/sessions', { method: 'POST', body: JSON.stringify({ id: 'web-' + Date.now() }) });
                      state.session = created.id;
                      $('session').value = state.session;
                    } catch (e) { add('agent error', e.message); return; }
                  }
                  localStorage.setItem('naru.token', state.token);
                  localStorage.setItem('naru.session', state.session);
                  let activePending = null;
                  if (state.pending.length > 0) {
                    activePending = state.answerRequestId || (state.pending.length === 1 ? state.pending[0].requestId : null);
                    if (!activePending) { add('agent error', 'Choose which pending question to answer.'); return; }
                  }
                  $('prompt').value = '';
                  const sentImages = state.images.slice();
                  state.images = [];
                  renderImages();
                  state.textFiles = [];
                  renderTextFiles();
                  const displayText = text || (sentImages.length > 0 ? '[' + sentImages.length + ' image(s)]' : '[' + attachedFiles.length + ' text file(s)]');
                  add('user', displayText);
                  const bubble = add('agent', '…');
                  let accumulated = '';
                  state.sending = true;
                  try {
                    const answering = state.pending.length > 0;
                    const url = '/sessions/' + encodeURIComponent(state.session) + (answering ? '/inputs' : '/turns');
                    const model = $('model').value;
                    const body = answering
                      ? { requestId: activePending, text: effectiveText, images, model: model || undefined }
                      : { text: effectiveText, images, model: model || undefined };
                    let firstChunk = true;
                    const result = await postStream(url, body, chunk => {
                      if (firstChunk) { bubble.innerHTML = ''; firstChunk = false; }
                      accumulated += chunk;
                      bubble.innerHTML = renderMarkdown(accumulated);
                      log.scrollTop = log.scrollHeight;
                    });
                    if (firstChunk) bubble.textContent = '';
                    if (result) {
                      if (!accumulated) {
                        if (result.status === 'INTERRUPTED') bubble.textContent = '(cancelled)';
                        else if (result.status !== 'AWAITING_INPUT') {
                          accumulated = result.answer || '';
                          if (accumulated) bubble.innerHTML = renderMarkdown(accumulated);
                        }
                      }
                      if (!bubble.textContent && !bubble.innerHTML) bubble.remove();
                      applyResult(result);
                    } else {
                      bubble.remove();
                    }
                  } catch (e) {
                    bubble.textContent = 'Error: ' + e.message;
                    bubble.classList.add('error');
                  } finally {
                    state.sending = false;
                  }
                }
                async function cancelTurn() {
                  state.token = $('token').value.trim();
                  state.session = $('session').value.trim() || state.session;
                  if (!state.session) return;
                  try {
                    const result = await api('/sessions/' + encodeURIComponent(state.session) + '/cancel', { method: 'POST', body: '{}' });
                    add('agent', result && result.cancelled ? 'Cancellation requested.' : 'No active turn to cancel.');
                  } catch (e) { add('agent error', 'Cancel failed: ' + e.message); }
                }
                $('send').onclick = send;
                $('cancel').onclick = cancelTurn;
                $('prompt').addEventListener('keydown', e => {
                  if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
                });
                </script>
                </body>
                </html>
                """;
    }
}
