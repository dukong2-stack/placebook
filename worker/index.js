/* 마이트립로그 짧은 공유 링크 서버 (Cloudflare Worker + KV)
   POST /s           앱이 공유 내용을 올림 → { id, url } (짧은 주소)
   GET  /<id>        받는 사람이 누름 → 카톡 미리보기용 제목·설명·사진(og 태그)을 주고, 사람은 원래 공유 화면으로 바로 이동
   GET  /i/<id>.jpg  미리보기 사진
   공유 내용은 1년 뒤 자동으로 지워짐. 원래 화면 주소는 마이트립로그 웹(github.io/placebook) 안쪽만 허용
   ── AI (v253) ──
   GET  /ai/ping     AI를 쓸 수 있는지 { on }
   POST /ai/blurb    추천 장소 한 줄 설명. { items:[{id,name,types,addr}] } → { b:{id:설명} }
                     설명은 AI가 쓴 우리 글이라 place ID별로 저장해 모든 사용자가 같이 씀(구글 내용은 저장하지 않음)
   POST /ai/plan     적거나 붙여 넣은 일정 글 → { plan:{title,start,end,hotels[],items[]} }  (폰 하나 하루 30번)
   POST /ai/blog     블로그용 글의 제목·도입부·장소 한 줄 설명 { facts } → { blog:{title,intro,blurbs:{장소:설명}} } (폰 하나 하루 20번)
   ── 블로그 그림 (v264) ──
   POST /bimg        블로그용 지도·그래프 그림 { img:'data:image/jpeg;base64,…' } → { url }  (폰 하나 하루 120장, 지우지 않음)
   GET  /b/<id>.jpg  블로그 글에 들어간 그림
   ── 주변 장소 (v272) ──
   GET  /osm?lat=&lng=&r=  오픈스트리트맵 장소(관광지·식당·카페·숙소·역·공항) → { list:[{id,n,k,la,lo,b,f}] }
                           지역 칸(약 550m) 단위로 KV에 30일 모아 두고 모든 사용자가 재사용 (OSM은 출처 표시하면 저장·공유 가능)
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
    if (path === '/ai/plan' && req.method === 'POST') return aiPlan(req, env);
    if (path === '/ai/blog' && req.method === 'POST') return aiBlog(req, env);
    if (path === '/osm') return osmNear(url, env);
    if (path === '/bimg' && req.method === 'POST') {
      if (req.headers.get('X-App') !== 'mtl') return json({ error: 'app' }, 403);
      let b; try { b = await req.json(); } catch (e) { return json({ error: 'json' }, 400); }
      const im = String(b.img || '');
      if (!im.startsWith('data:image/jpeg;base64,')) return json({ error: 'img' }, 400);
      let bin; try { bin = Uint8Array.from(atob(im.slice(23)), c => c.charCodeAt(0)); } catch (e) { return json({ error: 'img' }, 400); }
      if (bin.length > 400000) return json({ error: 'big' }, 413);
      if (!(await aiQuota(req, env, 'i', 120))) return json({ limit: true });
      let id = '';
      for (let i = 0; i < 5; i++) { const c = rid(8); if (!(await env.KV.get('bi:' + c))) { id = c; break; } }
      if (!id) return json({ error: 'busy' }, 503);
      await env.KV.put('bi:' + id, bin);   // 블로그 글에 계속 보여야 하므로 지우지 않음
      return json({ url: url.origin + '/b/' + id + '.jpg' });
    }
    {
      const bm = path.match(/^\/b\/([A-Za-z0-9]{8})\.jpg$/);
      if (bm) {
        const bin = await env.KV.get('bi:' + bm[1], 'arrayBuffer');
        if (!bin) return new Response('', { status: 404 });
        return new Response(bin, { headers: { 'Content-Type': 'image/jpeg', 'Cache-Control': 'public, max-age=31536000, immutable', 'Access-Control-Allow-Origin': '*' } });
      }
    }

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

// 폰 하나가 하루에 쓸 수 있는 횟수
async function aiQuota(req, env, kind, limit) {
  const dev = String(req.headers.get('X-Dev') || 'anon').slice(0, 40), day = new Date().toISOString().slice(0, 10), k = 'q' + kind + ':' + dev + ':' + day;
  const used = +(await env.KV.get(k)) || 0;
  if (used >= limit) return false;
  await env.KV.put(k, String(used + 1), { expirationTtl: 60 * 60 * 48 });
  return true;
}
async function aiCall(env, prompt, max, model) {
  const r = await fetch('https://api.anthropic.com/v1/messages', {
    method: 'POST',
    headers: { 'content-type': 'application/json', 'x-api-key': env.ANTHROPIC_API_KEY, 'anthropic-version': '2023-06-01' },
    body: JSON.stringify({ model: model || AI_MODEL, max_tokens: max, messages: [{ role: 'user', content: prompt }] })
  });
  if (!r.ok) throw new Error('ai' + r.status);
  const d = await r.json();
  const txt = (d.content || []).map(c => c.text || '').join('');
  const m = txt.match(/\{[\s\S]*\}/);
  return m ? JSON.parse(m[0]) : null;
}
async function aiPlan(req, env) {
  if (req.headers.get('X-App') !== 'mtl') return json({ error: 'app' }, 403);
  if (!aiOn(env)) return json({ off: true });
  let b; try { b = await req.json(); } catch (e) { return json({ error: 'json' }, 400); }
  const text = String(b.text || '').slice(0, 8000), ctx = b.ctx || {};
  if (text.trim().length < 4) return json({ error: 'empty' }, 400);
  if (!(await aiQuota(req, env, 'p', 30))) return json({ limit: true });
  const prompt = `여행 일정 글을 읽고 여행 계획 데이터로 바꿔라. 글은 메모·카톡·여행사 일정표·예약 확인 메일일 수 있다.
오늘: ${String(ctx.today || '').slice(0, 10)} / 이미 정한 여행 기간: ${String(ctx.start || '없음').slice(0, 10)} ~ ${String(ctx.end || '없음').slice(0, 10)} / 계획 이름: ${String(ctx.title || '').slice(0, 40)}
규칙:
- 글에 있는 것만 쓴다. 추천이나 추측으로 장소를 더하지 않는다.
- 날짜는 YYYY-MM-DD. 연도가 없으면 오늘 이후 가장 가까운 날짜로. 날짜를 알 수 없으면 "".
- 장소 이름은 지도에서 찾기 좋게 원래 이름(현지어·영어)이 글에 있으면 그대로, 도시는 city에.
- kind: hotel(숙소) / sight(관광지) / food(식당) / cafe / shop / etc. 항공편·이동 수단은 넣지 않는다.
- 숙소는 hotels에 체크인 날짜(from)와 체크아웃 날짜(to). 박수만 있으면 from에 박수를 더해 to를 만든다.
- 그날 할 일은 items에 date와 함께. 시간 표시가 있으면 time(HH:MM).
JSON 하나로만 답한다:
{"title":"","start":"","end":"","hotels":[{"name":"","city":"","from":"","to":""}],"items":[{"date":"","name":"","city":"","kind":"","time":""}]}

글:
${text}`;
  try { const plan = await aiCall(env, prompt, 2500); return json({ plan: plan || null }); }
  catch (e) { return json({ err: String(e.message || e) }); }
}
async function aiBlog(req, env) {
  if (req.headers.get('X-App') !== 'mtl') return json({ error: 'app' }, 403);
  if (!aiOn(env)) return json({ off: true });
  let b; try { b = await req.json(); } catch (e) { return json({ error: 'json' }, 400); }
  const facts = JSON.stringify(b.facts || {}).slice(0, 12000);
  if (!(await aiQuota(req, env, 'b', 20))) return json({ limit: true });
  const prompt = `여행 기록 앱이 모은 사실(JSON)로 블로그 글의 제목·도입부와 장소 한 줄 설명을 써라. 한국어, 담백한 말투(~했다).
규칙:
- title: 검색에 잘 걸리는 블로그 제목 한 줄(40자 안팎). 도시·기간·핵심 장소를 넣는다. 과장·이모지 금지.
- intro: 2~3문장. 사실(기간, 도시, 숙소, 걸음, 장소 수, 사용자가 쓴 note·diary)만 쓴다. 맛·날씨·감정을 지어내지 않는다.
- blurbs: places에 있는 장소 중 널리 알려진 관광지·박물관·전망대·공원·유명 가게만, 그 장소가 어떤 곳인지 한 줄(30자 안팎)로. 잘 모르는 곳·체인점·공항·터미널·숙소는 넣지 않는다. 사실과 다를 수 있는 숫자는 쓰지 않는다.
JSON 하나로만 답한다:
{"title":"","intro":"","blurbs":{"장소 이름":"설명"}}

사실:
${facts}`;
  try { const blog = await aiCall(env, prompt, 1500, env.AI_BLOG_MODEL || AI_MODEL); return json({ blog: blog || null }); }
  catch (e) { return json({ err: String(e.message || e) }); }
}

function page404() {
  return new Response(`<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>마이트립로그</title>
<style>body{margin:0;font-family:system-ui,sans-serif;background:#F3F3F7;color:#14142B;display:grid;place-items:center;min-height:100vh;text-align:center;padding:20px}a{color:#E6337A;font-weight:700}</style></head>
<body><div><p style="font-size:40px;margin:0">🗺</p><p>공유 기간(1년)이 지났거나 없는 링크예요.</p><p><a href="${WEB}get.html">마이트립로그 알아보기</a></p></div></body></html>`,
    { status: 404, headers: { 'Content-Type': 'text/html; charset=utf-8' } });
}

/* ---------- 주변 장소: 오픈스트리트맵 (v272) ----------
   칸 크기 0.005도(위도 약 550m). 요청 반경이 걸치는 칸들을 모아 돌려줌. 칸 하나는 Overpass에 한 번만 물어보고 30일 보관. */
