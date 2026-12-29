package net.thevpc.naru.api.server;

/**
 * The built-in Web client served by {@link NaruHttpTurnServer}. It is deliberately a
 * single dependency-free HTML page: open the server root, paste the bearer token, pick a
 * session and chat. All API calls still go through the authenticated HTTP endpoints.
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
                  input, button, textarea { font: inherit; border-radius: 6px; border: 1px solid #3a3d45; background: #1d1f24; color: #e9e9ec; padding: 7px 9px; }
                  button { cursor: pointer; background: #2b3445; }
                  button:hover { background: #36435a; }
                  main { flex: 1; overflow: auto; padding: 16px; display: flex; flex-direction: column; gap: 10px; }
                  #log { display: flex; flex-direction: column; gap: 10px; }
                  #approvals { display: flex; flex-direction: column; gap: 6px; }
                  #approvals[hidden] { display: none; }
                  .approval { border: 1px solid #5a4a2a; background: #221d12; border-radius: 8px; padding: 8px 10px; display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
                  .approval span { flex: 1; min-width: 240px; }
                  .msg { max-width: 820px; padding: 10px 12px; border-radius: 8px; white-space: pre-wrap; line-height: 1.45; }
                  .user { align-self: flex-end; background: #2b3445; }
                  .agent { align-self: flex-start; background: #1d1f24; border: 1px solid #2c2e33; }
                  .error { color: #ff9c9c; }
                  footer { display: flex; gap: 8px; padding: 12px 16px; border-top: 1px solid #2c2e33; }
                  footer textarea { flex: 1; resize: vertical; min-height: 44px; max-height: 180px; }
                  label { font-size: 12px; color: #9da1aa; }
                </style>
                </head>
                <body>
                <header>
                  <strong>NARU</strong>
                  <label>Token <input id="token" type="password" placeholder="bearer token" size="22"></label>
                  <label>Session <input id="session" placeholder="session id" size="16"></label>
                  <button id="connect">Connect</button>
                  <button id="approvalsBtn">Approvals</button>
                </header>
                <main>
                  <section id="approvals" hidden></section>
                  <div id="log"></div>
                </main>
                <footer>
                  <textarea id="prompt" placeholder="Ask NARU… (Enter to send, Shift+Enter for newline)"></textarea>
                  <button id="send">Send</button>
                </footer>
                <script>
                const $ = id => document.getElementById(id);
                const log = $('log');
                const approvals = $('approvals');
                const state = { token: localStorage.getItem('naru.token') || '', session: localStorage.getItem('naru.session') || '', pending: [] };
                $('token').value = state.token;
                $('session').value = state.session;
                function add(cls, text) {
                  const el = document.createElement('div');
                  el.className = 'msg ' + cls;
                  el.textContent = text;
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
                $('connect').onclick = async () => {
                  state.token = $('token').value.trim();
                  localStorage.setItem('naru.token', state.token);
                  try {
                    const listing = await api('/sessions');
                    const sessions = (listing && listing.sessions) || [];
                    if (!state.session && sessions.length) state.session = sessions[0].id;
                    if (!state.session) {
                      const created = await api('/sessions', { method: 'POST', body: JSON.stringify({ id: 'web-' + Date.now() }) });
                      state.session = created.id;
                    }
                    $('session').value = state.session;
                    localStorage.setItem('naru.session', state.session);
                    add('agent', 'Connected. Session: ' + state.session);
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
                  state.pending = (result && result.pendingInputs) || [];
                  for (const p of state.pending) add('agent', '❓ ' + (p.prompt || 'The agent is waiting for input.'));
                  if (result && result.session) { state.session = result.session; $('session').value = state.session; }
                  refreshApprovals();
                }
                async function send() {
                  const prompt = $('prompt').value.trim();
                  if (!prompt) return;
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
                  $('prompt').value = '';
                  add('user', prompt);
                  const pending = add('agent', '…');
                  try {
                    const answer = state.pending.length > 0;
                    const url = '/sessions/' + encodeURIComponent(state.session) + (answer ? '/inputs' : '/turns');
                    const body = answer
                      ? { requestId: state.pending[0].requestId, text: prompt }
                      : { text: prompt };
                    const result = await api(url, { method: 'POST', body: JSON.stringify(body) });
                    pending.textContent = (result && result.answer) || (result && result.status === 'AWAITING_INPUT' ? '' : '(no answer)');
                    if (!pending.textContent) pending.remove();
                    applyResult(result);
                  } catch (e) {
                    pending.textContent = 'Error: ' + e.message;
                    pending.classList.add('error');
                  }
                }
                $('send').onclick = send;
                $('prompt').addEventListener('keydown', e => {
                  if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); send(); }
                });
                </script>
                </body>
                </html>
                """;
    }
}
