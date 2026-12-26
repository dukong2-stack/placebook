/* 마이트립로그 짧은 공유 링크 서버 (Cloudflare Worker + KV)
   POST /s           앱이 공유 내용을 올림 → { id, url } (짧은 주소)
   GET  /<id>        받는 사람이 누름 → 카톡 미리보기용 제목·설명·사진(og 태그)을 주고, 사람은 원래 공유 화면으로 바로 이동
   GET  /i/<id>.jpg  미리보기 사진
   공유 내용은 1년 뒤 자동으로 지워짐. 원래 화면 주소는 마이트립로그 웹(github.io/placebook) 안쪽만 허용 */
const WEB = 'https://dukong2-stack.github.io/placebook/';
const TTL = 60 * 60 * 24 * 365;           // 1년
const MAX_URL = 120000, MAX_IMG = 250000; // 글자 수 / 사진 바이트
const AB = '23456789abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ';   // 헷갈리는 0 O 1 l I 뺌

const cors = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET,POST,OPTIONS', 'Access-Control-Allow-Headers': 'Content-Type,X-App' };
const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { 'Content-Type': 'application/json; charset=utf-8', ...cors } });
const esc = s => String(s || '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const rid = n => { const b = crypto.getRandomValues(new Uint8Array(n)); return [...b].map(x => AB[x % AB.length]).join(''); };

export default {
  async fetch(req, env) {
    const url = new URL(req.url), path = url.pathname;
    if (req.method === 'OPTIONS') return new Response(null, { headers: cors });

    if (path === '/s' && req.method === 'POST') {
      if (req.headers.get('X-App') !== 'mtl') return json({ error: 'app' }, 403);
      let b; try { b = await req.json(); } catch (e) { return json({ error: 'json' }, 400); }
      const u = String(b.u || '');
      if (!u.startsWith(WEB) || u.length > MAX_URL) return json({ error: 'url' }, 400);
      let id = '';
      for (let i = 0; i < 5; i++) { const c = rid(6); if (!(await env.KV.get('s:' + c))) { id = c; break; } }
      if (!id) return json({ error: 'busy' }, 503);
      let img = false;
      if (typeof b.img === 'string' && b.img.startsWith('data:image/jpeg;base64,')) {
        try {
          const bin = Uint8Array.from(atob(b.img.slice(23)), c => c.charCodeAt(0));
          if (bin.length <= MAX_IMG) { await env.KV.put('i:' + id, bin, { expirationTtl: TTL }); img = true; }
        } catch (e) {}
      }
      const rec = { u, t: String(b.t || '마이트립로그').slice(0, 80), d: String(b.d || '').slice(0, 160), s: String(b.s || '마이트립로그').slice(0, 40), img, at: Date.now() };
      await env.KV.put('s:' + id, JSON.stringify(rec), { expirationTtl: TTL });
      return json({ id, url: url.origin + '/' + id });
    }

    let m = path.match(/^\/i\/([A-Za-z0-9]{6})\.jpg$/);
    if (m) {
      const bin = await env.KV.get('i:' + m[1], 'arrayBuffer');
      if (!bin) return new Response('', { status: 404 });
      return new Response(bin, { headers: { 'Content-Type': 'image/jpeg', 'Cache-Control': 'public, max-age=86400' } });
    }

    m = path.match(/^\/([A-Za-z0-9]{6})$/);
    if (m) {
      const raw = await env.KV.get('s:' + m[1]);
      if (!raw) return page404();
      const r = JSON.parse(raw), go = r.u, img = r.img ? url.origin + '/i/' + m[1] + '.jpg' : WEB + 'icon-512.png';
      const html = `<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(r.t)}</title>
<meta property="og:type" content="website"><meta property="og:site_name" content="${esc(r.s)}">
<meta property="og:title" content="${esc(r.t)}"><meta property="og:description" content="${esc(r.d)}">
<meta property="og:image" content="${esc(img)}"><meta property="og:image:width" content="800"><meta property="og:image:height" content="420">
<meta property="og:url" content="${esc(url.origin + path)}"><meta name="twitter:card" content="summary_large_image">
<meta name="robots" content="noindex">
<style>body{margin:0;font-family:system-ui,sans-serif;background:#F3F3F7;color:#14142B;display:grid;place-items:center;min-height:100vh;text-align:center}a{color:#E6337A;font-weight:700}</style>
<script>location.replace(${JSON.stringify(go)})</script></head>
<body><div><p>📍 마이트립로그로 여는 중…</p><p><a href="${esc(go)}">바로 열기</a></p></div></body></html>`;
      return new Response(html, { headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'public, max-age=300' } });
    }

    if (path === '/' || path === '') return Response.redirect(WEB + 'get.html', 302);
    return page404();
  }
};

function page404() {
  return new Response(`<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>마이트립로그</title>
<style>body{margin:0;font-family:system-ui,sans-serif;background:#F3F3F7;color:#14142B;display:grid;place-items:center;min-height:100vh;text-align:center;padding:20px}a{color:#E6337A;font-weight:700}</style></head>
<body><div><p style="font-size:40px;margin:0">🗺</p><p>공유 기간(1년)이 지났거나 없는 링크예요.</p><p><a href="${WEB}get.html">마이트립로그 알아보기</a></p></div></body></html>`,
    { status: 404, headers: { 'Content-Type': 'text/html; charset=utf-8' } });
}
