/* Smart Document Viewer – offline rendering engine.
 * Loaded inside the app's WebView from https://appassets.androidplatform.net/assets/viewer/index.html
 * Query: ?src=<same-origin url of the document>&ext=<pdf|pptx|docx|xlsx|xls|csv|doc|ppt|txt>
 */
(() => {
'use strict';
const $ = id => document.getElementById(id);
const stage = $('stage'), content = $('content');
const Q = new URLSearchParams(location.search);
const EXT = (Q.get('ext') || '').toLowerCase().replace(/^\./, '');
const SRC = Q.get('src') || '';

// ---------- native bridge (absent in a desktop browser) ----------
const native = {
  call(fn, ...a){ try{ if (window.Android && window.Android[fn]) window.Android[fn](...a.map(String)); }catch(e){} },
  status(s){ this.call('status', s); },
  loaded(kind, pages){ this.call('loaded', kind, pages); },
  error(s){ this.call('error', s); },
  immersive(on){ this.call('immersive', on ? 'true' : 'false'); },
  pref(k, v){ this.call('setPref', k, v); },
};

const S = { kind:null, pages:0, current:1, zoom:1, fit:1, min:.25, max:6,
  apply:null, pageEls:()=>[], show:null, token:0 };

// ---------- helpers ----------
function loadScript(src){
  return new Promise((ok, bad) => {
    const s = document.createElement('script'); s.src = src;
    s.onload = ok; s.onerror = () => bad(new Error('엔진을 불러오지 못했어요: ' + src)); document.head.appendChild(s);
  });
}
function esc(s){ return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c])); }
function viewW(){ return stage.clientWidth; }
function setLoading(t){ $('loadingText').textContent = t; }
function done(){ $('loading').hidden = true; }
function fail(err){
  console.error(err);
  const msg = (err && err.message) ? err.message : String(err);
  $('loading').hidden = true; $('error').hidden = false; $('errorText').textContent = msg;
  native.error(msg);
}
function notice(t){ const n = $('notice'); n.textContent = t; n.hidden = !t; content.style.paddingTop = t ? '44px' : ''; }
const yieldUI = () => new Promise(r => setTimeout(r, 0));

function relayout(){ window.dispatchEvent(new Event('viewer:relayout')); }

// ---------- page tracking (scroll based: the page crossing 30% of the screen is "current") ----------
let tops = [];
function trackPages(){
  const els = S.pageEls(); tops = [];
  els.forEach((el, i) => { el.dataset.n = i + 1; });
  measure(); onScroll();
}
function measure(){
  const base = content.getBoundingClientRect().top - stage.scrollTop;
  tops = Array.from(S.pageEls(), el => el.getBoundingClientRect().top - base);
}
function onScroll(){
  if (!tops.length) return;
  let n;
  if (stage.scrollTop < 4) n = 1;
  else if (stage.scrollTop + stage.clientHeight >= stage.scrollHeight - 4) n = tops.length;
  if (n){ if (S.current !== n){ S.current = n; updateBar(); } return; }
  const y = stage.scrollTop + stage.clientHeight * 0.3; let lo = 0, hi = tops.length - 1;
  while (lo < hi){ const m = (lo + hi + 1) >> 1; if (tops[m] <= y) lo = m; else hi = m - 1; }
  if (S.current !== lo + 1){ S.current = lo + 1; updateBar(); }
}
stage.addEventListener('scroll', onScroll, { passive: true });
function goTo(n){
  n = Math.max(1, Math.min(S.pages, n)); const el = S.pageEls()[n - 1]; if (!el) return;
  S.current = n; updateBar();
  const top = el.getBoundingClientRect().top - stage.getBoundingClientRect().top + stage.scrollTop - 8;
  stage.scrollTo({ top, behavior: 'smooth' });
}
function updateBar(){
  $('pageNow').textContent = S.current; $('pageCount').textContent = S.pages;
  $('prev').disabled = S.current <= 1; $('next').disabled = S.current >= S.pages;
  $('zoomLabel').textContent = Math.round(S.zoom / S.fit * 100) + '%';
}
function showBar(opts = {}){
  $('bar').hidden = false;
  const paged = S.pages > 1;
  ['prev','next','pageBtn','pageSep'].forEach(id => $(id).hidden = !paged);
  $('present').hidden = !opts.slideshow;
  updateBar();
}

