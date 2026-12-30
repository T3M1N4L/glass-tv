'use strict';
const $ = id => document.getElementById(id);
let state = null, page = 'remote', editing = false, seeking = false, sentAt = 0, artKey = '';

async function call(path, body, raw) {
  const go = () => fetch('/api/' + path, body === undefined ? {} : { method: 'POST', headers: { 'X-TV': '1' }, body: raw ? body : JSON.stringify(body) });
  let r = await go();
  if (r.status === 401 && await resume()) r = await go();
  const out = await r.json().catch(() => ({}));
  if (r.status === 401) { showPair(); throw new Error(''); }
  if (!r.ok) throw new Error(out.error || 'Something went wrong');
  return out;
}
const ask = (path, body, raw) => call(path, body, raw).then(r => { if (path === 'key') soon(); return r; }).catch(e => { if (e.message) toast(e instanceof TypeError ? 'Can’t reach the TV' : e.message); return null; });
function toast(s) { const t = $('toast'); t.textContent = s; t.classList.add('show'); clearTimeout(toast.t); toast.t = setTimeout(() => t.classList.remove('show'), 2600); }
// A button press may open or close a text box: look sooner than usual, twice as some take a moment.
const soon = () => { clearTimeout(soon.a); clearTimeout(soon.b); soon.a = setTimeout(refresh, 250); soon.b = setTimeout(refresh, 800); };
const buzz = () => navigator.vibrate && navigator.vibrate(8);

// ---- pairing
// The key also lives in a cookie. This copy signs the page back in if the browser clears that.
const kept = () => { try { return localStorage.getItem('tv'); } catch { return null; } };
const keep = key => { try { key ? localStorage.setItem('tv', key) : localStorage.removeItem('tv'); } catch { } };
async function resume() {
  if (!kept()) return false;
  const r = await fetch('/api/resume', { method: 'POST', headers: { 'X-TV': '1' }, body: JSON.stringify({ key: kept() }) }).catch(() => null);
  if (r && r.status === 401) keep(null);
  return !!r && r.ok;
}
function showPair() { $('app').hidden = true; $('pair').hidden = false; }
async function pair(code) {
  $('pairError').textContent = '';
  try { keep((await call('pair', { code })).key); $('code').blur(); start(); } catch (e) { $('pairError').textContent = e.message; $('code').value = ''; }
}
$('code').addEventListener('input', e => {
  const d = e.target.value.replace(/\D/g, '').slice(0, 6);
  e.target.value = d.length > 3 ? d.slice(0, 3) + ' ' + d.slice(3) : d;
  if (d.length === 6) pair(d);
});

// ---- state
// On a computer with this page in front, the TV needn't show its own keyboard.
const atKeyboard = () => document.hasFocus() && matchMedia('(pointer: fine)').matches;
addEventListener('focus', () => refresh());
async function refresh() {
  if (document.hidden || $('app').hidden) return;
  try { state = await call(atKeyboard() ? 'state?typist=1' : 'state'); draw(); refresh.down = 0; } catch (e) { if (e.message && ++refresh.down === 3) toast('Can’t reach the TV'); }
}
function draw() {
  const wall = state.showing;
  if (wall && draw.wall !== wall) { draw.wall = wall; $('wall').style.backgroundImage = `url("/api/wallpaper?name=${encodeURIComponent(wall)}")`; }
  const t = state.track;
  $('player').hidden = !t;
  if (t) {
    $('title').textContent = t.title; $('artist').textContent = t.artist;
    const key = t.pkg + t.art;
    if (key !== artKey) { artKey = key; $('art').src = t.art ? '/api/art?k=' + t.art : '/api/icon?pkg=' + encodeURIComponent(t.pkg); $('art').className = t.art ? '' : 'icon'; }
    $('bars').classList.toggle('on', t.playing);
    $('iconPlay').toggleAttribute('hidden', t.playing); $('iconPause').toggleAttribute('hidden', !t.playing);
    document.querySelectorAll('[data-media=previous],[data-media=next]').forEach(b => b.hidden = !t.skips);
    t.seen = performance.now(); clock();
  }
  if (!editing) grid();
  pictures();
  widgets();
  textBox();
}
const mmss = ms => { const s = Math.max(0, Math.floor(ms / 1000)), m = Math.floor(s / 60); return (m > 59 ? Math.floor(m / 60) + ':' + String(m % 60).padStart(2, '0') : m) + ':' + String(s % 60).padStart(2, '0'); };
function clock() {
  const t = state && state.track; if (!t || seeking) return;
  document.querySelector('.time').hidden = !t.duration;
  const p = Math.min(t.duration, t.position + (t.playing ? performance.now() - t.seen : 0));
  $('at').textContent = mmss(p); $('left').textContent = '−' + mmss(t.duration - p);
  const v = t.duration ? p / t.duration * 1000 : 0; $('seek').value = v; $('seek').style.setProperty('--v', v / 10 + '%');
}
$('seek').addEventListener('input', e => { seeking = true; e.target.style.setProperty('--v', e.target.value / 10 + '%'); $('at').textContent = mmss(e.target.value / 1000 * state.track.duration); });
$('seek').addEventListener('change', async e => { await ask('media', { action: 'seek', to: Math.round(e.target.value / 1000 * state.track.duration) }); seeking = false; setTimeout(refresh, 300); });

