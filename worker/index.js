/* 마이트립로그 짧은 공유 링크 서버 (Cloudflare Worker + KV)
   POST /s           앱이 공유 내용을 올림 → { id, url } (짧은 주소)
   GET  /<id>        받는 사람이 누름 → 카톡 미리보기용 제목·설명·사진(og 태그)을 주고, 사람은 원래 공유 화면으로 바로 이동
   GET  /i/<id>.jpg  미리보기 사진
   공유 내용은 1년 뒤 자동으로 지워짐. 원래 화면 주소는 마이트립로그 웹(github.io/placebook) 안쪽만 허용
   ── AI (v253) ──
   GET  /ai/ping     AI를 쓸 수 있는지 { on }
   POST /ai/blurb    추천 장소 한 줄 설명. { items:[{id,name,types,addr}] } → { b:{id:설명} }
                     설명은 AI가 쓴 우리 글이라 place ID별로 저장해 모든 사용자가 같이 씀(구글 내용은 저장하지 않음)
   AI 스위치: wrangler.toml [vars] AI_ON = "1" (끄려면 "0"). 키: Cloudflare 대시보드 › mtl › 설정 › 변수 및 비밀 › ANTHROPIC_API_KEY */
const WEB = 'https://dukong2-stack.github.io/placebook/';
const TTL = 60 * 60 * 24 * 365;           // 1년
const MAX_URL = 120000, MAX_IMG = 250000; // 글자 수 / 사진 바이트
const AB = '23456789abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ';   // 헷갈리는 0 O 1 l I 뺌

const cors = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET,POST,OPTIONS', 'Access-Control-Allow-Headers': 'Content-Type,X-App,X-Dev' };
const AI_MODEL = 'claude-haiku-5-5';
const AI_DAY_ITEMS = 300;                 // 폰 하나가 하루에 새로 설명을 받을 수 있는 장소 수 (저장된 설명은 세지 않음)
const B_TTL = 60 * 60 * 24 * 180;         // 설명 보관 180일
const aiOn = env => env.AI_ON === '1' && !!env.ANTHROPIC_API_KEY;
const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { 'Content-Type': 'application/json; charset=utf-8', ...cors } });
const esc = s => String(s || '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const rid = n => { const b = crypto.getRandomValues(new Uint8Array(n)); return [...b].map(x => AB[x % AB.length]).join(''); };

export default {
  async fetch(req, env) {
    const url = new URL(req.url), path = url.pathname;
    if (req.method === 'OPTIONS') return new Response(null, { headers: cors });

    if (path === '/ai/ping') return json({ on: aiOn(env) });
    if (path === '/ai/blurb' && req.method === 'POST') return aiBlurb(req, env);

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

async function aiBlurb(req, env) {
  if (req.headers.get('X-App') !== 'mtl') return json({ error: 'app' }, 403);
  if (!aiOn(env)) return json({ b: {}, off: true });
  let body; try { body = await req.json(); } catch (e) { return json({ error: 'json' }, 400); }
  const items = (Array.isArray(body.items) ? body.items : []).filter(x => x && x.id && x.name).slice(0, 20)
    .map(x => ({ id: String(x.id).slice(0, 120), name: String(x.name).slice(0, 80), types: String(x.types || '').slice(0, 80), addr: String(x.addr || '').slice(0, 120) }));
  const out = {}, need = [];
  for (const x of items) { const v = await env.KV.get('b:' + x.id); if (v !== null) out[x.id] = v; else need.push(x); }
  if (!need.length) return json({ b: out });
  const dev = String(req.headers.get('X-Dev') || 'anon').slice(0, 40), day = new Date().toISOString().slice(0, 10), qk = 'q:' + dev + ':' + day;
  const used = +(await env.KV.get(qk)) || 0;
  if (used + need.length > AI_DAY_ITEMS) return json({ b: out, limit: true });
  await env.KV.put(qk, String(used + need.length), { expirationTtl: 60 * 60 * 48 });
  const list = need.map((x, i) => `${i + 1}. id=${x.id} | ${x.name} | ${x.types} | ${x.addr}`).join('\n');
  const prompt = `여행 앱의 추천 장소 목록이다. 장소마다 여행자에게 도움이 되는 한국어 한 줄 설명을 써라.
규칙: 25자 이내, 널리 알려진 사실만(무엇을 하는 곳·대표 볼거리·대표 메뉴·언제 가면 좋은지), 평점·가격·영업시간·과장 표현 금지, 확실하지 않으면 빈 문자열.
답은 JSON 객체 하나로만: {"id값":"설명", ...}

${list}`;
  let txt = '';
  try {
    const r = await fetch('https://api.anthropic.com/v1/messages', {
      method: 'POST',
      headers: { 'content-type': 'application/json', 'x-api-key': env.ANTHROPIC_API_KEY, 'anthropic-version': '2023-06-01' },
      body: JSON.stringify({ model: AI_MODEL, max_tokens: 1200, messages: [{ role: 'user', content: prompt }] })
    });
    if (!r.ok) return json({ b: out, err: 'ai' + r.status });
    const d = await r.json();
    txt = (d.content || []).map(c => c.text || '').join('');
  } catch (e) { return json({ b: out, err: 'ai' }); }
  let got = {};
  try { const m = txt.match(/\{[\s\S]*\}/); got = m ? JSON.parse(m[0]) : {}; } catch (e) { got = {}; }
  for (const x of need) {
    const v = typeof got[x.id] === 'string' ? got[x.id].replace(/\s+/g, ' ').trim().slice(0, 40) : '';
    out[x.id] = v;
    await env.KV.put('b:' + x.id, v, { expirationTtl: B_TTL });
  }
  return json({ b: out });
}

function page404() {
  return new Response(`<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>마이트립로그</title>
<style>body{margin:0;font-family:system-ui,sans-serif;background:#F3F3F7;color:#14142B;display:grid;place-items:center;min-height:100vh;text-align:center;padding:20px}a{color:#E6337A;font-weight:700}</style></head>
<body><div><p style="font-size:40px;margin:0">🗺</p><p>공유 기간(1년)이 지났거나 없는 링크예요.</p><p><a href="${WEB}get.html">마이트립로그 알아보기</a></p></div></body></html>`,
    { status: 404, headers: { 'Content-Type': 'text/html; charset=utf-8' } });
}
