/* Read-aloud for the Smart Document Viewer.
 * - Splits the document into sentences (DOM documents, or the PDF text layer page by page).
 * - Speaks one sentence at a time through the phone's own TTS (Android.ttsSpeak), offline.
 * - Highlights the sentence being read and keeps it on screen.
 * - Long-press a sentence to start reading from there.
 * - Remembers where reading stopped for each file (Android.setPref "pos").
 */
(() => {
'use strict';
const api = window.viewerApi; if (!api) return;
const { S, stage, content, native } = api;
const $ = id => document.getElementById(id);
const Q = new URLSearchParams(location.search);
const RATES = [0.8, 1, 1.2, 1.5, 2];

const R = {
  open: false, playing: false, unit: 0, idx: 0, cur: null, curId: '', seq: 0,
  cache: new Map(), rate: parseFloat(Q.get('rate')) || 1, saved: parsePos(Q.get('pos')), started: false,
};
function parsePos(p){ const m = /^(\d+):(\d+)$/.exec(p || ''); return m ? { unit: +m[1], idx: +m[2] } : null; }
const nativeTts = () => !!(window.Android && window.Android.ttsSpeak);

// ---------------------------------------------------------------- sentence splitting
const SENT = /[^.!?。！？…\n]+(?:[.!?。！？…]+["'”’)\]]*)?|\n+/g;
function segment(text){
  const out = [];
  for (const m of text.matchAll(SENT)){
    let a = m.index, b = a + m[0].length;
    while (a < b && /\s/.test(text[a])) a++;
    while (b > a && /\s/.test(text[b - 1])) b--;
    if (b - a < 1 || !/[\p{L}\p{N}]/u.test(text.slice(a, b))) continue;
    // very long runs (tables, titles without punctuation): cut near 200 chars on a space/comma
    while (b - a > 240){
      const chunk = text.slice(a, a + 220); let cut = Math.max(chunk.lastIndexOf(' '), chunk.lastIndexOf(','));
      if (cut < 80) cut = 200;
      out.push([a, a + cut]); a += cut; while (a < b && /[\s,]/.test(text[a])) a++;
    }
    out.push([a, b]);
  }
  return out;
}

function units(){ return S.kind === 'pdf' ? S.pages : 1; }

async function getUnit(u){
  if (R.cache.has(u)) return R.cache.get(u);
  const list = S.kind === 'pdf' ? await pdfSentences(u + 1) : domSentences();
  R.cache.set(u, list); return list;
}

// DOM documents: group text nodes by their block element, keep a Range per sentence
function domSentences(){
  const blocks = [], map = new Map();
  const tw = document.createTreeWalker(content, NodeFilter.SHOW_TEXT,
    { acceptNode: n => /\S/.test(n.data) ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP });
  for (let n; (n = tw.nextNode());){
    const pe = n.parentElement;
    if (!pe || pe.closest('style,script,.hdr,.pptx-preview-pagination')) continue;
    const b = pe.closest('tr') || pe.closest('p,li,td,th,h1,h2,h3,h4,h5,h6,div,section') || content;
    let e = map.get(b); if (!e){ e = { b, nodes: [] }; map.set(b, e); blocks.push(e); }
    e.nodes.push(n);
  }
  const pages = Array.from(S.pageEls());
  const out = [];
  for (const { b, nodes } of blocks){
    let text = ''; const parts = [];
    nodes.forEach((n, i) => {
      if (i && b.tagName === 'TR' && n.parentElement.closest('td,th') !== nodes[i - 1].parentElement.closest('td,th')) text += ', ';
      parts.push({ n, s: text.length }); text += n.data;
    });
    const at = (off, end) => { // map an offset in `text` to a node position
      for (let i = 0; i < parts.length; i++){
        const p = parts[i], e = p.s + p.n.data.length;
        if (off >= p.s && (off < e || (end && off === e))) return [p.n, off - p.s];
        if (off < p.s) return end ? [parts[i - 1].n, parts[i - 1].n.data.length] : [p.n, 0];
      }
      const l = parts[parts.length - 1]; return [l.n, l.n.data.length];
    };
    let page = 1;
    for (let i = 0; i < pages.length; i++) if (pages[i].contains(b)){ page = i + 1; break; }
    for (const [a, z] of segment(text)){
      const r = document.createRange();
      try { r.setStart(...at(a, false)); r.setEnd(...at(z, true)); } catch (e){ continue; }
      out.push({ text: text.slice(a, z), range: r, page });
    }
  }
  return out;
}

// PDF: text layer of one page; highlight rectangles are stored as fractions of the page
async function pdfSentences(p){
  const page = await S.pdf.getPage(p), vp = page.getViewport({ scale: 1 }), tc = await page.getTextContent();
  let text = ''; const spans = []; let prev = null;
  for (const it of tc.items){
    if (!('str' in it)) continue;
    const t = pdfjsLib.Util.transform(vp.transform, it.transform);
    const h = Math.hypot(t[2], t[3]) || 10, x = t[4], y = t[5] - h * 0.85;
    if (prev && Math.abs(t[5] - prev.base) > prev.h * 1.8) text += '\n';         // paragraph gap
    else if (prev && prev.eol && !/\s$/.test(text)) text += ' ';
    spans.push({ s: text.length, e: text.length + it.str.length,
      r: [x / vp.width, y / vp.height, Math.max(it.width, 2) / vp.width, h * 1.15 / vp.height] });
    text += it.str; prev = { base: t[5], h, eol: it.hasEOL };
  }
  return segment(text).map(([a, z]) => ({
    text: text.slice(a, z).replace(/\s+/g, ' '), page: p,
    rects: spans.filter(s => s.e > a && s.s < z).map(s => s.r),
  }));
}

// ---------------------------------------------------------------- highlight
function clearMark(){
  content.querySelectorAll('.ttsmark').forEach(m => m.remove());
}
function mark(s){
  clearMark(); if (!s) return;
  const sr = stage.getBoundingClientRect(); let top = null, bottom = null;
  if (s.range){
    // draw boxes over the line fragments (works on every WebView version)
    const cr = content.getBoundingClientRect();
    for (const r of s.range.getClientRects()){
      if (r.width < 1 || r.height < 1) continue;
      const d = document.createElement('div'); d.className = 'ttsmark';
      Object.assign(d.style, { left: (r.left - cr.left - 1) + 'px', top: (r.top - cr.top - 1) + 'px', width: (r.width + 2) + 'px', height: (r.height + 2) + 'px' });
      content.appendChild(d);
    }
    const r = s.range.getBoundingClientRect(); top = r.top; bottom = r.bottom;
  } else if (s.rects){
    const pg = S.pageEls()[s.page - 1]; if (!pg) return;
    for (const [x, y, w, h] of s.rects){
      const d = document.createElement('div'); d.className = 'ttsmark';
      Object.assign(d.style, { left: x * 100 + '%', top: y * 100 + '%', width: w * 100 + '%', height: h * 100 + '%' });
      pg.appendChild(d);
    }
    const pr = pg.getBoundingClientRect(), ys = s.rects.map(r => r[1]);
    if (ys.length){ top = pr.top + Math.min(...ys) * pr.height; bottom = pr.top + Math.max(...s.rects.map(r => r[1] + r[3])) * pr.height; }
    else { top = pr.top; bottom = pr.top + 40; }
  }
  // keep the sentence in the upper third, clear of the controls
  if (top != null && (top < sr.top + 60 || bottom > sr.bottom - 220)){
    stage.scrollBy({ top: top - sr.top - sr.height * 0.3, behavior: 'smooth' });
  }
}

// ---------------------------------------------------------------- speaking
function speak(s){
  const id = String(++R.seq); R.curId = id;
  native.call('ttsState', 'playing', s.text);
  $('listenText').textContent = s.text;
  if (nativeTts()) window.Android.ttsSpeak(id, s.text, String(R.rate));
  else if (window.speechSynthesis && window.SpeechSynthesisUtterance){
    const u = new SpeechSynthesisUtterance(s.text); u.lang = 'ko-KR'; u.rate = R.rate;
    u.onend = () => window.viewerTts('done', id); u.onerror = () => window.viewerTts('error', id, '');
    speechSynthesis.cancel(); speechSynthesis.speak(u);
  } else { setPlaying(false); api.toast('이 기기에서는 소리 내어 읽기를 쓸 수 없어요.'); }
}
function hush(){
  R.curId = '';
  if (nativeTts()) window.Android.ttsStop();
  else if (window.speechSynthesis) speechSynthesis.cancel();
}
// called by native code (and by the browser fallback)
window.viewerTts = (ev, id, msg) => {
  if (id !== R.curId) return;
  if (ev === 'done'){ if (R.playing) step(1); }
  else if (ev === 'error'){ setPlaying(false); api.toast(msg || '읽는 중에 문제가 생겼어요.'); }
};

async function go(unit, idx, play){
  const n = units();
  // skip pages without text
  for (let guard = 0; guard < n + 1; guard++){
    if (unit < 0){ unit = 0; idx = 0; }
    if (unit >= n){ finish(); return; }
    const list = await getUnit(unit);
    if (idx < 0){ if (unit === 0){ idx = 0; } else { unit--; idx = (await getUnit(unit)).length - 1; continue; } }
    if (idx < list.length && list.length){
      R.unit = unit; R.idx = idx; R.cur = list[idx];
      mark(R.cur); save();
      if (play) speak(R.cur); else hush();
      return;
    }
    unit++; idx = 0;
  }
  finish();
}
function step(d){ return go(R.unit, R.idx + d, R.playing); }
function finish(){
  setPlaying(false); hush(); clearMark();
  if (!R.cur){ api.toast(S.kind === 'pdf' ? '글자가 없는 문서(스캔본)라 읽을 수 없어요.' : '읽을 글자가 없어요.'); return; }
  api.toast('끝까지 읽었어요.'); R.unit = 0; R.idx = 0; R.cur = null; save();
}
function save(){ native.pref('pos', R.unit + ':' + R.idx); }

function setPlaying(on){
  if (R.playing && !on) native.call('ttsState', 'paused', R.cur ? R.cur.text : '');
  R.playing = on;
  $('listenPlay').textContent = on ? '일시정지' : '이어 읽기';
  $('icPlay').toggleAttribute('hidden', on); $('icPause').toggleAttribute('hidden', !on); // SVG has no .hidden property
  $('ttsPlay').setAttribute('aria-label', on ? '일시정지' : '읽기');
  $('speak').classList.toggle('on', R.open);
}

// where to start when the panel opens
async function startPoint(){
  if (R.saved && (R.saved.unit > 0 || R.saved.idx > 0) && R.saved.unit < units()){
    const s = R.saved; R.saved = null;
    api.toast('지난번에 읽던 곳부터 이어서 읽어요.');
    return [s.unit, s.idx];
  }
  if (S.kind === 'pdf') return [Math.max(0, S.current - 1), 0];
  const list = await getUnit(0), sr = stage.getBoundingClientRect();
  const i = list.findIndex(s => s.range && s.range.getBoundingClientRect().bottom > sr.top + 10);
  return [0, Math.max(0, i)];
}

async function openPanel(){
  if (R.open) return;
  R.open = true; $('tts').hidden = false; $('sheet').hidden = true; $('picker').hidden = true; $('more').classList.remove('on');
  setPlaying(true);
  const [u, i] = await startPoint();
  await go(u, i, true);
}
function closePanel(){
  R.open = false; setPlaying(false); hush(); clearMark(); $('tts').hidden = true; $('speak').classList.remove('on');
  listen(false); setTimer(0, true); native.call('ttsState', 'closed', '');
}

// long-press on a sentence: read from there
async function startAt(x, y){
  if (!S.kind) return;
  let unit = 0, list, best = -1, bestD = Infinity;
  if (S.kind === 'pdf'){
    const el = document.elementFromPoint(x, y); const pg = el && el.closest && el.closest('.page');
    if (!pg) return;
    unit = Array.prototype.indexOf.call(S.pageEls(), pg);
    const r = pg.getBoundingClientRect(), fx = (x - r.left) / r.width, fy = (y - r.top) / r.height;
    list = await getUnit(unit);
    list.forEach((s, i) => s.rects.forEach(([rx, ry, rw, rh]) => {
      const dx = Math.max(rx - fx, 0, fx - rx - rw), dy = Math.max(ry - fy, 0, fy - ry - rh), d = dy * 4 + dx;
      if (d < bestD){ bestD = d; best = i; }
    }));
  } else {
    list = await getUnit(0);
    list.forEach((s, i) => { for (const r of s.range.getClientRects()){
      const dx = Math.max(r.left - x, 0, x - r.right), dy = Math.max(r.top - y, 0, y - r.bottom), d = dy * 4 + dx;
      if (d < bestD){ bestD = d; best = i; }
    } });
  }
  if (best < 0) return;
  R.saved = null;
  if (!R.open){ R.open = true; $('tts').hidden = false; }
  setPlaying(true);
  await go(unit, best, true);
}
(function longPress(){
  let timer = null, x0 = 0, y0 = 0;
  stage.addEventListener('touchstart', e => {
    clearTimeout(timer);
    if (e.touches.length !== 1) return;
    x0 = e.touches[0].clientX; y0 = e.touches[0].clientY;
    timer = setTimeout(() => { timer = null; startAt(x0, y0); }, 550);
  }, { passive: true });
  stage.addEventListener('touchmove', e => {
    if (timer && (e.touches.length !== 1 || Math.hypot(e.touches[0].clientX - x0, e.touches[0].clientY - y0) > 10)){ clearTimeout(timer); timer = null; }
  }, { passive: true });
  const cancel = () => { clearTimeout(timer); timer = null; };
  stage.addEventListener('touchend', cancel); stage.addEventListener('touchcancel', cancel);
  stage.addEventListener('contextmenu', e => { e.preventDefault(); if (!('ontouchstart' in window)) startAt(e.clientX, e.clientY); });
})();

// re-rendering (zoom, sheet tabs) replaces DOM nodes: rebuild and re-mark
window.addEventListener('viewer:relayout', async () => {
  if (S.kind !== 'pdf') R.cache.clear();
  if (!R.open || !R.cur) return;
  const list = await getUnit(R.unit);
  R.cur = list[Math.min(R.idx, list.length - 1)] || null; mark(R.cur);
});
window.addEventListener('viewer:ready', () => {
  $('speak').hidden = false;
  $('ttsRate').textContent = R.rate.toFixed(1) + '×';
  if (R.saved && (R.saved.unit > 0 || R.saved.idx > 0)) setTimeout(() => api.toast('읽던 위치가 있어요. 🔊를 누르면 이어서 읽어요.'), 600);
});

// ---------------------------------------------------------------- controls
$('speak').onclick = () => R.open ? closePanel() : openPanel();
$('ttsClose').onclick = closePanel;
$('ttsPlay').onclick = () => {
  if (R.playing){ setPlaying(false); hush(); }
  else { setPlaying(true); if (R.cur) speak(R.cur); else go(R.unit, R.idx, true); }
};
$('ttsNext').onclick = () => step(1);
$('ttsPrev').onclick = () => step(-1);
$('ttsRate').onclick = () => {
  const i = RATES.findIndex(r => Math.abs(r - R.rate) < .01);
  R.rate = RATES[(i + 1) % RATES.length]; $('ttsRate').textContent = R.rate.toFixed(1) + '×';
  native.pref('ttsRate', String(R.rate));
  if (R.playing && R.cur) speak(R.cur);
};
function togglePlay(){ $('ttsPlay').click(); }
window.viewerReaderCmd = cmd => {
  if (!R.open && cmd !== 'stop' && cmd !== 'sleep'){ openPanel(); return; }
  if (cmd === 'play'){ if (!R.playing) togglePlay(); }
  else if (cmd === 'pause'){ if (R.playing) togglePlay(); }
  else if (cmd === 'toggle') togglePlay();
  else if (cmd === 'next') step(1);
  else if (cmd === 'prev') step(-1);
  else if (cmd === 'stop') closePanel();
  else if (cmd === 'sleep'){ if (R.playing) togglePlay(); R.timer = 0; $('ttsTimer').textContent = '끄기 예약'; api.toast('예약한 시간이 돼서 읽기를 멈췄어요.'); }
};

// ---- "listen with the screen dark" (OLED black + lowest brightness; the phone may also be locked)
function listen(on){
  $('listen').hidden = !on;
  native.call('dim', on ? 'true' : 'false');
}
$('ttsListen').onclick = () => { listen(true); if (!R.playing) togglePlay(); };
$('listenPlay').onclick = e => { e.stopPropagation(); togglePlay(); };
$('listenNext').onclick = e => { e.stopPropagation(); step(1); };
$('listenExit').onclick = e => { e.stopPropagation(); listen(false); };

// ---- sleep timer (runs natively so it fires with the screen off)
const TIMERS = [0, 15, 30, 60];
R.timer = 0;
function setTimer(m, quiet){
  R.timer = m; native.call('sleepTimer', String(m));
  $('ttsTimer').textContent = m ? m + '분 뒤 끄기' : '끄기 예약';
  $('ttsTimer').classList.toggle('on', !!m);
  if (!quiet) api.toast(m ? m + '분 뒤에 읽기를 멈춰요.' : '끄기 예약을 취소했어요.');
}
$('ttsTimer').onclick = () => setTimer(TIMERS[(TIMERS.indexOf(R.timer) + 1) % TIMERS.length]);

// back button: leave listen mode first, then close the reader
window.viewerReaderBack = () => {
  if (!$('listen').hidden){ listen(false); return true; }
  if (R.open){ closePanel(); return true; }
  return false;
};
window.__reader = R; // for tests
})();
