package tw.fcc.origshare;

/** The page the RECEIVING phone opens. It only ever sees the photos the sender chose. */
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
  #sub { font-size:13px; color:var(--mut); }
  .bar { display:flex; gap:8px; flex-wrap:wrap; margin-top:10px; }
  button { border:0; border-radius:999px; padding:10px 16px; font-size:15px; background:#e7ebf7; color:var(--fg); }
  button.pri { background:var(--acc); color:#fff; }
  button:disabled { opacity:.45; }
  #msg { font-size:13px; color:var(--mut); margin-top:6px; }
  #msg b { color:var(--fg); }
  details { font-size:13px; color:var(--mut); margin-top:6px; }
  #grid { display:grid; grid-template-columns:repeat(3,1fr); gap:3px; padding:3px; }
  .t { position:relative; aspect-ratio:1; background:#dde1ea; overflow:hidden; }
  .t img { width:100%; height:100%; object-fit:cover; display:block; }
  .t .ck { position:absolute; top:5px; right:5px; width:24px; height:24px; border-radius:50%; border:2px solid #fff; background:rgba(0,0,0,.25); }
  .t.sel .ck { background:var(--acc); }
  .t.sel .ck::after { content:"✓"; color:#fff; font-size:15px; position:absolute; left:4px; top:-1px; }
  .b { position:absolute; font-size:11px; padding:1px 6px; border-radius:6px; background:rgba(0,0,0,.55); color:#fff; }
  .g { left:4px; bottom:4px; } .g.no { background:rgba(180,35,24,.85); }
  .s { right:4px; bottom:4px; display:none; }
  .s.on { display:block; }
  .s.ok { background:rgba(30,127,78,.92); }
  .s.dl { background:rgba(47,91,211,.92); }
  .s.err { background:rgba(180,35,24,.92); }
  .t.done img { opacity:.55; }
  #empty { display:none; padding:40px 20px; text-align:center; color:var(--mut); }
</style>
</head>
<body>
<header>
  <h1 id="title">連線中…</h1>
  <div id="sub"></div>
  <div class="bar">
    <button id="dl" class="pri" disabled>下載</button>
    <button id="zip" disabled>打包成 ZIP</button>
    <button id="all">全選／全不選</button>
  </div>
  <div id="msg">📍有位置　⚠無位置　<span style="color:var(--ok)">✓已收</span>＝這張傳過了，預設不勾，避免重複下載</div>
  <details><summary>下載的照片存在哪裡？</summary>
    存在這支手機的「下載（Download）」資料夾，檔名開頭是「<b id="pfx">原檔傳_</b>」。<br>
    • 三星：「我的檔案」→ 下載，或搜尋「原檔傳」<br>
    • 相簿 App：相簿 →「Download／下載」。相簿依「拍攝日期」排序，所以舊照片會排在當天的位置，不會出現在最上面。
  </details>
</header>
<div id="empty">對方還沒選照片。<br>請對方在「原檔傳」裡按「選擇照片」，這頁會自動更新。</div>
<div id="grid"></div>
<script>
const K = new URLSearchParams(location.search).get('k');
const q = (p, o={}) => p + '?' + new URLSearchParams({k:K, ...o});
const grid = document.getElementById('grid');
const msg = document.getElementById('msg');
let items = [], version = -1, busy = false;
const sel = new Set(), seen = new Set(), state = new Map(), gpsCache = new Map();
let prefix = '原檔傳_';

function bar() {
  const n = sel.size;
  const dl = document.getElementById('dl');
  dl.textContent = busy ? '下載中…' : '下載 ' + n + ' 張';
  dl.disabled = busy || n === 0;
  document.getElementById('zip').disabled = busy || n === 0;
}

function stateBadge(el, it) {
  const st = state.get(it.id);
  el.className = 'b s';
  if (st === 'dl') { el.textContent = '下載中'; el.classList.add('on', 'dl'); }
  else if (st === 'err') { el.textContent = '失敗'; el.classList.add('on', 'err'); }
  else if (st === 'ok' || it.sent) { el.textContent = '✓已收'; el.classList.add('on', 'ok'); }
}

function gpsBadge(el, id) {
  const v = gpsCache.get(id);
  if (v === undefined) {
    el.textContent = '…';
    fetch(q('/api/gps', {id})).then(r => r.json()).then(j => {
      gpsCache.set(id, j.has ? 1 : 0); gpsBadge(el, id);
    }).catch(() => {});
  } else if (v) { el.textContent = '📍'; el.className = 'b g'; }
  else { el.textContent = '⚠ 無位置'; el.className = 'b g no'; }
}

function render() {
  grid.innerHTML = '';
  document.getElementById('empty').style.display = items.length ? 'none' : 'block';
  const got = items.filter(i => i.sent || state.get(i.id) === 'ok').length;
  document.getElementById('title').textContent = items.length
      ? '對方分享了 ' + items.length + ' 張（已收 ' + got + ' 張）' : '等待對方選照片';
  for (const it of items) {
    const d = document.createElement('div');
    const done = it.sent || state.get(it.id) === 'ok';
    d.className = 't' + (sel.has(it.id) ? ' sel' : '') + (done ? ' done' : '');
    const img = document.createElement('img');
    img.loading = 'lazy'; img.src = q('/thumb', {id: it.id}); img.alt = '';
    const ck = document.createElement('div'); ck.className = 'ck';
    const g = document.createElement('div'); g.className = 'b g';
    const s = document.createElement('div');
    d.append(img, ck, g, s);
    gpsBadge(g, it.id);
    stateBadge(s, it);
    d.onclick = () => {
      if (busy) return;
      if (sel.has(it.id)) sel.delete(it.id); else sel.add(it.id);
      d.classList.toggle('sel', sel.has(it.id));
      bar();
    };
    grid.append(d);
  }
  bar();
}

async function poll() {
  try {
    const j = await (await fetch(q('/api/list'))).json();
    if (j.version !== version && !busy) {
      version = j.version;
      items = j.items;
      const ids = new Set(items.map(i => i.id));
      for (const id of [...sel]) if (!ids.has(id)) sel.delete(id);
      for (const it of items) {
        if (!seen.has(it.id)) { seen.add(it.id); if (!it.sent) sel.add(it.id); }
        if (it.sent) sel.delete(it.id);
      }
      render();
    }
  } catch (e) {
    document.getElementById('title').textContent = '連線中斷：請確認對方的「原檔傳」畫面還開著';
  }
  setTimeout(poll, 3000);
}

async function saveOne(it) {
  const r = await fetch(q('/file', {id: it.id}));
  if (!r.ok) throw new Error(r.status);
  const expect = +r.headers.get('Content-Length');
  const blob = await r.blob();
  if (expect && blob.size !== expect) throw new Error('size');
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url; a.download = prefix + it.name;
  document.body.append(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60000);
}

document.getElementById('all').onclick = () => {
  if (busy) return;
  const all = sel.size === items.length;
  sel.clear();
  if (!all) items.forEach(i => sel.add(i.id));
  render();
};

document.getElementById('dl').onclick = async () => {
  const todo = items.filter(i => sel.has(i.id));
  busy = true; bar();
  let ok = 0, bad = 0;
  for (let i = 0; i < todo.length; i++) {
    const it = todo[i];
    state.set(it.id, 'dl'); render();
    msg.innerHTML = '下載中 <b>' + (i + 1) + ' / ' + todo.length + '</b>（瀏覽器問「允許下載多個檔案」請按允許）';
    try { await saveOne(it); state.set(it.id, 'ok'); sel.delete(it.id); ok++; }
    catch (e) { state.set(it.id, 'err'); bad++; }
    await new Promise(r => setTimeout(r, 400));
  }
  busy = false;
  msg.innerHTML = '<b>完成：成功 ' + ok + ' 張' + (bad ? '，失敗 ' + bad + ' 張（仍保持勾選，可再按一次下載）' : '') +
      '</b>。檔案在「下載」資料夾，檔名開頭「' + prefix + '」。';
  version = -1;      // pick up the sender's "delivered" marks
  render();
};

document.getElementById('zip').onclick = () => {
  location.href = q('/zip', {ids: [...sel].join(',')});
  sel.clear(); render();
  msg.innerHTML = '<b>ZIP 下載中</b>：完成後在「下載」資料夾，需要解壓縮才會出現在相簿。';
};

fetch(q('/api/info')).then(r => r.json()).then(j => {
  prefix = j.prefix || prefix;
  document.getElementById('pfx').textContent = prefix;
  document.getElementById('sub').textContent = '來自：' + j.device + (j.location ? '' : '（⚠ 對方未開啟位置權限，照片會沒有位置）');
});
poll();
</script>
</body>
</html>
""";
}
