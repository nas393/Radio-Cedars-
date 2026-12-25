// The front-door lock. On Vercel this runs before every page, file and API call
// (the files in public/ never reach server.js, so the lock has to live here).
//
// The code is the SITE_CODE setting in Vercel, never in this public repo.
// Changing SITE_CODE and redeploying signs everybody out.
export const config = { runtime: 'edge' };

// The switch: true = everyone needs the code, false = open to everyone.
// Android has the same switch in Lock.kt (ON).
const LOCKED = false;

const COOKIE = 'sawt_key';
const YEAR = 60 * 60 * 24 * 365;
const TRIES = 10, WINDOW = 15 * 60;   // wrong codes allowed per address, per 15 minutes
const FRAMES = "frame-ancestors 'self' https://q-os-taupe.vercel.app https://q-os-git-feat-neon-accent-studio-nas393s-projects.vercel.app";

// Open without the code: jobs with their own rules, what phones need to update or
// show the installed icon, and the empty-room pictures (already public on GitHub).
const OPEN = new Set(['/api/alerts/check', '/api/health', '/api/qos/pending', '/sw.js', '/robots.txt',
  '/manifest.webmanifest', '/radio.webmanifest', '/icon.svg', '/icon-180.png', '/icon-192.png', '/icon-512.png',
  '/radio-180.png', '/radio-192.png', '/radio-512.png']);
const ROOM = /^\/room\/[\w/-]+\.(jpg|png)$/;

const go = () => new Response(null, { headers: { 'x-middleware-next': '1' } });

