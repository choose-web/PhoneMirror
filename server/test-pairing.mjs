import WebSocket from 'ws';

const url = process.env.WS_URL || 'ws://127.0.0.1:8080';
const a = new WebSocket(url);
const b = new WebSocket(url);

const waitOpen = ws => new Promise((resolve, reject) => {
  ws.once('open', resolve);
  ws.once('error', reject);
});
const nextMessage = ws => new Promise((resolve, reject) => {
  const timer = setTimeout(() => reject(new Error('Timed out waiting for message')), 5000);
  ws.once('message', raw => {
    clearTimeout(timer);
    resolve(JSON.parse(raw.toString()));
  });
});

await Promise.all([waitOpen(a), waitOpen(b)]);
const aEvent = nextMessage(a);
a.send(JSON.stringify({ type: 'create-pairing' }));
const created = await aEvent;
if (created.type !== 'pairing-created') throw new Error(`Unexpected create response: ${JSON.stringify(created)}`);

const bEvent = nextMessage(b);
b.send(JSON.stringify({ type: 'join-by-pin', pin: created.pin }));
const joined = await bEvent;
if (joined.type !== 'pairing-joined') throw new Error(`Unexpected join response: ${JSON.stringify(joined)}`);

console.log(`PASS: temporary pairing PIN ${created.pin} connected two clients.`);
a.close();
b.close();
