package tw.fcc.origshare;

/**
 * Browser fallback for receivers without the app. Browsers only allow one download per tap,
 * so: tap a photo = download that photo; several photos = one ZIP. The page can't know whether
 * the browser really saved a file, so it says "已送出", never "已收".
 */
final class WebPage {
    private WebPage() { }

    static final String HTML = """
<!doctype html>
<html lang="zh-Hant">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>原檔傳</title>
<style>
  :root { --acc:#2f5bd3; --bg:#f6f7fb; --fg:#1b1d24; --mut:#6b7080; --ok:#1e7f4e; }
  * { box-sizing:border-box; }
  body { margin:0; font:15px/1.5 system-ui,-apple-system,"Noto Sans TC",sans-serif; background:var(--bg); color:var(--fg); }
  header { position:sticky; top:0; z-index:5; background:#fff; padding:12px 14px; box-shadow:0 1px 4px rgba(0,0,0,.08); }
  h1 { font-size:19px; margin:0; }
  #sub, .note { font-size:13px; color:var(--mut); }
  .app { display:block; margin:10px 0 4px; padding:12px; border-radius:14px; background:var(--acc); color:#fff; text-decoration:none; text-align:center; font-weight:600; }
  .bar { display:flex; gap:8px; flex-wrap:wrap; margin-top:8px; }
  button { border:0; border-radius:999px; padding:10px 16px; font-size:15px; background:#e7ebf7; color:var(--fg); }
  button:disabled { opacity:.45; }
  #grid { display:grid; grid-template-columns:repeat(3,1fr); gap:3px; padding:3px; }
  .t { position:relative; aspect-ratio:1; background:#dde1ea; overflow:hidden; }
  .t img { width:100%; height:100%; object-fit:cover; display:block; }
  .t .ck { position:absolute; top:5px; right:5px; width:24px; height:24px; border-radius:50%; border:2px solid #fff; background:rgba(0,0,0,.25); }
  .t.sel .ck { background:var(--acc); }
  .t.sel .ck::after { content:"✓"; color:#fff; font-size:15px; position:absolute; left:4px; top:-1px; }
  .b { position:absolute; font-size:11px; padding:1px 6px; border-radius:6px; background:rgba(0,0,0,.55); color:#fff; }
  .g { left:4px; bottom:4px; } .g.no { background:rgba(180,35,24,.85); }
  .s { right:4px; bottom:4px; }
  .s.ok { background:rgba(30,127,78,.92); }
  .dlb { position:absolute; left:50%; top:50%; transform:translate(-50%,-50%); background:rgba(0,0,0,.55); color:#fff; border-radius:999px; padding:4px 10px; font-size:13px; text-decoration:none; }
  #empty { display:none; padding:40px 20px; text-align:center; color:var(--mut); }
</style>
</head>
<body>
<header>
  <h1 id="title">連線中…</h1>
  <div id="sub"></div>
  <a class="app" id="app" href="#">用「原檔傳」App 接收（推薦：自動存進相簿、確認存好）</a>
  <div class="note">沒裝 App 也可以：點照片中間的「⬇」單張下載；多張請勾選後按「打包成 ZIP」。</div>
  <div class="bar">
    <button id="zip" disabled>打包成 ZIP</button>
    <button id="all">全選／全不選</button>
    <button id="zin">放大</button>
    <button id="zout">縮小</button>
  </div>
  <div class="note" id="msg">📍有位置　⚠無位置　✓已收＝對方已確認你用 App 收過</div>
</header>
<div id="empty">對方還沒選照片，這頁會自動更新。</div>
<div id="grid"></div>
<button id="more" style="display:none;margin:12px auto 30px;">載入更多</button>
<script>
const K = new URLSearchParams(location.search).get('k');
const q = (p, o={}) => p + '?' + new URLSearchParams({k:K, ...o});
const grid = document.getElementById('grid');
let items = [], version = -1, prefix = '原檔傳_', mode = 'selected', total = 0;
const sel = new Set(), seen = new Set(), sentByBrowser = new Set(), gpsCache = new Map();

if (!/Android/i.test(navigator.userAgent)) document.getElementById('app').style.display = 'none';  // iPhone: no app
document.getElementById('app').href =
  'intent://' + location.host + '/?k=' + K + '#Intent;scheme=origshare;package=tw.fcc.origshare;end';

function bar() {
  document.getElementById('zip').disabled = sel.size === 0;
  document.getElementById('zip').textContent = '打包成 ZIP（' + sel.size + ' 張）';
}

function gpsBadge(el, id) {
  const v = gpsCache.get(id);
  if (v === undefined) {
    el.textContent = '…';
    fetch(q('/api/gps', {id})).then(r => r.json()).then(j => { gpsCache.set(id, j.has ? 1 : 0); gpsBadge(el, id); }).catch(() => {});
  } else if (v) { el.textContent = '📍'; el.className = 'b g'; }
  else { el.textContent = '⚠ 無位置'; el.className = 'b g no'; }
}

function render() {
  grid.innerHTML = '';
  document.getElementById('empty').style.display = items.length ? 'none' : 'block';
  document.getElementById('title').textContent = mode === 'all' ? '對方開放了整個相簿（共 ' + total + ' 個，請自己挑）'
      : items.length ? '對方分享了 ' + items.length + ' 張' : '等待對方選照片';
  document.getElementById('more').style.display = items.length < total ? 'block' : 'none';
  for (const it of items) {
    const d = document.createElement('div');
    d.className = 't' + (sel.has(it.id) ? ' sel' : '');
    const img = document.createElement('img');
    img.loading = 'lazy'; img.src = q('/thumb', {id: it.id, size: 640}); img.alt = '';
    const ck = document.createElement('div'); ck.className = 'ck';
    const g = document.createElement('div'); g.className = 'b g';
    const a = document.createElement('a'); a.className = 'dlb';
    a.href = q('/file', {id: it.id}); a.download = prefix + it.name;
    a.textContent = sentByBrowser.has(it.id) ? '已送出 ⬇' : '⬇';
    a.onclick = (e) => { e.stopPropagation(); sentByBrowser.add(it.id); setTimeout(render, 300); };
    d.append(img, ck, g, a);
    if (it.sent) { const s = document.createElement('div'); s.className = 'b s ok'; s.textContent = '✓已收'; d.append(s); }
    if (it.video) {
      const v = document.createElement('div'); v.className = 'b'; v.style.left = '4px'; v.style.top = '4px';
      const sec = Math.round((it.duration || 0) / 1000);
      v.textContent = '▶ ' + Math.floor(sec / 60) + ':' + String(sec % 60).padStart(2, '0'); d.append(v);
    }
    gpsBadge(g, it.id);
    d.onclick = () => {
      if (sel.has(it.id)) sel.delete(it.id); else sel.add(it.id);
      d.classList.toggle('sel', sel.has(it.id)); bar();
    };
    grid.append(d);
  }
  bar();
}

async function page(reset) {
  const j = await (await fetch(q('/api/list', {offset: reset ? 0 : items.length, limit: 150}))).json();
  mode = j.mode || 'selected'; total = j.total || 0;
  items = reset ? j.items : items.concat(j.items);
  const ids = new Set(items.map(i => i.id));
  for (const id of [...sel]) if (!ids.has(id)) sel.delete(id);
  for (const it of j.items) if (!seen.has(it.id)) { seen.add(it.id); if (!it.sent && mode !== 'all') sel.add(it.id); }
  render();
}
document.getElementById('more').onclick = () => page(false);

async function poll() {
  try {
    const j = await (await fetch(q('/api/list', {limit: 0}))).json();
    if (j.version !== version) { version = j.version; await page(true); }
  } catch (e) {
    document.getElementById('title').textContent = '連線中斷：請確認對方的「原檔傳」畫面還開著';
  }
  setTimeout(poll, 3000);
}

let cols = 3;
try { cols = +(localStorage.getItem('cols') || 3); } catch (e) {}
function setCols(n) {
  cols = Math.max(1, Math.min(6, n));
  grid.style.gridTemplateColumns = 'repeat(' + cols + ',1fr)';
  try { localStorage.setItem('cols', cols); } catch (e) {}
}
setCols(cols);
document.getElementById('zin').onclick = () => setCols(cols - 1);
document.getElementById('zout').onclick = () => setCols(cols + 1);

document.getElementById('all').onclick = () => {
  const all = sel.size === items.length; sel.clear();
  if (!all) items.forEach(i => sel.add(i.id));
  render();
};
document.getElementById('zip').onclick = () => {
  location.href = q('/zip', {ids: [...sel].join(',')});
  document.getElementById('msg').textContent = 'ZIP 已送出：在「下載」資料夾，解壓縮後照片才會出現在相簿。';
};

fetch(q('/api/info')).then(r => r.json()).then(j => {
  prefix = j.prefix || prefix;
  document.getElementById('sub').textContent = '來自：' + j.device + (j.location ? '' : '（⚠ 對方未開啟位置權限）');
});
poll();
</script>
</body>
</html>
""";
}