// ---- buttons
document.querySelectorAll('[data-media]').forEach(b => b.onclick = async () => { buzz(); await ask('media', { action: b.dataset.media }); setTimeout(refresh, 250); });
document.querySelectorAll('.round[data-key]').forEach(b => b.onclick = () => { buzz(); ask('key', { key: b.dataset.key }); });
document.querySelectorAll('[data-volume]').forEach(b => b.onclick = () => { buzz(); ask('volume', { by: +b.dataset.volume }); });
$('sleep').onclick = () => { buzz(); ask('sleep', {}); };
$('search').onsubmit = async e => { e.preventDefault(); const q = $('query').value.trim(); if (!q) return; $('query').blur(); if (await ask('search', { text: q })) { toast('Searching on the TV'); $('query').value = ''; } };

// Typing: what's in this box is mirrored into the text box open on the TV, a change at a time and in order.
const typed = $('type'); let sent = '', line = Promise.resolve();
function mirror(enter) {
  const now = typed.value; let same = 0; while (same < now.length && same < sent.length && now[same] === sent[same]) same++;
  if (same && /[\uD800-\uDBFF]/.test(now[same - 1] || '') ) same--;   // never half an emoji
  const o = { rub: sent.length - same, text: now.slice(same), enter: !!enter }; sent = now;
  if (!o.rub && !o.text && !enter) return;
  line = line.then(async () => { if (!await ask('type', o)) empty(); });
}
const empty = () => { typed.value = sent = ''; };
typed.addEventListener('input', e => { if (!e.isComposing) mirror(); });
typed.addEventListener('compositionend', () => mirror());
typed.addEventListener('keydown', e => {
  if (e.isComposing) return;
  if (e.key === 'Enter') { e.preventDefault(); mirror(true); empty(); setTimeout(refresh, 400); }
  else if (e.key === 'Escape') typed.blur();
  else if (e.key === 'ArrowUp' || e.key === 'ArrowDown') { e.preventDefault(); ask('key', { key: e.key === 'ArrowUp' ? 'up' : 'down' }); setTimeout(refresh, 500); }
  else if (e.key === 'Backspace' && !typed.value) { e.preventDefault(); line = line.then(() => ask('type', { rub: -1, text: '' })); }   // what was there before
});
// Only there while a text box is open on the TV.
function textBox() {
  const t = state.typing, id = t ? t.id : '';
  $('typing').hidden = !t; typed.placeholder = t && t.secret ? 'Type the password' : 'Type here, it appears on the TV';
  if (id === textBox.id) return;
  textBox.id = id; empty(); typed.type = t && t.secret ? 'password' : 'text';
  // On a computer, start typing straight away when a box opens on the TV.
  if (t && matchMedia('(pointer: fine)').matches && !document.activeElement.matches('input')) typed.focus();
  if (!t && document.activeElement === typed) typed.blur();
}

