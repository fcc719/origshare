package tw.fcc.origshare;

/** The page the RECEIVING phone opens in its browser. */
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
  header { position:sticky; top:0; z-index:5; background:#fff; padding:10px 12px; box-shadow:0 1px 4px rgba(0,0,0,.08); }
  h1 { font-size:18px; margin:0 0 2px; }
  #info { font-size:13px; color:var(--mut); }
  #warn { display:none; margin-top:6px; padding:8px; border-radius:8px; background:#fff1f0; color:#b42318; font-size:13px; }
  .bar { display:flex; gap:6px; flex-wrap:wrap; margin-top:8px; }
  button { border:0; border-radius:999px; padding:8px 14px; font-size:14px; background:#e7ebf7; color:var(--fg); }
  button.pri { background:var(--acc); color:#fff; }
  button:disabled { opacity:.45; }
  #grid { display:grid; grid-template-columns:repeat(3,1fr); gap:3px; padding:3px; }
  .t { position:relative; aspect-ratio:1; background:#dde1ea; overflow:hidden; }
  .t img { width:100%; height:100%; object-fit:cover; display:block; }
  .t .ck { position:absolute; top:5px; right:5px; width:24px; height:24px; border-radius:50%; border:2px solid #fff; background:rgba(0,0,0,.25); }
  .t.sel .ck { background:var(--acc); }
  .t.sel .ck::after { content:"✓"; color:#fff; font-size:15px; position:absolute; left:4px; top:-1px; }
  .t.sel img { opacity:.75; }
  .t .g { position:absolute; left:4px; bottom:4px; font-size:11px; padding:1px 6px; border-radius:6px; background:rgba(0,0,0,.55); color:#fff; }
  .t .g.no { background:rgba(180,35,24,.85); }
  #more { display:block; margin:12px auto 30px; }
  #msg { font-size:13px; color:var(--mut); margin-top:4px; min-height:1em; }
</style>
</head>
<body>
<header>
  <h1>原檔傳</h1>
  <div id="info">連線中…</div>
  <div id="warn">⚠️ 傳送端還沒允許「讀取照片位置」，下載的照片會沒有位置。請在傳送端 App 按「重新授權」。</div>
  <div class="bar">
    <button id="dl" class="pri" disabled>逐張下載（0）</button>
    <button id="zip" disabled>打包 ZIP</button>
    <button id="clr">取消選取</button>
  </div>
  <div id="msg">點照片選取。左下角 📍 = 原檔有拍攝位置，⚠ = 這張本來就沒有位置。</div>
</header>
<div id="grid"></div>
<button id="more">載入更多</button>
<script>
const K = new URLSearchParams(location.search).get('k');
const q = (p, o={}) => p + '?' + new URLSearchParams({k:K, ...o});
const grid = document.getElementById('grid');
const sel = new Map();           // id -> name
let offset = 0, loading = false;
const gpsQueue = []; let gpsActive = 0;

function updateBar() {
  const n = sel.size;
  document.getElementById('dl').textContent = '逐張下載（' + n + '）';
  document.getElementById('dl').disabled = n === 0;
  document.getElementById('zip').disabled = n === 0;
}

function pumpGps() {
  while (gpsActive < 3 && gpsQueue.length) {
    const [id, badge] = gpsQueue.shift();
    gpsActive++;
    fetch(q('/api/gps', {id})).then(r => r.json()).then(j => {
      if (j.has) { badge.textContent = '📍'; badge.title = j.lat.toFixed(5) + ', ' + j.lon.toFixed(5); }
      else { badge.textContent = '⚠ 無位置'; badge.classList.add('no'); }
    }).catch(() => { badge.textContent = '?'; })
      .finally(() => { gpsActive--; pumpGps(); });
  }
}

const io = new IntersectionObserver(es => {
  for (const e of es) if (e.isIntersecting) {
    io.unobserve(e.target);
    gpsQueue.push([e.target.dataset.id, e.target.querySelector('.g')]);
    pumpGps();
  }
}, {rootMargin: '200px'});

async function load() {
  if (loading) return; loading = true;
  const items = await (await fetch(q('/api/list', {offset, limit: 60}))).json();
  offset += items.length;
  for (const it of items) {
    const d = document.createElement('div');
    d.className = 't'; d.dataset.id = it.id;
    const img = document.createElement('img');
    img.loading = 'lazy'; img.src = q('/thumb', {id: it.id}); img.alt = '';
    const ck = document.createElement('div'); ck.className = 'ck';
    const g = document.createElement('div'); g.className = 'g'; g.textContent = '…';
    d.append(img, ck, g);
    d.onclick = () => {
      if (sel.has(it.id)) { sel.delete(it.id); d.classList.remove('sel'); }
      else { sel.set(it.id, it.name); d.classList.add('sel'); }
      updateBar();
    };
    grid.append(d); io.observe(d);
  }
  document.getElementById('more').style.display = items.length < 60 ? 'none' : 'block';
  if (offset === 0) grid.innerHTML = '<p style="padding:16px">沒有照片，或傳送端沒有授權讀取照片。</p>';
  loading = false;
}

document.getElementById('more').onclick = load;
document.getElementById('clr').onclick = () => {
  sel.clear(); document.querySelectorAll('.t.sel').forEach(e => e.classList.remove('sel')); updateBar();
};
document.getElementById('dl').onclick = async () => {
  const ids = [...sel.keys()];
  const msg = document.getElementById('msg');
  for (let i = 0; i < ids.length; i++) {
    msg.textContent = '下載中 ' + (i + 1) + ' / ' + ids.length + '（瀏覽器若詢問「允許下載多個檔案」請按允許）';
    const a = document.createElement('a');
    a.href = q('/file', {id: ids[i]}); a.download = sel.get(ids[i]) || '';
    document.body.append(a); a.click(); a.remove();
    await new Promise(r => setTimeout(r, 900));
  }
  msg.textContent = '已送出 ' + ids.length + ' 個下載。檔案在接收端的「下載」資料夾。';
};
document.getElementById('zip').onclick = () => {
  location.href = q('/zip', {ids: [...sel.keys()].join(',')});
};

fetch(q('/api/info')).then(r => r.json()).then(j => {
  document.getElementById('info').textContent = '傳送端：' + j.device;
  if (!j.location) document.getElementById('warn').style.display = 'block';
});
load();
</script>
</body>
</html>
""";
}
