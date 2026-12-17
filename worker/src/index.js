// Signaling only: messages on join/leave and WebRTC negotiation. No heartbeat.
// The room roster lives in Durable Object storage (SQLite-backed), so hibernation
// does not lose who is in the room, and messages route to a specific peer.

const MAX_PEERS = 4;

export class Room {
  constructor(state, env) {
    this.state = state;
    this.roster = new Map();
    this.state.blockConcurrencyWhile(async () => {
      const saved = await this.state.storage.get('roster');
      if (Array.isArray(saved)) {
        for (const entry of saved) this.roster.set(entry.id, entry);
      }
    });
  }

  async saveRoster() {
    await this.state.storage.put('roster', [...this.roster.values()]);
  }

  /**
   * Drop peers whose socket is gone. A connection that dies without a clean close
   * would otherwise hold one of the four seats until the object is evicted.
   */
  async pruneStale() {
    const live = new Set(this.state.getWebSockets().map((ws) => (ws.deserializeAttachment() || {}).id));
    let changed = false;
    for (const id of [...this.roster.keys()]) {
      if (!live.has(id)) {
        this.roster.delete(id);
        changed = true;
      }
    }
    if (changed) await this.saveRoster();
  }

  socketFor(id) {
    for (const ws of this.state.getWebSockets()) {
      const meta = ws.deserializeAttachment() || {};
      if (meta.id === id) return ws;
    }
    return null;
  }

  sendTo(id, payload) {
    const ws = this.socketFor(id);
    if (!ws) return false;
    try {
      ws.send(JSON.stringify(payload));
      return true;
    } catch {
      return false;
    }
  }