const OSM_CELL = 0.005;
function osmKind(t) {
  const a = t.amenity, to = t.tourism, l = t.leisure, h = t.historic, sh = t.shop;
  if (t.aeroway === 'aerodrome' || t.aeroway === 'terminal') return 'air';
  if (t.railway === 'station' || a === 'bus_station' || t.public_transport === 'station' || a === 'ferry_terminal') return 'tr';
  if (a === 'fuel' || t.highway === 'services' || t.highway === 'rest_area') return 'rest';
  if (to === 'hotel' || to === 'motel' || to === 'hostel' || to === 'guest_house') return 'hotel';
  if (a === 'cafe' || sh === 'bakery' || sh === 'coffee' || a === 'ice_cream') return 'cafe';
  if (a === 'restaurant' || a === 'fast_food' || a === 'bar' || a === 'pub' || a === 'food_court' || a === 'biergarten') return 'food';
  if (to === 'attraction' || to === 'museum' || to === 'gallery' || to === 'viewpoint' || to === 'zoo' || to === 'aquarium' || to === 'theme_park' || to === 'artwork'
    || l === 'park' || l === 'garden' || h || a === 'place_of_worship' || a === 'theatre' || a === 'library' || a === 'marketplace' || t.place === 'square' || t.man_made === 'tower' && t['tower:type'] === 'observation') return 'sight';
  return '';
}
async function osmCell(cx, cy, env) {
  const key = `osm:${cx}:${cy}`;
  const hit = await env.KV.get(key, 'json');
  if (hit) return hit;
  const s = cy * OSM_CELL, w = cx * OSM_CELL, n = s + OSM_CELL, e = w + OSM_CELL, bb = `${s},${w},${n},${e}`;
  const q = `[out:json][timeout:20];(
nwr["name"]["tourism"~"^(attraction|museum|gallery|viewpoint|zoo|aquarium|theme_park|hotel|motel|hostel|guest_house)$"](${bb});
nwr["name"]["amenity"~"^(restaurant|fast_food|cafe|bar|pub|food_court|ice_cream|bus_station|ferry_terminal|place_of_worship|theatre|library|marketplace|fuel)$"](${bb});
nwr["name"]["leisure"~"^(park|garden)$"](${bb});
nwr["name"]["historic"](${bb});
nwr["name"]["shop"~"^(bakery|coffee)$"](${bb});
nwr["name"]["railway"="station"](${bb});
nwr["name"]["aeroway"~"^(aerodrome|terminal)$"](${bb});
nwr["name"]["place"="square"](${bb});
);out center bb tags qt 400;`;
  let els = [];
  try {
    const r = await fetch('https://overpass-api.de/api/interpreter', { method: 'POST', body: 'data=' + encodeURIComponent(q), headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'User-Agent': 'MyTripLog/1.0 (dukong2.tistory.com)' } });
    if (!r.ok) return null;   // 바쁘면 저장하지 않고 다음에 다시
    els = (await r.json()).elements || [];
  } catch (err) { return null; }
  const list = [];
  for (const x of els) {
    const t = x.tags || {}, k = osmKind(t); if (!k) continue;
    const la = x.lat ?? (x.center && x.center.lat), lo = x.lon ?? (x.center && x.center.lon); if (la == null || lo == null) continue;
    const b = x.bounds ? [+x.bounds.minlat.toFixed(6), +x.bounds.minlon.toFixed(6), +x.bounds.maxlat.toFixed(6), +x.bounds.maxlon.toFixed(6)] : null;
    list.push({ id: x.type[0] + x.id, n: t['name:ko'] || t.name, en: t.name !== (t['name:ko'] || t.name) ? t.name : undefined, k, la: +la.toFixed(6), lo: +lo.toFixed(6), b,
      f: t.wikidata || t.wikipedia ? 1 : 0 });   // f: 위키데이터·위키백과에 실린 곳 = 잘 알려진 곳 (리뷰 수 대신)
  }
  await env.KV.put(key, JSON.stringify(list), { expirationTtl: 30 * 86400 });
  return list;
}
async function osmNear(url, env) {
  const lat = +url.searchParams.get('lat'), lng = +url.searchParams.get('lng'), r = Math.min(600, Math.max(40, +url.searchParams.get('r') || 150));
  if (!isFinite(lat) || !isFinite(lng) || Math.abs(lat) > 85) return json({ error: 'bad' }, 400);
  const dLa = r / 111320, dLo = r / (111320 * Math.cos(lat * Math.PI / 180));
  const x0 = Math.floor((lng - dLo) / OSM_CELL), x1 = Math.floor((lng + dLo) / OSM_CELL), y0 = Math.floor((lat - dLa) / OSM_CELL), y1 = Math.floor((lat + dLa) / OSM_CELL);
  if ((x1 - x0 + 1) * (y1 - y0 + 1) > 9) return json({ error: 'big' }, 400);
  const cells = []; for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) cells.push(osmCell(x, y, env));
  const got = await Promise.all(cells);
  if (got.some(g => g == null)) return json({ busy: true, list: [] });
  const out = [], seen = new Set();
  for (const L of got) for (const p of L) {
    if (seen.has(p.id)) continue; seen.add(p.id);
    const inB = p.b && lat >= p.b[0] && lat <= p.b[2] && lng >= p.b[1] && lng <= p.b[3];
    const dx = (p.lo - lng) * 111320 * Math.cos(lat * Math.PI / 180), dy = (p.la - lat) * 111320, d = Math.hypot(dx, dy);
    if (d <= r || inB) out.push({ ...p, d: Math.round(d) });
  }
  out.sort((a, b) => a.d - b.d);
  return json({ list: out.slice(0, 40) });
}
