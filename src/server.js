import http from 'node:http';
import { readFile } from 'node:fs/promises';
import { Readable } from 'node:stream';
import { WebSocketServer } from 'ws';
import { getStations, getStation, publicStation, getStreams } from './stations.js';
import { fetchers } from './metadata.js';
import { advertise } from './advertise.js';

const pkg = JSON.parse(await readFile(new URL('../package.json', import.meta.url), 'utf8'));

const PORT = Number(process.env.PORT) || 8080;
const HOST = process.env.HOST || '0.0.0.0';
const INDEX = new URL('../public/index.html', import.meta.url);

// --- Metadata pollers -------------------------------------------------------
// A station is polled only while at least one WebSocket client is subscribed
// to it, so we don't hit KSGN/KUSC when nobody is listening.

class Poller {
  constructor(station) {
    this.station = station;
    this.subscribers = new Set();
    this.state = null; // { station, track, lastSong, updatedAt }
    this.timer = null;
    this.running = false;
  }

  add(ws) {
    this.subscribers.add(ws);
    if (this.state) send(ws, { type: 'nowPlaying', ...this.state });
    if (!this.running) this.start();
  }

  remove(ws) {
    this.subscribers.delete(ws);
    if (this.subscribers.size === 0) this.stop();
  }

  start() {
    this.running = true;
    this.tick();
  }

  stop() {
    this.running = false;
    clearTimeout(this.timer);
    this.timer = null;
  }

  async tick() {
    let delay = 15_000;
    try {
      const { track, lastSong, nextPollMs } = await fetchers[this.station.metadata.kind](this.station.metadata.url);
      delay = nextPollMs;
      const changed = !this.state || this.state.track?.id !== track?.id;
      this.state = { station: this.station.id, track, lastSong, updatedAt: new Date().toISOString() };
      if (changed) {
        console.log(`[${this.station.id}] ${track?.artist ?? '?'} - ${track?.title ?? '?'}`);
        this.broadcast({ type: 'nowPlaying', ...this.state });
      }
    } catch (err) {
      console.warn(`[${this.station.id}] metadata error: ${err.message}`);
      this.broadcast({ type: 'error', station: this.station.id, message: err.message });
      delay = 30_000;
    }
    if (this.running) this.timer = setTimeout(() => this.tick(), delay);
  }

  broadcast(msg) {
    for (const ws of this.subscribers) send(ws, msg);
  }
}

// Created on first subscription; the channel list itself is discovered (KUSC).
const pollers = new Map();
function pollerFor(station) {
  if (!pollers.has(station.id)) pollers.set(station.id, new Poller(station));
  return pollers.get(station.id);
}

function send(ws, msg) {
  if (ws.readyState === ws.OPEN) ws.send(JSON.stringify(msg));
}

// --- HTTP -------------------------------------------------------------------

function json(res, code, body) {
  res.writeHead(code, { 'Content-Type': 'application/json', 'Access-Control-Allow-Origin': '*' });
  res.end(JSON.stringify(body));
}

