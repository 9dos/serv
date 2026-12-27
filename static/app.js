(() => {
  const agentsEl = document.getElementById('agents');
  const outEl = document.getElementById('out');
  const statusEl = document.getElementById('status');
  const cmdEl = document.getElementById('cmd');
  const argsEl = document.getElementById('args');
  const sendEl = document.getElementById('send');
  const uploadPathEl = document.getElementById('uploadPath');
  const uploadFileEl = document.getElementById('uploadFile');
  const uploadBtn = document.getElementById('uploadBtn');

  let selected = null;
  let lastResultCount = 0;

  function esc(s) { return String(s ?? ''); }
  function ts(sec) {
    if (!sec) return '-';
    return new Date(sec * 1000).toLocaleString();
  }
  function log(line) {
    outEl.textContent += line + "\n";
    outEl.scrollTop = outEl.scrollHeight;
  }
  async function api(path, opts) {
    const r = await fetch(path, Object.assign({ headers: { 'Content-Type': 'application/json' } }, opts));
    const data = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(data.error || ('HTTP ' + r.status));
    return data;
  }

  async function refreshAgents() {
    const data = await api('/api/agents');
    agentsEl.innerHTML = '';
    for (const a of data.agents) {
      const div = document.createElement('div');
      div.className = 'agent' + (selected === a.id ? ' active' : '');
      div.innerHTML = `
        <div><span class="dot ${a.online ? 'on' : 'off'}"></span><strong>${esc(a.hostname)}</strong> <span class="muted">(${esc(a.user)})</span></div>
        <div class="small muted">${esc(a.id)}</div>
        <div class="small muted">${esc(a.ip)} · last ${ts(a.last_seen)} · pending ${a.pending}</div>
      `;
      div.onclick = () => {
        selected = a.id;
        lastResultCount = 0;
        outEl.textContent = '';
        statusEl.textContent = `Selected: ${a.id} (${a.hostname} / ${a.user})`;
        refreshAgents();
        refreshResults(true);
      };
      agentsEl.appendChild(div);
    }
    if (selected && !data.agents.find(x => x.id === selected)) {
      statusEl.textContent = `Selected agent disappeared: ${selected}`;
    }
  }

  async function refreshResults(force) {
    if (!selected) return;
    try {
      const data = await api(`/api/agents/${encodeURIComponent(selected)}/results`);
      const items = data.results || [];
      if (force) { outEl.textContent = ''; lastResultCount = 0; }
      if (items.length < lastResultCount) lastResultCount = 0;
      for (let i = lastResultCount; i < items.length; i++) {
        const r = items[i];
        log(`[${ts(r.finished_at)}] ${r.cmd} (${r.task_id}) ${r.ok ? 'OK' : 'ERR'}`);
        log(r.output || '(no output)');
        log('------------------------------------------------------------');
      }
      lastResultCount = items.length;
    } catch (e) { /* transient */ }
  }

  async function sendTask(cmd, args) {
    if (!selected) { statusEl.textContent = 'Select an agent first.'; return; }
    try {
      const res = await api(`/api/agents/${encodeURIComponent(selected)}/task`, {
        method: 'POST',
        body: JSON.stringify({ cmd, args })
      });
      log(`[queued] ${cmd} ${args} (task ${res.task_id})`);
      statusEl.textContent = `Queued ${cmd} (${res.task_id}) for ${selected}`;
    } catch (e) {
      statusEl.textContent = `Error: ${e.message}`;
      log(`[error] ${e.message}`);
    }
  }

  sendEl.onclick = () => sendTask(cmdEl.value, argsEl.value);
  document.querySelectorAll('[data-quick]').forEach(btn => {
    btn.onclick = () => {
      const cmd = btn.getAttribute('data-quick');
      const args = btn.getAttribute('data-args') || '';
      cmdEl.value = cmd; argsEl.value = args;
      sendTask(cmd, args);
    };
  });

  uploadBtn.onclick = async () => {
    if (!selected) { statusEl.textContent = 'Select an agent first.'; return; }
    const file = uploadFileEl.files && uploadFileEl.files[0];
    const dest = uploadPathEl.value.trim();
    if (!file || !dest) { statusEl.textContent = 'Pick a file and destination path.'; return; }
    const buf = await file.arrayBuffer();
    const bytes = new Uint8Array(buf);
    let bin = '';
    for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    const b64 = btoa(bin);
    await sendTask('upload', dest + '|' + b64); // args: <dest>|<base64>
  };

  refreshAgents();
  setInterval(refreshAgents, 3000);
  setInterval(() => refreshResults(false), 1500);
})();