// ---------- zoom (buttons, pinch, double-tap) ----------
async function setZoom(z, fx, fy){
  z = Math.max(S.fit * S.min, Math.min(S.fit * S.max, z));
  if (!S.apply || Math.abs(z - S.zoom) < 1e-3) return;
  if (fx == null){ fx = stage.clientWidth / 2; fy = stage.clientHeight / 2; }
  // keep the point under the fingers in place
  const cx = (stage.scrollLeft + fx) / S.zoom, cy = (stage.scrollTop + fy) / S.zoom;
  const old = S.zoom; S.zoom = z;
  await S.apply(z, old);
  measure();
  relayout();
  stage.scrollLeft = cx * z - fx; stage.scrollTop = cy * z - fy;
  updateBar();
}
function fitZoom(){ setZoom(S.fit, 0, 0); stage.scrollLeft = 0; }

(function pinch(){
  let start = null, lastTap = 0;
  const dist = t => Math.hypot(t[0].clientX - t[1].clientX, t[0].clientY - t[1].clientY);
  stage.addEventListener('touchstart', e => {
    if (e.touches.length === 2 && S.apply){
      const r = stage.getBoundingClientRect();
      const fx = (e.touches[0].clientX + e.touches[1].clientX) / 2 - r.left;
      const fy = (e.touches[0].clientY + e.touches[1].clientY) / 2 - r.top;
      start = { d: dist(e.touches), fx, fy, ox: stage.scrollLeft + fx, oy: stage.scrollTop + fy, f: 1 };
      content.style.transformOrigin = start.ox + 'px ' + start.oy + 'px';
      e.preventDefault();
    } else if (e.touches.length === 1){
      const now = Date.now();
      if (now - lastTap < 300 && S.apply){
        const r = stage.getBoundingClientRect(), t = e.touches[0];
        e.preventDefault();
        if (S.zoom > S.fit * 1.05) fitZoom(); else setZoom(S.fit * 2, t.clientX - r.left, t.clientY - r.top);
        lastTap = 0;
      } else lastTap = now;
    }
  }, { passive: false });
  stage.addEventListener('touchmove', e => {
    if (!start || e.touches.length !== 2) return;
    e.preventDefault();
    let f = dist(e.touches) / start.d;
    const z = Math.max(S.fit * S.min, Math.min(S.fit * S.max, S.zoom * f)); f = z / S.zoom;
    start.f = f; content.style.transform = 'scale(' + f + ')';
  }, { passive: false });
  const end = e => {
    if (!start || e.touches.length >= 2) return;
    const s = start; start = null;
    content.style.transform = ''; content.style.transformOrigin = '';
    if (Math.abs(s.f - 1) > .02) setZoom(S.zoom * s.f, s.fx, s.fy);
  };
  stage.addEventListener('touchend', end); stage.addEventListener('touchcancel', end);
})();

// ================= PDF =================
// ---- shared paged-canvas view (PDF and HWP): lazy drawing, sharp zoom, memory cap
// sizes: [[w,h]] in CSS px at zoom 1; render(n, scale) -> canvas sized for that scale
function pagedCanvas(sizes, render){
  const maxW = Math.max(...sizes.map(s => s[0]));
  S.fit = S.zoom = (viewW() - 16) / maxW;
  const dpr = Math.min(window.devicePixelRatio || 1, 3);
  let gen = 0, renderObs;
  S.pageEls = () => content.querySelectorAll('.page');
  async function draw(div, g){
    const n = +div.dataset.n, [w, h] = sizes[n - 1];
    // cap the bitmap at ~16 MP so huge zooms don't exhaust memory
    const scale = Math.min(S.zoom * dpr, Math.sqrt(16e6 / (w * h)));
    let c;
    try { c = await render(n, scale); } catch (e) { console.error(e); return; }
    if (g !== gen || !div.isConnected || !c) return;
    div.querySelector('canvas')?.remove(); div.prepend(c); div.dataset.z = S.zoom;
  }
  function layout(){
    gen++;
    const g = gen;
    renderObs && renderObs.disconnect();
    renderObs = new IntersectionObserver(es => {
      for (const e of es){
        const d = e.target;
        if (e.isIntersecting){ if (d.dataset.z != S.zoom) draw(d, g); }
        else if (S.pages > 20){ d.querySelector('canvas')?.remove(); delete d.dataset.z; } // free memory far away
      }
    }, { root: stage, rootMargin: '1200px 0px' });
    let els = S.pageEls();
    if (!els.length){
      const frag = document.createDocumentFragment();
      sizes.forEach(() => { const d = document.createElement('div'); d.className = 'page'; frag.appendChild(d); });
      content.appendChild(frag); els = S.pageEls(); trackPages();
    }
    els.forEach((d, i) => { d.style.width = sizes[i][0] * S.zoom + 'px'; d.style.height = sizes[i][1] * S.zoom + 'px'; renderObs.observe(d); });
    measure(); onScroll();
  }
  S.apply = async () => { layout(); };
  S.show = async (n, W, H, box) => {
    const [w, h] = sizes[n - 1], s = Math.min(W / w, H / h);
    const c = await render(n, s * dpr);
    c.style.width = w * s + 'px'; c.style.height = h * s + 'px';
    box.replaceChildren(c);
  };
  layout();
}

