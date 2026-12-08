import 'dotenv/config';
import { WebSocketServer, WebSocket } from 'ws';
import { randomInt, randomBytes } from 'node:crypto';

const port = Number(process.env.PORT || 8080);
const pairingTtlMs = Number(process.env.PAIRING_TTL_MS || 5 * 60 * 1000);
const wss = new WebSocketServer({ port, host: '0.0.0.0', maxPayload: 256 * 1024 });
const rooms = new Map();       // roomId -> { pin, expiresAt, members:Set<WebSocket> }
const clients = new Map();     // ws -> { roomId, peerId }
const pinToRoom = new Map();   // six-digit temporary code -> roomId

const send = (ws, payload) => {
  if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(payload));
};

function removeRoom(roomId) {
  const room = rooms.get(roomId);
  if (!room) return;
  pinToRoom.delete(room.pin);
  for (const peer of room.members) {
    clients.delete(peer);
    send(peer, { type: 'room-closed' });
    try { peer.close(1000, 'Room closed'); } catch {}
  }
  rooms.delete(roomId);
}

function leave(ws) {
  const meta = clients.get(ws);
  if (!meta) return;
  const room = rooms.get(meta.roomId);
  clients.delete(ws);
  if (!room) return;
  room.members.delete(ws);
  for (const peer of room.members) send(peer, { type: 'peer-left', peerId: meta.peerId });
  if (room.members.size === 0) {
    pinToRoom.delete(room.pin);
    rooms.delete(meta.roomId);
  }
}

function createPairing(ws) {
  // Temporary pairing code; production must also authenticate users and rate-limit attempts.
  let pin;
  do { pin = String(randomInt(100000, 1000000)); } while (pinToRoom.has(pin));
  const roomId = randomBytes(18).toString('base64url');
  const peerId = randomBytes(8).toString('hex');
  const room = { pin, expiresAt: Date.now() + pairingTtlMs, members: new Set([ws]) };
  rooms.set(roomId, room);
  pinToRoom.set(pin, roomId);
  clients.set(ws, { roomId, peerId });
  send(ws, { type: 'pairing-created', pin, roomId, peerId, expiresInSeconds: Math.floor(pairingTtlMs / 1000) });
}

function joinByPin(ws, pin) {
  const roomId = pinToRoom.get(pin);
  const room = roomId && rooms.get(roomId);
  if (!room || room.expiresAt < Date.now()) {
    if (roomId) removeRoom(roomId);
    return send(ws, { type: 'error', code: 'PAIRING_EXPIRED', message: 'Pairing code is invalid or expired' });
  }
  if (room.members.size >= 2) return send(ws, { type: 'error', code: 'ROOM_FULL', message: 'This pairing is already in use' });
  const peerId = randomBytes(8).toString('hex');
  room.members.add(ws);
  clients.set(ws, { roomId, peerId });
  send(ws, { type: 'pairing-joined', roomId, peerId });
  for (const peer of room.members) if (peer !== ws) send(peer, { type: 'peer-joined', peerId });
}

wss.on('connection', (ws) => {
  ws.on('message', (raw) => {
    let msg;
    try { msg = JSON.parse(raw.toString()); }
    catch { return send(ws, { type: 'error', message: 'Invalid JSON' }); }

    if (msg.type === 'create-pairing') {
      if (clients.has(ws)) leave(ws);
      return createPairing(ws);
    }
    if (msg.type === 'join-by-pin') {
      const pin = String(msg.pin || '').trim();
      if (!/^\d{6}$/.test(pin)) return send(ws, { type: 'error', code: 'INVALID_PIN', message: 'Enter a six-digit code' });
      return joinByPin(ws, pin);
    }

    // Account-based pairing will use authenticated device IDs in the next milestone.
    if (msg.type === 'join-account-device') {
      return send(ws, { type: 'error', code: 'NOT_IMPLEMENTED', message: 'Account-based pairing is not enabled in this milestone' });
    }

    const allowed = new Set([
      'offer', 'answer', 'ice-candidate',
      'session-request', 'session-accepted', 'session-rejected', 'hangup'
    ]);
    if (allowed.has(msg.type)) {
      const meta = clients.get(ws);
      if (!meta) return send(ws, { type: 'error', message: 'Pair devices first' });
      const room = rooms.get(meta.roomId);
      if (!room) return send(ws, { type: 'error', message: 'Pairing room no longer exists' });
      for (const peer of room.members) {
        if (peer !== ws) send(peer, { ...msg, fromPeerId: meta.peerId });
      }
      return;
    }
    send(ws, { type: 'error', message: 'Unsupported message type' });
  });

  ws.on('close', () => leave(ws));
  ws.on('error', () => leave(ws));
});

setInterval(() => {
  for (const [roomId, room] of rooms) {
    if (room.expiresAt < Date.now() && room.members.size < 2) removeRoom(roomId);
  }
}, 15_000).unref();

console.log(`PhoneMirror signaling server listening on :${port}`);