  async fetch(req) {
    const url = new URL(req.url);
    await this.pruneStale();
    if (url.pathname === '/info') {
      return Response.json({
        ok: true,
        code: (url.searchParams.get('code') || '').toUpperCase(),
        count: this.roster.size,
        full: this.roster.size >= MAX_PEERS,
        maxPeers: MAX_PEERS,
      });
    }
    if (req.headers.get('Upgrade') !== 'websocket') {
      return new Response('websocket only', { status: 426 });
    }
    if (this.roster.size >= MAX_PEERS) {
      return new Response('room full', { status: 409 });
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.state.acceptWebSocket(server);

    const id = crypto.randomUUID();
    server.serializeAttachment({ id });

    const existing = [...this.roster.keys()];
    this.roster.set(id, {
      id,
      name: url.searchParams.get('name') || '',
      joinedAt: Date.now(),
    });
    await this.saveRoster();

    server.send(JSON.stringify({ type: 'welcome', id, peers: existing }));
    for (const peerId of existing) this.sendTo(peerId, { type: 'peer-joined', id });

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    const meta = ws.deserializeAttachment() || {};
    let data;
    try {
      data = JSON.parse(message);
    } catch {
      return;
    }
    const payload = { ...data, from: meta.id };
    if (data.to) {
      this.sendTo(data.to, payload);
      return;
    }
    for (const peerId of this.roster.keys()) {
      if (peerId !== meta.id) this.sendTo(peerId, payload);
    }
  }

  async webSocketClose(ws) {
    const meta = ws.deserializeAttachment() || {};
    if (meta.id) {
      this.roster.delete(meta.id);
      await this.saveRoster();
      for (const peerId of this.roster.keys()) {
        this.sendTo(peerId, { type: 'peer-left', id: meta.id });
      }
    }
    try {
      ws.close(1000, 'closed');
    } catch {}
  }

  async webSocketError(ws) {
    await this.webSocketClose(ws);
  }
}

// --- invite landing page (for people who open a link without the app) ---------

function escapeHtml(value) {
  return String(value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

const STYLE = `
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body { margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 24px;
    background: #0b1020; color: #f3f5ff;
    font-family: "Segoe UI", Tahoma, "Noto Naskh Arabic", sans-serif; }
  .card { width: min(520px, 100%); background: #151b33; border: 1px solid #2a3357;
    border-radius: 20px; padding: 28px 22px; text-align: center; }
  h1 { margin: 0 0 6px; font-size: 20px; font-weight: 600; color: #c9d2f5; }
  .code { margin: 18px 0; font-size: clamp(48px, 16vw, 88px); font-weight: 800;
    letter-spacing: 0.18em; color: #7cffc4; direction: ltr; unicode-bidi: isolate; }
  .status { font-size: 15px; margin: 6px 0 20px; color: #9aa6d0; }
  .status b { color: #f3f5ff; }
  a.btn, button.btn { display: block; width: 100%; padding: 15px 18px; border-radius: 14px;
    border: 0; font-size: 17px; font-weight: 700; text-decoration: none; cursor: pointer; }
  .btn-main { background: #7cffc4; color: #06231a; }
  .btn-ghost { margin-top: 12px; background: transparent; color: #9aa6d0;
    border: 1px solid #2a3357; font-weight: 600; font-size: 15px; }
  p.hint { margin: 18px 0 0; font-size: 13px; line-height: 1.7; color: #7d88b0; }
  .dot { display: inline-block; width: 9px; height: 9px; border-radius: 50%; margin-inline-end: 6px; }
`;

function page(title, body) {
  return `<!doctype html>
<html lang="ar" dir="rtl">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="theme-color" content="#0b1020">
<title>${escapeHtml(title)}</title>
<style>${STYLE}</style>
</head>
<body><div class="card">${body}</div></body>
</html>`;
}

function indexPage() {
  return page(
    'روم صوتي',
    `<h1>روم صوتي</h1>
     <p class="status">افتح لينك الدعوة اللي وصلك، أو اكتب كود الروم في التطبيق.</p>
     <p class="hint">لينك الدعوة شكله كده: <code>/r/ABCD</code></p>`,
  );
}

function landingPage(code, info) {
  const count = info && typeof info.count === 'number' ? info.count : 0;
  const max = info && info.maxPeers ? info.maxPeers : 4;
  const full = count >= max;
  const status = full
    ? `الروم مليانة دلوقتي (${count} من ${max}).`
    : `الروم جاهزة · <b>${count}</b> من <b>${max}</b> موجودين`;
  const dot = full ? '#ffc46b' : '#7cffc4';
  return page(
    `روم صوتي · ${code}`,
    `<h1>روم صوتي</h1>
     <div class="code">${escapeHtml(code)}</div>
     <p class="status"><span class="dot" style="background:${dot}"></span>${status}</p>
     <button class="btn btn-main" type="button" onclick="alert('لينك التحميل هيتضاف قريب.')">نزّل التطبيق</button>
     <button class="btn btn-ghost" type="button" onclick="copyCode()">انسخ الكود</button>
     <p class="hint">افتح التطبيق واكتب الكود ${escapeHtml(code)}، أو افتح اللينك ده من الموبايل اللي عليه التطبيق وهيدخلك الروم على طول.</p>
     <script>
       function copyCode() {
         var t = ${JSON.stringify(code)};
         if (navigator.clipboard) navigator.clipboard.writeText(t).then(function(){ toast('اتنسخ'); }, function(){ prompt('انسخ الكود:', t); });
         else prompt('انسخ الكود:', t);
       }
       function toast(m) {
         var d = document.createElement('div');
         d.textContent = m;
         d.style.cssText = 'position:fixed;bottom:24px;left:50%;transform:translateX(-50%);background:#7cffc4;color:#06231a;padding:10px 18px;border-radius:999px;font-weight:700';
         document.body.appendChild(d);
         setTimeout(function(){ d.remove(); }, 1500);
       }
     </script>`,
  );
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const path = url.pathname.replace(/\/+$/, '') || '/';

    if (path === '/' && !url.searchParams.has('room')) {
      return new Response(indexPage(), {
        headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' },
      });
    }

    const landing = path.match(/^\/r\/([A-Za-z0-9]{4,6})$/);
    if (landing && req.method === 'GET') {
      const roomCode = landing[1].toUpperCase();
      const stub = env.ROOMS.get(env.ROOMS.idFromName(roomCode));
      const info = await (await stub.fetch(`https://room/info?code=${roomCode}`)).json();
      return new Response(landingPage(roomCode, info), {
        headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' },
      });
    }

    const code = (url.searchParams.get('room') || '').toUpperCase();
    if (!/^[A-Z0-9]{4,6}$/.test(code)) {
      return new Response('bad room code', { status: 400 });
    }
    const stub = env.ROOMS.get(env.ROOMS.idFromName(code));
    return stub.fetch(req);
  },
};