// The clickpad: press an edge or the middle, hold an edge to repeat, or swipe across it.
const pad = $('pad'); let touch = null;
const ring = pad.querySelector('.ring'), SPOT = { up: ['50%', '8%'], right: ['92%', '50%'], down: ['50%', '92%'], left: ['8%', '50%'] };
const aim = key => { if (SPOT[key]) { ring.style.setProperty('--x', SPOT[key][0]); ring.style.setProperty('--y', SPOT[key][1]); } };   // stays there while it fades
const glow = key => { aim(key); ring.classList.toggle('lit', !!SPOT[key]); pad.querySelector('.ok').classList.toggle('down', key === 'ok'); };
pad.addEventListener('pointerover', e => { const b = e.pointerType === 'mouse' && e.target.closest('button'), k = b && b.dataset.key; if (!touch) aim(k); ring.classList.toggle('over', !!SPOT[k]); });
pad.addEventListener('pointerleave', () => ring.classList.remove('over'));
const send = key => { buzz(); ask('key', { key }); };
pad.addEventListener('pointerdown', e => {
  pad.setPointerCapture(e.pointerId);
  const r = pad.getBoundingClientRect(), x = e.clientX - r.left - r.width / 2, y = e.clientY - r.top - r.height / 2;
  const key = Math.hypot(x, y) < r.width * .27 ? 'ok' : Math.abs(x) > Math.abs(y) ? (x > 0 ? 'right' : 'left') : (y > 0 ? 'down' : 'up');
  touch = { x: e.clientX, y: e.clientY, key, moved: false }; glow(key);
  pad.style.transform = `perspective(700px) rotateX(${-y / r.height * 12}deg) rotateY(${x / r.width * 12}deg) scale(.985)`;
  if (key !== 'ok') touch.wait = setTimeout(() => { touch.held = true; send(key); touch.repeat = setInterval(() => send(key), 170); }, 420);
});
pad.addEventListener('pointermove', e => {
  if (!touch || touch.held) return;
  const dx = e.clientX - touch.x, dy = e.clientY - touch.y, step = 46;
  if (Math.max(Math.abs(dx), Math.abs(dy)) < step) return;
  clearTimeout(touch.wait); touch.moved = true; touch.x = e.clientX; touch.y = e.clientY;
  send(Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 'right' : 'left') : (dy > 0 ? 'down' : 'up'));
});
const lift = tap => { if (!touch) return; clearTimeout(touch.wait); clearInterval(touch.repeat); if (tap && !touch.moved && !touch.held) send(touch.key); touch = null; pad.style.transform = ''; setTimeout(glow, 90); };
pad.addEventListener('pointerup', () => lift(true)); pad.addEventListener('pointercancel', () => lift(false));
// Keyboards and screen readers click without a pointer.
pad.querySelectorAll('button').forEach(b => b.addEventListener('click', e => { if (e.detail === 0) send(b.dataset.key); }));
// A button clicked with the mouse shouldn't keep the space bar to itself.
addEventListener('click', e => { const b = e.detail > 0 && e.target.closest('button'); if (b) b.blur(); });
addEventListener('keydown', e => {
  if (e.target.matches('input') || (page !== 'remote' && innerWidth < 900) || $('app').hidden || e.metaKey || e.ctrlKey) return;
  const onButton = e.target.matches('button');   // reached with Tab: these press it
  const k = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right', Enter: onButton ? null : 'ok', ' ': onButton ? null : 'ok', Escape: 'back', Backspace: 'back', x: 'back', X: 'back' }[e.key];
  if (k) { e.preventDefault(); glow(k); setTimeout(glow, 140); ask('key', { key: k }); }
});