// Proxy a live audio stream. fetch() follows the Radiomast/Triton 302 to the
// edge node for us. If the client asks for ICY metadata, pass that through too.
async function proxyStream(req, res, station, stream) {
  const ac = new AbortController();
  req.on('close', () => ac.abort());
  try {
    const wantIcy = req.headers['icy-metadata'] === '1';
    const upstream = await fetch(stream.url, {
      headers: { 'User-Agent': 'Mozilla/5.0 (selfhosted-radio)', ...(wantIcy && { 'Icy-MetaData': '1' }) },
      signal: ac.signal,
    });
    if (!upstream.ok || !upstream.body) {
      return json(res, 502, { error: `upstream HTTP ${upstream.status}` });
    }
    const headers = {
      'Content-Type': upstream.headers.get('content-type') || stream.contentType,
      'Cache-Control': 'no-cache, no-store',
      'Access-Control-Allow-Origin': '*',
    };
    for (const [k, v] of upstream.headers) if (k.startsWith('icy-')) headers[k] = v;
    res.writeHead(200, headers);
    Readable.fromWeb(upstream.body).on('error', () => res.destroy()).pipe(res);
  } catch (err) {
    if (ac.signal.aborted) return;
    console.warn(`[${station.id}] stream error: ${err.message}`);
    if (!res.headersSent) json(res, 502, { error: err.message });
    else res.destroy();
  }
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  const parts = url.pathname.split('/').filter(Boolean);

  if (req.method !== 'GET' && req.method !== 'HEAD') return json(res, 405, { error: 'method not allowed' });

  if (url.pathname === '/') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    return res.end(await readFile(INDEX));
  }

  // Lets clients (the Android app) confirm that a discovered host really is
  // this server before switching to it.
  if (url.pathname === '/api/info') {
    const all = await getStations();
    return json(res, 200, { app: 'selfhosted-radio', version: pkg.version, api: 1, stations: all.map((s) => s.id) });
  }

  if (url.pathname === '/api/stations') {
    return json(res, 200, await Promise.all((await getStations()).map(publicStation)));
  }

  if (parts[0] === 'api' && parts[1] === 'now-playing') {
    const all = await getStations();
    const list = parts[2] ? all.filter((s) => s.id === parts[2]) : all;
    if (!list.length) return json(res, 404, { error: 'unknown station' });
    // One-shot fetch for clients that don't want a WebSocket.
    const out = await Promise.all(list.map(async (st) => {
      try {
        const { track, lastSong } = await fetchers[st.metadata.kind](st.metadata.url);
        return { station: st.id, track, lastSong };
      } catch (err) {
        return { station: st.id, error: err.message };
      }
    }));
    return json(res, 200, parts[2] ? out[0] : out);
  }

  if (parts[0] === 'stream' && parts.length >= 2) {
    const station = await getStation(parts[1]);
    const streams = station ? await getStreams(station) : [];
    const stream = parts[2] ? streams.find((s) => s.id === parts[2]) : streams[0];
    if (!stream) return json(res, 404, { error: 'unknown station or stream' });
    return proxyStream(req, res, station, stream);
  }

  json(res, 404, { error: 'not found' });
});

// --- WebSocket --------------------------------------------------------------
// Connect to /ws (all stations) or /ws?station=kusc (or ksgn,kusc).
// Change subscriptions later by sending {"type":"subscribe","stations":["ksgn"]}.
// The server sends {"type":"nowPlaying", station, track, lastSong, updatedAt}
// right away (if cached) and again whenever the track changes.

const wss = new WebSocketServer({ noServer: true });

server.on('upgrade', (req, socket, head) => {
  const url = new URL(req.url, 'http://x');
  if (url.pathname !== '/ws') return socket.destroy();
  wss.handleUpgrade(req, socket, head, (ws) => wss.emit('connection', ws, url));
});

// Resolves a station list (array or "a,b") to channel objects; empty = all.
async function parseStations(list) {
  const all = await getStations();
  const ids = (Array.isArray(list) ? list : String(list || '').split(','))
    .map((s) => String(s).trim().toLowerCase())
    .filter(Boolean);
  return ids.length ? all.filter((s) => ids.includes(s.id)) : all;
}

function subscribe(ws, channels) {
  const ids = channels.map((s) => s.id);
  for (const id of ws.subs ?? []) if (!ids.includes(id)) pollers.get(id)?.remove(ws);
  const prev = new Set(ws.subs ?? []);
  ws.subs = ids;
  for (const s of channels) if (!prev.has(s.id)) pollerFor(s).add(ws);
  send(ws, { type: 'subscribed', stations: ids });
}

wss.on('connection', (ws, url) => {
  ws.isAlive = true;
  ws.on('pong', () => { ws.isAlive = true; });
  parseStations(url.searchParams.get('station')).then((chs) => { if (ws.readyState === ws.OPEN) subscribe(ws, chs); });

  ws.on('message', (data) => {
    let msg;
    try { msg = JSON.parse(data); } catch { return send(ws, { type: 'error', message: 'invalid JSON' }); }
    if (msg.type === 'subscribe') parseStations(msg.stations ?? msg.station).then((chs) => subscribe(ws, chs));
    else if (msg.type === 'ping') send(ws, { type: 'pong' });
  });

  ws.on('close', () => {
    for (const id of ws.subs ?? []) pollers.get(id)?.remove(ws);
  });
});

// Drop clients that stop answering pings.
setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.isAlive) { ws.terminate(); continue; }
    ws.isAlive = false;
    ws.ping();
  }
}, 30_000).unref();

let stopAdvertising = () => {};
server.listen(PORT, HOST, () => {
  console.log(`selfhosted-radio listening on http://localhost:${PORT}`);
  stopAdvertising = advertise(PORT);
});

// Send an mDNS goodbye so clients drop us right away instead of waiting for the TTL.
for (const sig of ['SIGINT', 'SIGTERM']) {
  process.once(sig, async () => {
    await Promise.race([stopAdvertising(), new Promise((r) => setTimeout(r, 1000))]);
    process.exit(0);
  });
}