// Text with positions, shared by read-aloud and comments.
// S.textItems(page) -> [{ str, x0, y0, x1, y1 (fractions of the page), cx?: [char centre x], sep: '' | ' ' | '\n' }]

// ================= PDF =================
async function openPdf(buf){
  await loadScript('lib/pdfjs/pdf.min.js');
  pdfjsLib.GlobalWorkerOptions.workerSrc = 'lib/pdfjs/pdf.worker.min.js';
  setLoading('PDF 여는 중…');
  const pdf = await pdfjsLib.getDocument({ data: new Uint8Array(buf), cMapUrl: 'lib/pdfjs/cmaps/', cMapPacked: true,
    standardFontDataUrl: 'lib/pdfjs/standard_fonts/', isEvalSupported: false }).promise;
  S.kind = 'pdf'; S.pages = pdf.numPages; S.pdf = pdf;
  const sizes = [];
  for (let i = 1; i <= pdf.numPages; i++){
    const p = await pdf.getPage(i); const v = p.getViewport({ scale: 1 }); sizes.push([v.width, v.height]);
    if (i % 50 === 0){ setLoading('페이지 준비 중… ' + i + ' / ' + pdf.numPages); await yieldUI(); }
  }
  S.textItems = async n => {
    const page = await pdf.getPage(n), vp = page.getViewport({ scale: 1 }), tc = await page.getTextContent();
    const out = []; let prev = null;
    for (const it of tc.items){
      if (!('str' in it) || !it.str) continue;
      const t = pdfjsLib.Util.transform(vp.transform, it.transform), h = Math.hypot(t[2], t[3]) || 10;
      let sep = '';
      if (prev && Math.abs(t[5] - prev.base) > prev.h * 1.8) sep = '\n';      // paragraph gap
      else if (prev && prev.eol) sep = ' ';
      out.push({ str: it.str, sep, x0: t[4] / vp.width, x1: (t[4] + Math.max(it.width, 2)) / vp.width,
        y0: (t[5] - h * 0.85) / vp.height, y1: (t[5] + h * 0.3) / vp.height });
      prev = { base: t[5], h, eol: it.hasEOL };
    }
    return out;
  };
  pagedCanvas(sizes, async (n, scale) => {
    const page = await pdf.getPage(n), vp = page.getViewport({ scale });
    const c = document.createElement('canvas'); c.width = Math.floor(vp.width); c.height = Math.floor(vp.height);
    await page.render({ canvasContext: c.getContext('2d', { alpha: false }), viewport: vp }).promise.catch(() => {});
    return c;
  });
  return { slideshow: true };
}

// ================= HWP / HWPX (rhwp, Rust + WebAssembly) =================
async function openHwp(buf){
  setLoading('한글 엔진 준비 중… (처음 몇 초 걸려요)');
  // the engine measures text through the browser's fonts
  let mctx = null, mfont = '';
  globalThis.measureTextWidth = (font, text) => {
    if (!mctx) mctx = document.createElement('canvas').getContext('2d');
    if (font !== mfont){ mctx.font = font; mfont = font; }
    return mctx.measureText(text).width;
  };
  const m = await import('./lib/rhwp/rhwp.js');
  await m.default({ module_or_path: new URL('lib/rhwp/rhwp_bg.wasm', location.href) });
  setLoading('한글 문서 여는 중…'); await yieldUI();
  let doc;
  try { doc = new m.HwpDocument(new Uint8Array(buf)); }
  catch (e){
    const msg = String(e && e.message || e);
    throw new Error(/password|암호|encrypt/i.test(msg) ? '암호가 걸린 한글 문서는 열 수 없어요.' : '한글 문서를 읽지 못했어요. (' + msg.slice(0, 120) + ')');
  }
  S.kind = 'hwp'; S.hwp = doc; S.pages = doc.pageCount();
  if (!S.pages) throw new Error('빈 한글 문서예요.');
  const sizes = [];
  for (let i = 0; i < S.pages; i++){
    let w = 793.7, h = 1122.5;
    try { const info = JSON.parse(doc.getPageInfo(i)); w = info.width || w; h = info.height || h; } catch (e) {}
    sizes.push([w, h]);
  }
  S.textItems = async n => {
    const [W, H] = sizes[n - 1]; let runs = [];
    try { runs = JSON.parse(doc.getPageTextLayout(n - 1)).runs || []; } catch (e) {}
    const out = []; let prev = null;
    for (const r of runs){
      if (!r.text) continue;
      let sep = '';
      if (prev && (r.paraIdx !== prev.paraIdx || r.secIdx !== prev.secIdx)) sep = '\n';
      else if (prev && Math.abs(r.y - prev.y) > prev.h * 0.5) sep = ' ';                    // wrapped line
      else if (prev && (r.x < prev.x || r.x - (prev.x + prev.w) > prev.h * 0.6)) sep = ' ';  // next table cell / tab
      const cx = Array.isArray(r.charX) && r.charX.length === [...r.text].length + 1
        ? r.charX.slice(0, -1).map((x, i) => (r.x + (x + r.charX[i + 1]) / 2) / W) : null;
      out.push({ str: r.text, sep, x0: r.x / W, x1: (r.x + r.w) / W, y0: r.y / H, y1: (r.y + r.h) / H, cx });
      prev = r;
    }
    return out;
  };
  pagedCanvas(sizes, async (n, scale) => {
    const c = document.createElement('canvas');
    doc.renderPageToCanvas(n - 1, c, scale);
    await yieldUI();
    return c;
  });
  return { slideshow: true };
}