// ---- apps
function grid() {
  const key = JSON.stringify(state.apps); if (grid.key === key) return; grid.key = key;
  $('grid').replaceChildren(...state.apps.map(a => {
    const b = document.createElement('button'), i = new Image(), s = document.createElement('span');
    i.src = '/api/icon?pkg=' + encodeURIComponent(a.pkg); i.alt = ''; s.textContent = (a.locked ? '🔒 ' : '') + a.label; b.dataset.pkg = a.pkg; b.append(i, s);
    b.onclick = async () => { if (editing) return; buzz(); if (await ask('open', { pkg: a.pkg })) toast(a.locked ? 'Enter the PIN on the TV' : 'Opening ' + a.label); };
    return b;
  }));
}
$('arrange').onclick = async () => {
  editing = !editing; $('grid').classList.toggle('edit', editing); $('arrange').classList.toggle('on', editing); $('arrange').textContent = editing ? 'Done' : 'Edit';
  if (!editing && await ask('order', { pkgs: [...$('grid').children].map(b => b.dataset.pkg) })) { toast('Saved'); setTimeout(refresh, 900); }
};
let held = null;
$('grid').addEventListener('pointerdown', e => { const b = e.target.closest('button'); if (!editing || !b) return; held = b; b.classList.add('held'); $('grid').setPointerCapture(e.pointerId); buzz(); });
$('grid').addEventListener('pointermove', e => {
  if (!held) return;
  const over = document.elementsFromPoint(e.clientX, e.clientY).map(x => x.closest('#grid > button')).find(x => x && x !== held);
  if (!over || performance.now() - sentAt < 160) return;
  sentAt = performance.now(); const all = [...$('grid').children];
  all.indexOf(over) > all.indexOf(held) ? over.after(held) : over.before(held); buzz();
});
['pointerup', 'pointercancel'].forEach(n => $('grid').addEventListener(n, () => { if (held) held.classList.remove('held'); held = null; }));

// ---- wallpapers
function pictures() {
  const key = JSON.stringify([state.wallpapers, state.showing]); if (pictures.key === key) return; pictures.key = key;
  $('pictures').replaceChildren(...state.wallpapers.map((n, k) => {
    const d = document.createElement('div'), b = document.createElement('button'), i = new Image();
    d.className = n === state.showing ? 'on' : ''; b.className = 'pic'; b.setAttribute('aria-label', 'Wallpaper ' + (k + 1)); i.src = '/api/wallpaper?name=' + encodeURIComponent(n); i.alt = ''; i.loading = 'lazy'; b.append(i);
    b.onclick = async () => { buzz(); if (await ask('wallpaper', { name: n })) setTimeout(refresh, 1200); }; d.append(b);
    if (n.startsWith('own/')) { const x = document.createElement('button'); x.className = 'glass bin'; x.textContent = '×'; x.setAttribute('aria-label', 'Delete'); x.onclick = async () => { if (confirm('Delete this wallpaper from the TV?') && await ask('remove', { name: n })) setTimeout(refresh, 600); }; d.append(x); }
    return d;
  }));
}
$('file').onchange = async e => {
  for (const f of e.target.files) { toast('Sending to the TV…'); if (!await ask('upload', f, true)) break; toast('It’s on your TV'); }
  e.target.value = ''; setTimeout(refresh, 1200);
};

