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

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const code = (url.searchParams.get('room') || '').toUpperCase();
    if (!/^[A-Z0-9]{4,6}$/.test(code)) {
      return new Response('bad room code', { status: 400 });
    }
    const stub = env.ROOMS.get(env.ROOMS.idFromName(code));
    return stub.fetch(req);
  },
};