// ================= PPTX =================
async function openPptx(buf){
  await loadScript('lib/pptx-preview.umd.js');
  setLoading('슬라이드 그리는 중…');
  S.kind = 'pptx';
  let ratio = 9 / 16, viewer = null;
  const base = () => viewW() - 16;
  async function render(width){
    viewer && (()=>{ try{ viewer.destroy(); }catch(e){} })();
    content.innerHTML = '<div id="pptxHost"></div>';
    viewer = pptxPreview.init($('pptxHost'), { width: Math.round(width), height: Math.round(width * ratio), mode: 'list' });
    await viewer.preview(buf.slice(0));
    const p = viewer.pptx || {}; const w = p.width || p.slideWidth, h = p.height || p.slideHeight;
    if (w && h && Math.abs(h / w - ratio) > .005){ ratio = h / w; return render(width); }
  }
  S.fit = S.zoom = 1;
  S.pageEls = () => content.querySelectorAll('.pptx-preview-slide-wrapper');
  await render(base());
  S.pages = S.pageEls().length; trackPages();
  S.apply = async z => { await render(base() * z); trackPages(); };
  S.show = async (n, W, H, box) => {
    const src = S.pageEls()[n - 1]; if (!src) return;
    const r = src.getBoundingClientRect(), s = Math.min(W / r.width, H / r.height) / 1;
    const clone = src.cloneNode(true);
    Object.assign(clone.style, { margin: '0', boxShadow: 'none', transform: 'scale(' + s + ')', transformOrigin: '0 0' });
    const wrap = document.createElement('div');
    Object.assign(wrap.style, { width: r.width * s + 'px', height: r.height * s + 'px', overflow: 'hidden' });
    wrap.appendChild(clone); box.replaceChildren(wrap);
  };
  return { slideshow: true };
}

// ================= DOCX =================
async function openDocx(buf){
  await loadScript('lib/docx-preview.min.js');
  setLoading('문서 그리는 중…');
  S.kind = 'docx';
  content.innerHTML = '<div id="docHost"></div>';
  await docx.renderAsync(buf, $('docHost'), null, { inWrapper: true, ignoreWidth: false, ignoreHeight: false,
    breakPages: true, renderHeaders: true, renderFooters: true, renderFootnotes: true, renderEndnotes: true,
    useBase64URL: true, experimental: true });
  S.pageEls = () => content.querySelectorAll('section.docx');
  const first = S.pageEls()[0];
  const pageW = first ? first.offsetWidth : viewW();
  S.fit = S.zoom = Math.min(1.5, (viewW() - 16) / pageW);
  S.apply = async z => { $('docHost').style.zoom = z; };
  await S.apply(S.zoom);
  S.pages = S.pageEls().length || 1; trackPages();
  return {};
}