// ---- widgets
const row = (label, on, set) => {
  const d = document.createElement('div'), s = document.createElement('span'), b = document.createElement('button');
  d.className = 'item'; s.textContent = label; b.className = 'switch'; b.setAttribute('role', 'switch'); b.setAttribute('aria-label', label); b.setAttribute('aria-checked', on);
  b.onclick = () => { buzz(); set(b.getAttribute('aria-checked') !== 'true'); }; d.append(s, b); return d;
};
async function change(o) { await ask('view', o); widgets.key = ''; await refresh(); }
let lifted = null;
function widgets() {
  const v = state.view, key = JSON.stringify(v); if (!v || widgets.key === key || lifted) return; widgets.key = key;
  const names = Object.fromEntries(v.kinds.map(k => [k.id, k.name])), off = v.kinds.map(k => k.id).filter(k => !v.widgets.includes(k));
  $('kinds').replaceChildren(...[...v.widgets, ...off].map(id => {
    const on = v.widgets.includes(id), d = row(names[id], on, want => {
      if (want && v.widgets.length >= v.most) return toast(`There’s room for ${v.most}. Turn one off first`);
      if (!want && v.widgets.length === 1) return toast('Keep at least one');
      change({ widgets: want ? [...v.widgets, id] : v.widgets.filter(x => x !== id) });
    });
    d.dataset.id = id;
    if (on) {
      const g = document.createElement('button'); g.className = 'grip'; g.setAttribute('aria-label', `Move ${names[id]}. Use the up and down arrow keys`); g.textContent = '≡';
      g.onkeydown = e => {
        const by = { ArrowUp: -1, ArrowDown: 1 }[e.key], i = v.widgets.indexOf(id), to = i + by; if (!by) return;
        e.preventDefault(); e.stopPropagation(); if (to < 0 || to >= v.widgets.length) return;
        const all = [...v.widgets]; [all[i], all[to]] = [all[to], all[i]]; change({ widgets: all }).then(() => document.querySelector(`[data-id=${id}] .grip`)?.focus());
      };
      d.prepend(g);
    }
    return d;
  }));
  document.querySelectorAll('[data-units]').forEach(b => { b.setAttribute('aria-pressed', b.dataset.units === v.units); b.onclick = () => { buzz(); change({ units: b.dataset.units }); }; });
  $('leagues').replaceChildren(...v.leagues.map(l => {
    const b = document.createElement('button'); b.className = 'glass pill' + (l.on ? ' on' : ''); b.textContent = l.name; b.setAttribute('aria-pressed', l.on);
    b.onclick = () => { buzz(); change({ league: l.name, on: !l.on }); }; return b;
  }));
  $('watching').replaceChildren(row('Show on the TV', v.watching, on => change({ watching: on })), ...v.apps.map(a => row(a.label, a.on, on => change({ app: a.pkg, on }))),
    row('Find Missing Artwork', v.findArt, on => change({ findArt: on })));
}
$('kinds').addEventListener('pointerdown', e => { if (!e.target.matches('.grip')) return; lifted = e.target.closest('.item'); lifted.classList.add('held'); $('kinds').setPointerCapture(e.pointerId); buzz(); });
$('kinds').addEventListener('pointermove', e => {
  if (!lifted) return;
  const all = [...$('kinds').children].filter(x => x.querySelector('.grip')), over = all.find(x => { const r = x.getBoundingClientRect(); return x !== lifted && e.clientY > r.top + r.height * .25 && e.clientY < r.bottom - r.height * .25; });
  if (over) { all.indexOf(over) > all.indexOf(lifted) ? over.after(lifted) : over.before(lifted); buzz(); }
});
['pointerup', 'pointercancel'].forEach(n => $('kinds').addEventListener(n, () => {
  if (!lifted) return;
  lifted.classList.remove('held'); lifted = null;
  const now = [...$('kinds').children].filter(x => x.querySelector('.grip')).map(x => x.dataset.id);
  if (now.join() !== state.view.widgets.join()) change({ widgets: now });
}));

