// Nexora Connect RELAY  (zero-dependency Node.js)
// Nexora app yahan message PUSH karti hai, SMS app yahan se PULL karti hai. Dono ko sirf ek key match karni hoti hai.
//
// Chalane ke liye:   node connect-relay.js          (default port 4100)
// Internet par chalana ho to https ke peeche rakho (Render / Railway / VPS + Caddy / nginx).
// Zaroori: mobile app https page se chalti hai, isliye Relay URL bhi https:// hona chahiye.
//
// Endpoints (sab CORS ke saath):
//   POST /api/connect/push    {key, sender, text}   <- Nexora bhejti hai. sender kuch bhi (max 40 chars), text max 2000
//   GET  /api/connect/pull    ?key=..&wait=20       <- SMS app (long-poll: message aate hi turant jawab)
//   POST /api/connect/ack     {key, ids:[..]}       <- SMS app: "mil gaya", queue se hata do
//   GET  /api/connect/status  ?key=..               <- {smsOnline, lastPush, lastPull, queued}
//
// Key khud server par plain save nahi hoti (sirf SHA-256 hash). Message 7 din tak queue me rehta hai.

const http = require("http"), fs = require("fs"), path = require("path"), crypto = require("crypto");
const PORT = +process.env.PORT || 4100;
const FILE = process.env.CONNECT_DATA || path.join(__dirname, "connect-data.json");
const TTL = 7 * 864e5, MAXQ = 200, MAXBODY = 20000;

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "Content-Type, Authorization",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Cache-Control": "no-store"
};
const send = (r, code, obj) => { if (r.writableEnded) return; r.writeHead(code, { ...cors, "Content-Type": "application/json" }); r.end(JSON.stringify(obj)); };
const norm = k => String(k == null ? "" : k).trim().toUpperCase();
const validKey = k => /^[A-Z0-9-]{4,64}$/.test(k);
const hk = k => crypto.createHash("sha256").update(k).digest("hex");

let db = {};
try { db = JSON.parse(fs.readFileSync(FILE, "utf8")); } catch (e) {}
let dirty = false;
const persist = () => { dirty = true; };
setInterval(() => {
  const now = Date.now();
  for (const h of Object.keys(db)) {
    const b = db[h];
    b.q = b.q.filter(m => now - m.ts < TTL);
    if (!b.q.length && now - Math.max(b.lastPull, b.lastPush) > 30 * 864e5) { delete db[h]; dirty = true; }
  }
  if (dirty) { dirty = false; try { fs.writeFileSync(FILE, JSON.stringify(db)); } catch (e) { console.error("save failed:", e.message); } }
}, 2000).unref();

const box = h => db[h] || (db[h] = { q: [], lastPull: 0, lastPush: 0 });
const waiters = new Map();   // hash -> {res, timer}
const wake = h => {
  const w = waiters.get(h); if (!w) return;
  waiters.delete(h); clearTimeout(w.timer);
  box(h).lastPull = Date.now();
  send(w.res, 200, { ok: true, messages: box(h).q.map(({ id, sender, text, ts }) => ({ id, sender, text, ts })) });
};

// simple IP rate limit: 300 req / minute
const hits = new Map();
setInterval(() => hits.clear(), 60000).unref();
const limited = ip => { const n = (hits.get(ip) || 0) + 1; hits.set(ip, n); return n > 300; };

const readBody = (q, cb) => {
  let raw = "", dead = false;
  q.on("data", c => { raw += c; if (raw.length > MAXBODY && !dead) { dead = true; cb(null); q.destroy(); } });
  q.on("end", () => { if (dead) return; try { cb(JSON.parse(raw || "{}")); } catch (e) { cb(null); } });
};

http.createServer((q, r) => {
  if (q.method === "OPTIONS") { r.writeHead(204, cors); return r.end(); }
  const ip = (q.headers["x-forwarded-for"] || q.socket.remoteAddress || "").split(",")[0].trim();
  if (limited(ip)) return send(r, 429, { ok: false, error: "too many requests" });
  const u = new URL(q.url, "http://x"), p = u.pathname;

  if (q.method === "GET" && p === "/") return send(r, 200, { ok: true, service: "nexora-connect-relay" });

  if (q.method === "POST" && p === "/api/connect/push") {
    return readBody(q, b => {
      if (!b) return send(r, 400, { ok: false, error: "bad json" });
      const key = norm(b.key);
      if (!validKey(key)) return send(r, 400, { ok: false, error: "bad key" });
      const text = String(b.text == null ? "" : b.text).slice(0, 2000);
      if (!text.trim()) return send(r, 400, { ok: false, error: "empty text" });
      const sender = (String(b.sender == null ? "" : b.sender).trim() || "Nexora").slice(0, 40);
      const h = hk(key), bx = box(h);
      if (bx.q.length >= MAXQ) bx.q.shift();
      const m = { id: crypto.randomBytes(9).toString("hex"), sender, text, ts: Date.now() };
      bx.q.push(m); bx.lastPush = Date.now(); persist(); wake(h);
      send(r, 200, { ok: true, id: m.id, smsOnline: Date.now() - bx.lastPull < 45000 });
    });
  }

  if (q.method === "GET" && p === "/api/connect/pull") {
    const key = norm(u.searchParams.get("key"));
    if (!validKey(key)) return send(r, 400, { ok: false, error: "bad key" });
    const h = hk(key), bx = box(h), wait = Math.min(25, Math.max(0, +u.searchParams.get("wait") || 0));
    bx.lastPull = Date.now();
    if (bx.q.length || !wait) return send(r, 200, { ok: true, messages: bx.q.map(({ id, sender, text, ts }) => ({ id, sender, text, ts })) });
    const old = waiters.get(h); if (old) { clearTimeout(old.timer); send(old.res, 200, { ok: true, messages: [] }); }
    const timer = setTimeout(() => { waiters.delete(h); bx.lastPull = Date.now(); send(r, 200, { ok: true, messages: [] }); }, wait * 1000);
    waiters.set(h, { res: r, timer });
    q.on("close", () => { const w = waiters.get(h); if (w && w.res === r) { clearTimeout(w.timer); waiters.delete(h); } });
    return;
  }

  if (q.method === "POST" && p === "/api/connect/ack") {
    return readBody(q, b => {
      if (!b) return send(r, 400, { ok: false, error: "bad json" });
      const key = norm(b.key);
      if (!validKey(key)) return send(r, 400, { ok: false, error: "bad key" });
      const ids = new Set(Array.isArray(b.ids) ? b.ids.map(String) : []), bx = box(hk(key));
      bx.q = bx.q.filter(m => !ids.has(m.id)); persist();
      send(r, 200, { ok: true });
    });
  }

  if (q.method === "GET" && p === "/api/connect/status") {
    const key = norm(u.searchParams.get("key"));
    if (!validKey(key)) return send(r, 400, { ok: false, error: "bad key" });
    const h = hk(key), bx = db[h];
    if (!bx) return send(r, 200, { ok: true, smsOnline: false, lastPush: 0, lastPull: 0, queued: 0 });
    return send(r, 200, { ok: true, smsOnline: Date.now() - bx.lastPull < 45000, lastPush: bx.lastPush, lastPull: bx.lastPull, queued: bx.q.length });
  }

  send(r, 404, { ok: false, error: "not found" });
}).listen(PORT, () => console.log("Nexora Connect relay ready: http://localhost:" + PORT));