// ================= Spreadsheets (xlsx, xls, csv, ods) =================
const MAX_ROWS = 3000, MAX_COLS = 200;
async function openSheet(buf){
  await loadScript('lib/xlsx.full.min.js');
  setLoading('표 읽는 중…'); await yieldUI();
  const wb = XLSX.read(new Uint8Array(buf), { type: 'array', cellDates: true, cellNF: true, dense: false });
  S.kind = 'sheet';
  const tabs = $('sheetTabs'); tabs.innerHTML = '';
  let host;
  function colName(c){ return XLSX.utils.encode_col(c); }
  function renderSheet(name){
    const ws = wb.Sheets[name]; content.innerHTML = '';
    host = document.createElement('div'); host.className = 'sheet'; content.appendChild(host);
    if (!ws || !ws['!ref']){ host.innerHTML = '<div class="textcard">빈 시트예요.</div>'; return; }
    const r = XLSX.utils.decode_range(ws['!ref']);
    const r1 = Math.min(r.e.r, r.s.r + MAX_ROWS - 1), c1 = Math.min(r.e.c, r.s.c + MAX_COLS - 1);
    const merges = ws['!merges'] || [], skip = new Set(), span = {};
    for (const m of merges){
      span[m.s.r + ',' + m.s.c] = [m.e.r - m.s.r + 1, m.e.c - m.s.c + 1];
      for (let y = m.s.r; y <= m.e.r; y++) for (let x = m.s.c; x <= m.e.c; x++) if (y !== m.s.r || x !== m.s.c) skip.add(y + ',' + x);
    }
    const out = ['<table><thead><tr><th class="hdr"></th>'];
    for (let c = r.s.c; c <= c1; c++) out.push('<th class="hdr">' + colName(c) + '</th>');
    out.push('</tr></thead><tbody>');
    for (let y = r.s.r; y <= r1; y++){
      out.push('<tr><td class="hdr rh">' + (y + 1) + '</td>');
      for (let c = r.s.c; c <= c1; c++){
        const k = y + ',' + c; if (skip.has(k)) continue;
        const cell = ws[XLSX.utils.encode_cell({ r: y, c })];
        const sp = span[k] ? ' rowspan="' + span[k][0] + '" colspan="' + span[k][1] + '"' : '';
        const txt = cell ? (cell.w != null ? cell.w : (cell.v != null ? String(cell.v) : '')) : '';
        out.push('<td' + sp + (cell && cell.t === 'n' ? ' class="num"' : '') + '>' + esc(txt) + '</td>');
      }
      out.push('</tr>');
    }
    out.push('</tbody></table>');
    host.innerHTML = out.join('');
    host.style.zoom = S.zoom;
    const cut = [];
    if (r.e.r > r1) cut.push((r1 - r.s.r + 1).toLocaleString() + '행');
    if (r.e.c > c1) cut.push(MAX_COLS + '열');
    notice(cut.length ? '내용이 많아 처음 ' + cut.join(', ') + '까지만 보여드려요.' : '');
    stage.scrollTo(0, 0);
    relayout();
  }
  S.fit = S.zoom = 1; S.max = 4; S.min = .3;
  S.apply = async z => { if (host) host.style.zoom = z; };
  if (wb.SheetNames.length > 1){
    wb.SheetNames.forEach((n, i) => {
      const b = document.createElement('button'); b.textContent = n;
      b.onclick = () => { tabs.querySelectorAll('button').forEach(x => x.classList.remove('on')); b.classList.add('on'); renderSheet(n); };
      if (i === 0) b.classList.add('on'); tabs.appendChild(b);
    });
    tabs.hidden = false; content.style.paddingBottom = '150px';
  }
  renderSheet(wb.SheetNames[0]);
  S.pages = 1; S.pageEls = () => [];
  return {};
}