// ---- glass
// Chrome and its relatives can run what's behind an element through an SVG filter, so there the glass
// bends the wallpaper as a thick pane would: strongly at the rim, a little more for blue than for red.
// Safari and Firefox can't, and keep the blur in app.css.
const bends = /Chrom(e|ium)\//.test(navigator.userAgent);
function lensMap(w, h, r, rim) {   // where each point looks: red across, green down, grey for straight through
  const c = document.createElement('canvas'); c.width = w; c.height = h;
  const g = c.getContext('2d'), d = g.createImageData(w, h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const px = x + .5 - w / 2, py = y + .5 - h / 2, qx = Math.abs(px) - (w / 2 - r), qy = Math.abs(py) - (h / 2 - r);
    const ox = Math.max(qx, 0), oy = Math.max(qy, 0), out = Math.hypot(ox, oy), deep = r - (out + Math.min(Math.max(qx, qy), 0));
    let nx = 0, ny = 0; if (out > 0) { nx = ox / out; ny = oy / out; } else if (qx > qy) nx = 1; else ny = 1;
    const t = Math.max(0, 1 - deep / rim), k = deep < 0 ? 0 : 1 - Math.sqrt(1 - t * t * .98), i = (y * w + x) * 4;   // a rounded edge
    d.data[i] = 128 - 127 * k * nx * Math.sign(px); d.data[i + 1] = 128 - 127 * k * ny * Math.sign(py); d.data[i + 2] = 128; d.data[i + 3] = 255;
  }
  g.putImageData(d, 0, 0); return c.toDataURL();
}
const svg = (n, a, ...kids) => { const e = document.createElementNS('http://www.w3.org/2000/svg', n); for (const k in a) e.setAttribute(k, a[k]); e.append(...kids); return e; };
let lenses = null;
function bend(el) {
  const w = el.offsetWidth, h = el.offsetHeight; if (!w || !h) return;
  const r = Math.min(parseFloat(getComputedStyle(el).borderTopLeftRadius) || 0, w / 2, h / 2) || 0, round = getComputedStyle(el).borderTopLeftRadius.includes('%') ? Math.min(w, h) / 2 : r;
  const id = `lens-${w}-${h}-${Math.round(round)}`;
  if (!document.getElementById(id)) {
    const rim = Math.min(Math.min(w, h) * .42, 46), push = rim * 1.5, f = svg('filter', { id, x: 0, y: 0, width: w, height: h, filterUnits: 'userSpaceOnUse', primitiveUnits: 'userSpaceOnUse', 'color-interpolation-filters': 'sRGB' });
    const map = svg('feImage', { x: 0, y: 0, width: w, height: h, preserveAspectRatio: 'none', result: 'map' }); map.setAttribute('href', lensMap(w, h, round, rim));
    f.append(map, svg('feGaussianBlur', { in: 'SourceGraphic', stdDeviation: 1.1, result: 'soft' }));
    const only = { r: '1 0 0 0 0  0 0 0 0 0  0 0 0 0 0  0 0 0 1 0', g: '0 0 0 0 0  0 1 0 0 0  0 0 0 0 0  0 0 0 1 0', b: '0 0 0 0 0  0 0 0 0 0  0 0 1 0 0  0 0 0 1 0' };
    [['r', .9], ['g', 1], ['b', 1.1]].forEach(([c, k]) => f.append(svg('feDisplacementMap', { in: 'soft', in2: 'map', scale: push * k, xChannelSelector: 'R', yChannelSelector: 'G', result: c + '0' }),
      svg('feColorMatrix', { in: c + '0', type: 'matrix', values: only[c], result: c })));
    f.append(svg('feBlend', { in: 'r', in2: 'g', mode: 'screen', result: 'rg' }), svg('feBlend', { in: 'rg', in2: 'b', mode: 'screen' }));
    lenses.append(f);
  }
  el.style.setProperty('--lens', `url(#${id}) saturate(1.35) brightness(1.1)`); el.classList.add('bent');
}
if (bends) {
  lenses = svg('svg', { width: 0, height: 0, 'aria-hidden': 'true' }); lenses.style.position = 'absolute'; document.body.append(lenses);
  const sizes = new ResizeObserver(all => all.forEach(x => bend(x.target)));
  document.querySelectorAll('#remote .glass, .tabs').forEach(e => sizes.observe(e));
}

// ---- pages
document.querySelectorAll('.tabs button').forEach(b => b.onclick = () => {
  page = b.dataset.page; if (editing) $('arrange').click();
  document.querySelectorAll('.page').forEach(p => p.hidden = p.id !== page);
  document.querySelectorAll('.tabs button').forEach(x => x === b ? x.setAttribute('aria-current', 'page') : x.removeAttribute('aria-current')); scrollTo(0, 0);
});
async function start() {
  try { state = await call('state'); } catch (e) { if (e.message) { showPair(); $('pairError').textContent = 'Can’t reach the TV'; } return; }
  $('pair').hidden = true; $('app').hidden = false; draw();
}
const fromQr = /^#(\d{6})$/.exec(location.hash);
if (location.hash) history.replaceState(null, '', '/');
start().then(() => { if (fromQr && $('app').hidden) pair(fromQr[1]); });
setInterval(refresh, 1500); setInterval(clock, 500); document.addEventListener('visibilitychange', refresh);