async function keyFor(code) {
  const secret = process.env.KV_REST_API_TOKEN || process.env.UPSTASH_REDIS_REST_TOKEN || code;
  const enc = new TextEncoder();
  const k = await crypto.subtle.importKey('raw', enc.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const sig = await crypto.subtle.sign('HMAC', k, enc.encode('sawt-lock:' + code));
  return [...new Uint8Array(sig)].map(b => b.toString(16).padStart(2, '0')).join('');
}

function same(a, b) {
  if (a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
}

async function redis(...command) {
  const url = process.env.KV_REST_API_URL || process.env.UPSTASH_REDIS_REST_URL;
  const token = process.env.KV_REST_API_TOKEN || process.env.UPSTASH_REDIS_REST_TOKEN;
  if (!url || !token) return null;
  try {
    const r = await fetch(url, { method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: JSON.stringify(command.map(String)), signal: AbortSignal.timeout(4000) });
    return (await r.json()).result;
  } catch { return null; }
}

const json = (status, body, headers = {}) => new Response(JSON.stringify(body), {
  status, headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', ...headers }
});

async function unlock(request, url, code, key) {
  if (request.method !== 'POST') return json(405, { error: 'POST only', code: 'method' });
  const ip = (request.headers.get('x-forwarded-for') || 'x').split(',')[0].trim();
  const slot = `lock:${ip}`;
  if (Number(await redis('GET', slot)) >= TRIES) return json(429, { error: 'too many tries', code: 'wait' });
  let given = '';
  try { given = String((await request.json()).code || '').slice(0, 40); } catch { /* counts as a wrong code */ }
  // Arabic keyboards type ١٠١٠
  given = given.trim().replace(/[٠-٩]/g, d => '٠١٢٣٤٥٦٧٨٩'.indexOf(d)).replace(/[۰-۹]/g, d => '۰۱۲۳۴۵۶۷۸۹'.indexOf(d));
  if (!same(given, code)) {
    if (Number(await redis('INCR', slot)) === 1) await redis('EXPIRE', slot, WINDOW);
    return json(403, { error: 'wrong code', code: 'wrong' });
  }
  // SameSite=None + Partitioned: it must also work inside the Q OS frame
  const tail = url.protocol === 'https:' ? 'Secure; SameSite=None; Partitioned' : 'SameSite=Lax';
  return json(200, { ok: true, key }, { 'Set-Cookie': `${COOKIE}=${key}; Path=/; Max-Age=${YEAR}; HttpOnly; ${tail}` });
}

export default async function middleware(request) {
  const url = new URL(request.url);
  const path = url.pathname;
  if (!LOCKED) {
    // app 7.4 still shows its code screen: let any code open it
    return path === '/api/unlock' ? json(200, { ok: true, key: 'open' }) : go();
  }
  if (OPEN.has(path) || ROOM.test(path)) return go();

  const code = (process.env.SITE_CODE || '').trim();
  if (code) {
    const key = await keyFor(code);
    if (path === '/api/unlock') return unlock(request, url, code, key);
    const cookie = (request.headers.get('cookie') || '').split(/;\s*/).find(c => c.startsWith(COOKIE + '='));
    const given = request.headers.get('x-sawt-key') || (cookie ? cookie.slice(COOKIE.length + 1) : '');   // header: the Android app
    if (same(given, key)) return go();
  }
  // no SITE_CODE set: stay shut rather than quietly open
  if (path.startsWith('/api/')) return json(401, { error: 'locked', code: 'locked' });
  return new Response(PAGE, {
    status: 401,
    headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store', 'X-Robots-Tag': 'noindex', 'X-Content-Type-Options': 'nosniff', 'Content-Security-Policy': FRAMES }
  });
}

const PAGE = `<!doctype html>
<html lang="ar" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="robots" content="noindex"><meta name="theme-color" content="#17120e">
<title>صوت البيت · Sawt el Beit</title><link rel="icon" href="/icon.svg"><link rel="manifest" href="/manifest.webmanifest"><link rel="apple-touch-icon" href="/icon-180.png">
<style>
*{box-sizing:border-box}html,body{height:100%;margin:0}
body{display:grid;place-items:center;padding:24px;color:#f2e8d5;font:16px/1.5 system-ui,sans-serif;background:linear-gradient(#17120ecc,#17120eee),#17120e url(/room/night-s.jpg) center/cover fixed}
form{width:min(320px,100%);text-align:center}
h1{margin:0 0 4px;font-size:34px;color:#e2c27a}p{margin:0 0 20px}small{display:block;opacity:.75}
input{width:100%;height:60px;border:1px solid #c9a45c;border-radius:14px;background:#f2e8d5;color:#231a12;font-size:28px;letter-spacing:.35em;text-align:center}
button{width:100%;height:54px;margin-top:12px;border:0;border-radius:14px;background:#d9a441;color:#231a12;font:600 18px system-ui,sans-serif}
input:focus-visible,button:focus-visible{outline:3px solid #fff;outline-offset:2px}button:disabled{opacity:.6}
#m{min-height:48px;margin:14px 0 0;color:#ffb9a6}
</style></head><body>
<form id="f"><h1>صوت البيت</h1>
<p><label for="c">حط الرمز لتفوت<small lang="en" dir="ltr">Enter the code · Entrez le code</small></label></p>
<input id="c" name="code" type="password" inputmode="numeric" autocomplete="current-password" dir="ltr" required autofocus>
<button id="b">فوت · Open</button><p id="m" role="alert"></p></form>
<script>
// remove the offline copy an earlier visit left on this device
if (window.caches) caches.keys().then(function (k) { k.forEach(function (n) { if (n.indexOf('sawt-') === 0) caches.delete(n); }); }).catch(function () {});
var f = document.getElementById('f'), c = document.getElementById('c'), b = document.getElementById('b'), m = document.getElementById('m');
f.addEventListener('submit', function (e) {
  e.preventDefault(); b.disabled = true; m.textContent = '';
  fetch('/api/unlock', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ code: c.value }) })
    .then(function (r) {
      if (r.ok) return location.reload();
      m.textContent = r.status === 429 ? 'جرّبت كتير. نطور ربع ساعة. · Too many tries. Wait 15 minutes.' : 'الرمز غلط · Wrong code';
      c.value = ''; b.disabled = false; c.focus();
    })
    .catch(function () { m.textContent = 'ما في إنترنت · No connection'; b.disabled = false; });
});
</script></body></html>`;