// ================= Legacy binary Office (DOC / PPT): text extraction =================
async function cfbOpen(buf){
  await loadScript('lib/xlsx.full.min.js'); // contains the CFB (OLE2) reader
  return XLSX.CFB.read(new Uint8Array(buf), { type: 'array' });
}
function cfbStream(cfb, name){
  const e = XLSX.CFB.find(cfb, name) || XLSX.CFB.find(cfb, '/' + name);
  if (!e || !e.content) return null;
  const c = e.content; return c instanceof Uint8Array ? c : new Uint8Array(c);
}
const u16 = (b, o) => b[o] | (b[o + 1] << 8);
const u32 = (b, o) => (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0;
const CP1252 = new TextDecoder('windows-1252'), UTF16 = new TextDecoder('utf-16le');

function docText(cfb){
  const wd = cfbStream(cfb, 'WordDocument'); if (!wd) throw new Error('Word 문서 구조를 찾지 못했어요.');
  if (u16(wd, 0) !== 0xA5EC) throw new Error('지원하지 않는 Word 형식이에요 (Word 97 이전 버전).');
  const flags = u16(wd, 0x0A);
  if (flags & 0x0100) throw new Error('암호가 걸린 문서는 열 수 없어요.');
  const table = cfbStream(cfb, (flags & 0x0200) ? '1Table' : '0Table'); if (!table) throw new Error('Word 표 구조를 찾지 못했어요.');
  let p = 32; const csw = u16(wd, p); p += 2 + csw * 2; const cslw = u16(wd, p); p += 2 + cslw * 4; p += 2;
  const fcClx = u32(wd, p + 33 * 8), lcbClx = u32(wd, p + 33 * 8 + 4);
  let i = fcClx; const end = fcClx + lcbClx;
  while (i < end && table[i] === 0x01) i += 3 + u16(table, i + 1);
  if (table[i] !== 0x02) throw new Error('본문 위치를 찾지 못했어요.');
  const lcb = u32(table, i + 1), base = i + 5, n = (lcb - 4) / 12;
  let text = '';
  for (let k = 0; k < n; k++){
    const cp0 = u32(table, base + k * 4), cp1 = u32(table, base + (k + 1) * 4), len = cp1 - cp0;
    const pcd = base + (n + 1) * 4 + k * 8; let fc = u32(table, pcd + 2);
    const compressed = (fc & 0x40000000) !== 0; fc &= 0x3FFFFFFF;
    text += compressed ? CP1252.decode(wd.subarray(fc / 2, fc / 2 + len)) : UTF16.decode(wd.subarray(fc, fc + len * 2));
  }
  text = text.replace(/\x07\r?\x07/g, '\r');
  // drop field codes (keep their results), map control characters
  let out = '', depth = [];
  for (const ch of text){
    const c = ch.charCodeAt(0);
    if (c === 0x13){ depth.push('code'); continue; }
    if (c === 0x14){ if (depth.length) depth[depth.length - 1] = 'result'; continue; }
    if (c === 0x15){ depth.pop(); continue; }
    if (depth.length && depth[depth.length - 1] === 'code') continue;
    if (c === 0x0D || c === 0x0B) out += '\n';
    else if (c === 0x07) out += '\t';
    else if (c === 0x0C) out += '\n\f\n';
    else if (c === 0x01 || c === 0x08 || c < 0x09) continue;
    else out += ch;
  }
  return out.split('\n\f\n').map(s => s.replace(/\t\n/g, '\n').trim()).filter(Boolean);
}

function pptText(cfb){
  const s = cfbStream(cfb, 'PowerPoint Document'); if (!s) throw new Error('PowerPoint 구조를 찾지 못했어요.');
  const listSlides = [], drawn = [];
  // walk the record tree
  function walk(from, to, ctx){
    let i = from;
    while (i + 8 <= to){
      const ver = u16(s, i) & 0xF, inst = u16(s, i) >> 4, type = u16(s, i + 2), len = u32(s, i + 4);
      const body = i + 8, stop = Math.min(to, body + len);
      if (ver === 0xF){
        if (type === 0x0FF0){ walk(body, stop, { list: inst }); }               // SlideListWithText
        else if (type === 0x03EE){ drawn.push([]); walk(body, stop, { slide: drawn[drawn.length - 1] }); } // Slide
        else if (type === 0x03F8 || type === 0x03F0 || type === 0x0FC9) {}      // master, notes, handout: skip
        else walk(body, stop, ctx);
      } else {
        if (ctx.list === 0 && type === 0x03F3) listSlides.push([]);
        let t = null;
        if (type === 0x0FA0) t = UTF16.decode(s.subarray(body, stop));
        else if (type === 0x0FA8) t = CP1252.decode(s.subarray(body, stop));
        if (t != null && t.trim()){
          t = t.replace(/\r/g, '\n').replace(/\x0B/g, '\n');
          if (ctx.list === 0 && listSlides.length) listSlides[listSlides.length - 1].push(t);
          else if (ctx.slide) ctx.slide.push(t);
        }
      }
      i = body + len;
    }
  }
  walk(0, s.length, {});
  const pick = listSlides.some(x => x.length) ? listSlides : drawn;
  return pick.map(x => x.join('\n\n')).filter((x, i, a) => x.trim() || a.length < 2);
}

async function openLegacy(buf, ext){
  setLoading('예전 형식 문서 읽는 중…');
  const cfb = await cfbOpen(buf);
  const parts = ext === 'doc' ? docText(cfb) : pptText(cfb);
  if (!parts.length || !parts.join('').trim()) throw new Error('문서에서 글자를 찾지 못했어요.');
  const label = ext === 'ppt' ? '슬라이드' : '페이지';
  renderTextCards(parts.map((t, i) => (parts.length > 1 ? '<h3>' + label + ' ' + (i + 1) + '</h3>' : '') + esc(t)));
  notice('예전 ' + (ext === 'ppt' ? 'PPT' : 'DOC') + ' 형식이라 글자만 보여드려요. 원본 모양은 ' + (ext === 'ppt' ? 'PPTX' : 'DOCX') + '로 저장한 파일에서 볼 수 있어요.');
  S.kind = ext;
  return {};
}

// ================= Plain text =================
async function openText(buf){
  const b = new Uint8Array(buf); let t;
  try { t = new TextDecoder('utf-8', { fatal: true }).decode(b); }
  catch(e){ t = new TextDecoder('euc-kr').decode(b); }
  if (t.length > 4e6){ t = t.slice(0, 4e6); notice('파일이 커서 앞부분만 보여드려요.'); }
  renderTextCards([esc(t.replace(/^﻿/, ''))]);
  S.kind = 'txt'; return {};
}
function renderTextCards(htmlParts){
  content.className = 'flow';
  content.innerHTML = '<div class="textdoc" id="textHost">' + htmlParts.map(h => '<div class="textcard">' + h + '</div>').join('') + '</div>';
  S.fit = S.zoom = 1; S.max = 3; S.min = .6;
  S.pageEls = () => content.querySelectorAll('.textcard');
  S.pages = S.pageEls().length; trackPages();
  S.apply = async z => { $('textHost').style.zoom = z; };
}

// ================= slideshow =================
let showIdx = 1;
async function startShow(){
  if (!S.show) return;
  showIdx = S.current; $('show').hidden = false; native.immersive(true);
  setTimeout(renderShow, 250);
}
function endShow(){ $('show').hidden = true; $('showStage').innerHTML = ''; native.immersive(false); setTimeout(() => goTo(showIdx), 250); }
async function renderShow(){
  if ($('show').hidden) return;
  await S.show(showIdx, window.innerWidth, window.innerHeight, $('showStage'));
  $('showCount').textContent = showIdx + ' / ' + S.pages;
}
function showStep(d){ const n = showIdx + d; if (n < 1 || n > S.pages) return; showIdx = n; renderShow(); }
(function showGestures(){
  const el = $('show'); let x0 = null, y0 = null;
  el.addEventListener('touchstart', e => { x0 = e.touches[0].clientX; y0 = e.touches[0].clientY; }, { passive: true });
  el.addEventListener('touchend', e => {
    if (x0 == null) return; const t = e.changedTouches[0], dx = t.clientX - x0, dy = t.clientY - y0; x0 = null;
    if (e.target.id === 'showClose') return;
    if (Math.abs(dx) > 40 && Math.abs(dx) > Math.abs(dy)) showStep(dx < 0 ? 1 : -1);
    else if (Math.abs(dx) < 10 && Math.abs(dy) < 10) showStep(t.clientX > window.innerWidth / 2 ? 1 : -1);
  });
  el.addEventListener('click', e => { if (e.target.id !== 'showClose' && !('ontouchstart' in window)) showStep(e.clientX > window.innerWidth / 2 ? 1 : -1); });
  $('showClose').addEventListener('click', e => { e.stopPropagation(); endShow(); });
})();
// called by the native back button: close the innermost layer first
window.viewerBack = () => {
  if (!$('show').hidden){ endShow(); return true; }
  if (!$('sheet').hidden || !$('picker').hidden){ $('sheet').hidden = true; $('picker').hidden = true; $('more').classList.remove('on'); return true; }
  if (window.viewerNotesBack && window.viewerNotesBack()) return true;
  if (window.viewerReaderBack && window.viewerReaderBack()) return true;
  return false;
};

// ---------- controls ----------
$('prev').onclick = () => goTo(S.current - 1);
$('next').onclick = () => goTo(S.current + 1);
$('zoomIn').onclick = () => setZoom(S.zoom * 1.25);
$('zoomOut').onclick = () => setZoom(S.zoom / 1.25);
$('zoomLabel').onclick = fitZoom;
$('present').onclick = startShow;
$('more').onclick = () => { $('sheet').hidden = !$('sheet').hidden; $('picker').hidden = true; $('more').classList.toggle('on', !$('sheet').hidden); };
$('docDark').checked = document.documentElement.classList.contains('docdark');
$('docDark').onchange = e => { document.documentElement.classList.toggle('docdark', e.target.checked); native.pref('docDark', e.target.checked ? '1' : '0'); };
function closeSheets(){ $('sheet').hidden = true; $('picker').hidden = true; $('more').classList.remove('on'); }
$('pageBtn').onclick = () => {
  const pk = $('picker'), r = $('pickRange');
  if (!pk.hidden){ pk.hidden = true; return; }
  $('sheet').hidden = true; $('more').classList.remove('on');
  r.max = S.pages; r.value = S.current; $('pickLabel').textContent = S.current + ' / ' + S.pages; pk.hidden = false;
};
$('pickRange').oninput = e => { $('pickLabel').textContent = e.target.value + ' / ' + S.pages; };
$('pickRange').onchange = e => { goTo(+e.target.value); };
stage.addEventListener('touchstart', closeSheets, { passive: true });
stage.addEventListener('mousedown', closeSheets);
document.addEventListener('keydown', e => {
  if (!$('show').hidden){
    if (['ArrowRight','PageDown',' '].includes(e.key)) showStep(1);
    else if (['ArrowLeft','PageUp'].includes(e.key)) showStep(-1);
    else if (e.key === 'Escape') endShow();
    return;
  }
  if (e.key === 'ArrowRight' || e.key === 'PageDown') goTo(S.current + 1);
  if (e.key === 'ArrowLeft' || e.key === 'PageUp') goTo(S.current - 1);
});
let rt; window.addEventListener('resize', () => { clearTimeout(rt); rt = setTimeout(() => {
  if (!$('show').hidden) return renderShow();
  if (S.kind === 'pdf' || S.kind === 'hwp' || S.kind === 'pptx'){ const r = S.zoom / S.fit; reFit().then(() => setZoom(S.fit * r)); }
}, 300); });
async function reFit(){
  if (S.kind === 'pdf' || S.kind === 'hwp'){ const w = Math.max(...Array.from(S.pageEls(), el => parseFloat(el.style.width))) / S.zoom || 1; S.fit = (viewW() - 16) / w; }
}

// ---------- main ----------
async function main(){
  if (!SRC) throw new Error('열 문서가 지정되지 않았어요.');
  setLoading('파일 읽는 중…');
  const res = await fetch(SRC);
  if (!res.ok) throw new Error('파일을 읽지 못했어요 (' + res.status + ')');
  const buf = await res.arrayBuffer();
  if (!buf.byteLength) throw new Error('빈 파일이에요.');
  const head = new Uint8Array(buf.slice(0, 8));
  const isZip = head[0] === 0x50 && head[1] === 0x4B;
  const isOle = head[0] === 0xD0 && head[1] === 0xCF && head[2] === 0x11 && head[3] === 0xE0;
  const isPdf = String.fromCharCode(...head.slice(0, 5)) === '%PDF-';
  let ext = EXT;
  // trust the bytes over the file name
  if (isPdf) ext = 'pdf';
  else if (isOle && ['docx','pptx','xlsx'].includes(ext)) ext = ext.slice(0, -1);
  else if (isZip && ['doc','ppt','xls'].includes(ext)) ext += 'x';
  if (isOle && (ext === 'docx' || ext === 'pptx')) throw new Error('암호가 걸린 문서는 열 수 없어요.');
  if (['docx','pptx','xlsx','xlsm','ods'].includes(ext) && !isZip && !isOle) throw new Error('파일이 손상됐거나 ' + ext.toUpperCase() + ' 파일이 아니에요.');
  if (['doc','ppt'].includes(ext) && !isOle) throw new Error('파일이 손상됐거나 ' + ext.toUpperCase() + ' 파일이 아니에요.');

  let opts;
  if (ext === 'pdf') opts = await openPdf(buf);
  else if (ext === 'pptx') opts = await openPptx(buf);
  else if (ext === 'docx') opts = await openDocx(buf);
  else if (['xlsx','xlsm','xls','csv','ods'].includes(ext)) opts = await openSheet(buf);
  else if (ext === 'doc' || ext === 'ppt') opts = await openLegacy(buf, ext);
  else if (ext === 'hwp' || ext === 'hwpx') opts = await openHwp(buf);
  else if (ext === 'txt') opts = await openText(buf);
  else throw new Error('지원하지 않는 파일 형식이에요: ' + (ext || '알 수 없음'));
  done(); showBar(opts || {});
  native.loaded(S.kind, S.pages);
  window.dispatchEvent(new Event('viewer:ready'));
}
main().catch(fail);
window.__viewer = S; // for tests
window.viewerApi = { S, stage, content, goTo, native, esc, toast: msg => { const t = $('toast'); t.textContent = msg; t.hidden = !msg; clearTimeout(t._h); if (msg) t._h = setTimeout(() => t.hidden = true, 3500); } };
})();
