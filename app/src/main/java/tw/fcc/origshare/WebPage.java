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
  :root { --acc:#2f5bd3; --bg:#f6f7fb; --fg:#1b1d24; --mut:#6b7080; }
  * { box-sizing:border-box; }
  body { margin:0; font:15px/1.5 system-ui,-apple-system,"Noto Sans TC",sans-serif; background:var(--bg); color:var(--fg); }
  header { position:sticky; top:0; z-index:5; background:#fff; padding:12px 14px; box-shadow:0 1px 4px rgba(0,0,0,.08); }
  h1 { font-size:19px; margin:0; }
  #sub { font-size:13px; color:var(--mut); }
  .bar { display:flex; gap:8px; flex-wrap:wrap; margin-top:10px; }
  button { border:0; border-radius:999px; padding:10px 16px; font-size:15px; background:#e7ebf7; color:var(--fg); }
  button.pri { background:var(--acc); color:#fff; }
  button:disabled { opacity:.45; }
  #msg { font-size:13px; color:var(--mut); margin-top:6px; min-height:1em; }
  #grid { display:grid; grid-template-columns:repeat(3,1fr); gap:3px; padding:3px; }
  .t { position:relative; aspect-ratio:1; background:#dde1ea; overflow:hidden; }
  .t img { width:100%; height:100%; object-fit:cover; display:block; }
  .t .ck { position:absolute; top:5px; right:5px; width:24px; height:24px; border-radius:50%; border:2px solid #fff; background:rgba(0,0,0,.25); }
  .t.sel .ck { background:var(--acc); }
  .t.sel .ck::after { content:"✓"; color:#fff; font-size:15px; position:absolute; left:4px; top:-1px; }
  .t .g { position:absolute; left:4px; bottom:4px; font-size:11px; padding:1px 6px; border-radius:6px; background:rgba(0,0,0,.55); color:#fff; }
  .t .g.no { background:rgba(180,35,24,.85); }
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
  <div id="msg">📍＝照片有拍攝位置　⚠＝拍的時候就沒記錄位置</div>
</header>
<div id="empty">對方還沒選照片。<br>請對方在「原檔傳」裡按「選擇要分享的照片」，這頁會自動更新。</div>
<div id="grid"></div>
<script>
const K = new URLSearchParams(location.search).get('k');
const q = (p, o={}) => p + '?' + new URLSearchParams({k:K, ...o});
const grid = document.getElementById('grid');
let items = [], sel = new Set(), version = -1;

function bar() {
  const n = sel.size;
  document.getElementById('dl').textContent = '下載 ' + n + ' 張';
  document.getElementById('dl').disabled = n === 0;
  document.getElementById('zip').disabled = n === 0;
}

function gps(id, badge) {
  fetch(q('/api/gps', {id})).then(r => r.json()).then(j => {
    if (j.has) badge.textContent = '📍';
    else { badge.textContent = '⚠ 無位置'; badge.classList.add('no'); }
  }).catch(() => { badge.textContent = '?'; });
}

function render() {
  grid.innerHTML = '';
  document.getElementById('empty').style.display = items.length ? 'none' : 'block';
  document.getElementById('title').textContent = items.length
      ? '對方分享了 ' + items.length + ' 張照片給你' : '等待對方選照片';
  for (const it of items) {
    const d = document.createElement('div');
    d.className = 't' + (sel.has(it.id) ? ' sel' : '');
    const img = document.createElement('img');
    img.loading = 'lazy'; img.src = q('/thumb', {id: it.id}); img.alt = '';
    const ck = document.createElement('div'); ck.className = 'ck';
    const g = document.createElement('div'); g.className = 'g'; g.textContent = '…';
    d.append(img, ck, g);
    d.onclick = () => {
      if (sel.has(it.id)) { sel.delete(it.id); d.classList.remove('sel'); }
      else { sel.add(it.id); d.classList.add('sel'); }
      bar();
    };
    grid.append(d);
    gps(it.id, g);
  }
  bar();
}

async function poll() {
  try {
    const j = await (await fetch(q('/api/list'))).json();
    if (j.version !== version) {
      version = j.version;
      items = j.items;
      sel = new Set(items.map(i => i.id));   // everything shared is pre-selected
      render();
    }
  } catch (e) {
    document.getElementById('title').textContent = '連線中斷：請確認對方的「原檔傳」畫面還開著';
  }
  setTimeout(poll, 3000);
}

document.getElementById('all').onclick = () => {
  sel = sel.size === items.length ? new Set() : new Set(items.map(i => i.id));
  render();
};
document.getElementById('dl').onclick = async () => {
  const ids = items.filter(i => sel.has(i.id));
  const msg = document.getElementById('msg');
  for (let i = 0; i < ids.length; i++) {
    msg.textContent = '下載中 ' + (i + 1) + ' / ' + ids.length + '（瀏覽器問「允許下載多個檔案」請按允許）';
    const a = document.createElement('a');
    a.href = q('/file', {id: ids[i].id}); a.download = ids[i].name || '';
    document.body.append(a); a.click(); a.remove();
    await new Promise(r => setTimeout(r, 900));
  }
  msg.textContent = '完成：' + ids.length + ' 張已存到這支手機的「下載」資料夾。';
};
document.getElementById('zip').onclick = () => {
  location.href = q('/zip', {ids: [...sel].join(',')});
};

fetch(q('/api/info')).then(r => r.json()).then(j => {
  document.getElementById('sub').textContent = '來自：' + j.device + (j.location ? '' : '（⚠ 對方未開啟位置權限）');
});
poll();
</script>
</body>
</html>
""";
}
