/* Review comments for the Smart Document Viewer.
 * Draw a box on a page → write, dictate or record a comment → numbered marker on the page.
 * Comments are stored per document (by content fingerprint) by the native app and can be
 * exported as one .txt that people can read, AI tools can understand (page + position +
 * quoted original text), and this app can import again (data block at the end).
 */
(() => {
'use strict';
const api = window.viewerApi; if (!api) return;
const { S, stage, content, goTo, native, esc } = api;
const $ = id => document.getElementById(id);
const A = () => window.Android || {};
const N = { list: [], draft: null, recording: false, recT: null, playing: null, mem: '[]' };

// ---------------------------------------------------------------- storage
function load(){
  let raw = '[]';
  try { raw = A().notesLoad ? A().notesLoad() : N.mem; } catch (e) {}
  try { N.list = JSON.parse(raw) || []; } catch (e) { N.list = []; }
}
function save(){
  const json = JSON.stringify(N.list);
  if (A().notesSave) A().notesSave(json); else N.mem = json;
  $('noteCount').textContent = N.list.length ? N.list.length + '개' : '';
}
function docInfo(){
  try { return JSON.parse(A().docInfo ? A().docInfo() : '{}'); } catch (e) { return {}; }
}

// ---------------------------------------------------------------- anchors (what a box is measured against)
function anchors(){
  if (S.kind === 'sheet') return Array.from(content.querySelectorAll('.sheet'));
  const p = Array.from(S.pageEls()); return p.length ? p : [content];
}
const curSheet = () => { const b = document.querySelector('#sheetTabs button.on'); return b ? b.textContent : ''; };
function unitName(){
  return { pdf: '쪽', docx: '쪽', pptx: '슬라이드', ppt: '슬라이드', sheet: '시트', doc: '쪽' }[S.kind] || '부분';
}
function where(n){
  if (S.kind === 'sheet') return (n.sheet ? '시트 「' + n.sheet + '」' : '시트');
  if (S.kind === 'pptx' || S.kind === 'ppt') return '슬라이드 ' + n.page;
  if (S.kind === 'txt') return '본문';
  return n.page + '쪽';
}
function ordered(){
  return N.list.slice().sort((a, b) => (a.sheet || '').localeCompare(b.sheet || '') || a.page - b.page || a.rect[1] - b.rect[1] || a.rect[0] - b.rect[0]);
}

// ---------------------------------------------------------------- text inside a region (quote)
async function quoteOf(anchorIdx, el, box){ // box: client rect {l,t,r,b}
  let out = '';
  if (S.kind === 'pdf'){
    const page = await S.pdf.getPage(anchorIdx + 1), vp = page.getViewport({ scale: 1 }), tc = await page.getTextContent();
    const r = el.getBoundingClientRect(), fx = v => (v - r.left) / r.width, fy = v => (v - r.top) / r.height;
    const L = fx(box.l), R = fx(box.r), T = fy(box.t), B = fy(box.b);
    for (const it of tc.items){
      if (!('str' in it) || !it.str) continue;
      const t = pdfjsLib.Util.transform(vp.transform, it.transform), h = Math.hypot(t[2], t[3]) || 10;
      const x0 = t[4] / vp.width, x1 = (t[4] + it.width) / vp.width, y0 = (t[5] - h) / vp.height, y1 = t[5] / vp.height;
      if (x1 < L || x0 > R || y1 < T || y0 > B) continue;
      // keep only the characters whose position falls inside the box
      const n = it.str.length; let s = '';
      for (let i = 0; i < n; i++){ const cx = x0 + (x1 - x0) * (i + .5) / n; if (cx >= L && cx <= R) s += it.str[i]; }
      out += s + (it.hasEOL ? ' ' : '');
    }
  } else {
    const tw = document.createTreeWalker(el, NodeFilter.SHOW_TEXT, { acceptNode: n => /\S/.test(n.data) ? 1 : 3 });
    const rg = document.createRange(); let budget = 6000;
    const hit = rc => rc.right >= box.l && rc.left <= box.r && rc.bottom >= box.t && rc.top <= box.b;
    for (let n; (n = tw.nextNode()) && budget > 0;){
      if (n.parentElement.closest('.hdr,.nmark')) continue;
      rg.selectNodeContents(n);
      if (!Array.from(rg.getClientRects()).some(hit)) continue;
      let s = '';
      for (let i = 0; i < n.data.length && budget > 0; i++, budget--){
        rg.setStart(n, i); rg.setEnd(n, i + 1);
        const rc = rg.getBoundingClientRect(), cx = (rc.left + rc.right) / 2, cy = (rc.top + rc.bottom) / 2;
        if (cx >= box.l && cx <= box.r && cy >= box.t && cy <= box.b) s += n.data[i];
      }
      if (s) out += s + ' ';
    }
  }
  out = out.replace(/\s+/g, ' ').trim();
  return out.length > 300 ? out.slice(0, 300) + '…' : out;
}

// ---------------------------------------------------------------- markers
function render(){
  content.querySelectorAll('.nmark').forEach(m => m.remove());
  const els = anchors(), cr = content.getBoundingClientRect(), sheet = curSheet();
  ordered().forEach((n, i) => {
    if (S.kind === 'sheet' && (n.sheet || '') !== sheet) return;
    const el = S.kind === 'sheet' ? els[0] : els[n.page - 1]; if (!el) return;
    const r = el.getBoundingClientRect();
    const m = document.createElement('div'); m.className = 'nmark'; m.dataset.id = n.id;
    Object.assign(m.style, { left: (r.left - cr.left + n.rect[0] * r.width) + 'px', top: (r.top - cr.top + n.rect[1] * r.height) + 'px',
      width: Math.max(n.rect[2] * r.width, 14) + 'px', height: Math.max(n.rect[3] * r.height, 14) + 'px' });
    const b = document.createElement('button'); b.className = 'nbadge'; b.textContent = i + 1;
    if (r.left - cr.left + n.rect[0] * r.width < 14) b.style.left = '2px'; // keep the badge on screen at the left edge
    if (r.top - cr.top + n.rect[1] * r.height < 14) b.style.top = '2px';
    b.setAttribute('aria-label', '의견 ' + (i + 1) + ' 보기');
    b.onclick = e => { e.stopPropagation(); edit(n.id); };
    m.appendChild(b); content.appendChild(m);
  });
}
function flash(id){
  const m = content.querySelector('.nmark[data-id="' + id + '"]'); if (!m) return;
  const sr = stage.getBoundingClientRect(), r = m.getBoundingClientRect();
  stage.scrollBy({ top: r.top - sr.top - sr.height * 0.3, left: r.left < sr.left || r.right > sr.right ? r.left - sr.left - 20 : 0 });
  m.classList.remove('flash'); void m.offsetWidth; m.classList.add('flash');
}

// ---------------------------------------------------------------- drawing a box
function drawMode(on){
  N.drawing = on;
  $('drawLayer').hidden = !on; $('drawHint').hidden = !on; $('noteBtn').classList.toggle('on', on);
  $('drawRect').hidden = true;
  if (on){ $('sheet').hidden = true; $('picker').hidden = true; }
}
(function drawing(){
  const L = $('drawLayer'), box = $('drawRect'); let st = null;
  const anchorAt = (x, y) => {
    const els = anchors();
    for (let i = 0; i < els.length; i++){ const r = els[i].getBoundingClientRect(); if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return [i, els[i], r]; }
    return null;
  };
  const down = (x, y) => {
    const a = anchorAt(x, y);
    if (!a){ api.toast('문서 위에서 그려 주세요.'); return; }
    st = { x, y, a };
    Object.assign(box.style, { left: x + 'px', top: y + 'px', width: '0px', height: '0px' }); box.hidden = false;
  };
  const move = (cx, cy) => {
    if (!st) return; const r = st.a[2];
    const x = Math.max(r.left, Math.min(r.right, cx)), y = Math.max(r.top, Math.min(r.bottom, cy));
    Object.assign(box.style, { left: Math.min(x, st.x) + 'px', top: Math.min(y, st.y) + 'px', width: Math.abs(x - st.x) + 'px', height: Math.abs(y - st.y) + 'px' });
  };
  // fingers: touch events (most reliable in Android WebView); mouse: pointer events
  L.addEventListener('touchstart', e => { e.preventDefault(); const t = e.touches[0]; down(t.clientX, t.clientY); }, { passive: false });
  L.addEventListener('touchmove', e => { e.preventDefault(); const t = e.touches[0]; move(t.clientX, t.clientY); }, { passive: false });
  L.addEventListener('touchend', e => { e.preventDefault(); up(); }, { passive: false });
  L.addEventListener('touchcancel', () => { st = null; box.hidden = true; });
  L.addEventListener('pointerdown', e => { if (e.pointerType !== 'mouse') return; L.setPointerCapture(e.pointerId); down(e.clientX, e.clientY); });
  L.addEventListener('pointermove', e => { if (e.pointerType === 'mouse') move(e.clientX, e.clientY); });
  L.addEventListener('pointerup', e => { if (e.pointerType === 'mouse') up(); });
  async function up(){
    if (!st) return; const s = st; st = null;
    const r = s.a[2];
    let l = parseFloat(box.style.left), t = parseFloat(box.style.top), w = parseFloat(box.style.width), h = parseFloat(box.style.height);
    if (w < 16 || h < 16){ // a tap: make a modest box around that spot
      w = Math.min(r.width * .4, 220); h = Math.min(r.height * .08, 60);
      l = Math.max(r.left, Math.min(r.right - w, s.x - w / 2)); t = Math.max(r.top, Math.min(r.bottom - h, s.y - h / 2));
    }
    box.hidden = true; drawMode(false);
    const rect = [(l - r.left) / r.width, (t - r.top) / r.height, w / r.width, h / r.height].map(v => Math.round(v * 10000) / 10000);
    const quote = await quoteOf(s.a[0], s.a[1], { l, t, r: l + w, b: t + h });
    const now = new Date();
    openEditor({ id: 'n' + now.getTime().toString(36) + Math.random().toString(36).slice(2, 5), page: S.kind === 'sheet' ? 1 : s.a[0] + 1,
      sheet: S.kind === 'sheet' ? curSheet() : '', rect, quote, text: '', audio: null, created: stamp(now) }, true);
  }
})();
function stamp(d){ const p = n => String(n).padStart(2, '0'); return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes()); }

// ---------------------------------------------------------------- editor
function openEditor(n, isNew){
  N.draft = JSON.parse(JSON.stringify(n)); N.draft._new = isNew; N.draft._oldAudio = n.audio ? n.audio.file : null;
  const idx = isNew ? N.list.length : ordered().findIndex(x => x.id === n.id);
  $('edTitle').textContent = (isNew ? '새 의견' : '의견 ' + (idx + 1)) + ' · ' + where(n);
  $('edQuote').textContent = n.quote ? '“' + n.quote + '”' : '(이 부분에는 글자가 없어요 — 그림·표 영역)';
  $('edText').value = n.text || '';
  $('edDelete').hidden = isNew;
  $('noteEd').hidden = false; $('tts').classList.add('under');
  audioUi();
  if (isNew) setTimeout(() => $('edText').focus(), 50);
}
function edit(id){ const n = N.list.find(x => x.id === id); if (n) openEditor(n, false); }
function closeEditor(){
  if (N.recording) A().recStop && A().recStop();
  stopPlay(); N.draft = null; $('noteEd').hidden = true; $('tts').classList.remove('under'); $('edText').blur();
}
function audioUi(){
  const d = N.draft; if (!d) return;
  $('edRec').textContent = N.recording ? '■ 녹음 끝내기' : (d.audio ? '다시 녹음' : '● 녹음');
  $('edRec').classList.toggle('rec', N.recording);
  $('edAudio').hidden = !d.audio || N.recording;
  if (d.audio) $('edPlay').textContent = (N.playing ? '■ 멈춤' : '▶ 음성 메모') + ' · ' + Math.max(1, Math.round(d.audio.ms / 1000)) + '초';
}
$('edSave').onclick = () => {
  const d = N.draft; if (!d) return;
  d.text = $('edText').value.trim();
  if (!d.text && !d.audio){ api.toast('의견을 적거나 녹음해 주세요.'); return; }
  if (N.recording){ api.toast('녹음을 먼저 끝내 주세요.'); return; }
  if (d._oldAudio && (!d.audio || d.audio.file !== d._oldAudio) && A().audioDelete) A().audioDelete(d._oldAudio);
  const clean = Object.assign({}, d); delete clean._new; delete clean._oldAudio;
  if (!d._new) clean.updated = stamp(new Date());
  const i = N.list.findIndex(x => x.id === d.id);
  if (i >= 0) N.list[i] = clean; else N.list.push(clean);
  save(); closeEditor(); render(); api.toast('의견을 저장했어요.');
};
$('edCancel').onclick = () => {
  const d = N.draft;
  if (d && d.audio && d.audio.file !== d._oldAudio && A().audioDelete) A().audioDelete(d.audio.file); // discard a new recording
  closeEditor();
};
$('edDelete').onclick = () => {
  const d = N.draft; if (!d) return;
  if ($('edDelete').dataset.armed !== '1'){ $('edDelete').dataset.armed = '1'; $('edDelete').textContent = '한 번 더 누르면 삭제'; setTimeout(() => { $('edDelete').dataset.armed = ''; $('edDelete').textContent = '삭제'; }, 3000); return; }
  $('edDelete').dataset.armed = ''; $('edDelete').textContent = '삭제';
  if (d._oldAudio && A().audioDelete) A().audioDelete(d._oldAudio);
  if (d.audio && d.audio.file !== d._oldAudio && A().audioDelete) A().audioDelete(d.audio.file);
  N.list = N.list.filter(x => x.id !== d.id); save(); closeEditor(); render(); renderList(); api.toast('의견을 지웠어요.');
};
$('edDictate').onclick = () => { if (A().dictate) A().dictate(); else api.toast('받아쓰기는 휴대폰 앱에서 쓸 수 있어요.'); };
$('edRec').onclick = () => {
  if (!A().recStart){ api.toast('녹음은 휴대폰 앱에서 쓸 수 있어요.'); return; }
  if (N.recording) A().recStop(); else { stopPlay(); A().recStart(N.draft.id + '_' + Date.now().toString(36)); }
};
$('edPlay').onclick = () => { if (N.playing) stopPlay(); else if (N.draft && N.draft.audio){ A().audioPlay(N.draft.audio.file); N.playing = true; audioUi(); } };
$('edDropAudio').onclick = () => { const d = N.draft; if (!d) return; stopPlay(); if (d.audio && d.audio.file !== d._oldAudio && A().audioDelete) A().audioDelete(d.audio.file); d.audio = null; audioUi(); };
function stopPlay(){ if (N.playing && A().audioStop) A().audioStop(); N.playing = false; audioUi(); }

// callbacks from the native app
window.viewerNotes = {
  dictation(t){ const e = $('edText'); e.value = (e.value ? e.value.trimEnd() + ' ' : '') + t; },
  recStarted(){ N.recording = true; const t0 = Date.now(); audioUi();
    N.recT = setInterval(() => { $('edRec').textContent = '■ 녹음 끝내기 · ' + Math.round((Date.now() - t0) / 1000) + '초'; }, 500); },
  recDone(file, ms){ clearInterval(N.recT); N.recording = false;
    const d = N.draft; if (d){ if (d.audio && d.audio.file !== d._oldAudio && A().audioDelete) A().audioDelete(d.audio.file); d.audio = { file, ms: +ms }; }
    audioUi(); },
  playDone(){ N.playing = false; audioUi(); },
  voiceError(msg){ clearInterval(N.recT); N.recording = false; N.playing = false; audioUi(); api.toast(msg); },
};

// ---------------------------------------------------------------- list
function renderList(){
  const o = ordered(), box = $('nlItems');
  $('nlTitle').textContent = '검토 의견 ' + o.length + '개';
  $('nlExport').disabled = !o.length;
  if (!o.length){ box.innerHTML = '<p class="nlempty">아직 의견이 없어요.<br>아래 막대의 ✎ 버튼을 누르고 문서 위에 네모를 그려 보세요.</p>'; return; }
  box.innerHTML = o.map((n, i) => '<button class="nlitem" data-id="' + esc(n.id) + '"><span class="nlnum">' + (i + 1) + '</span><span class="nlbody">' +
    '<span class="nlwhere">' + esc(where(n)) + (n.imported ? ' · 받은 의견' : '') + (n.audio ? ' · 음성' : '') + '</span>' +
    (n.quote ? '<span class="nlquote">“' + esc(n.quote) + '”</span>' : '') +
    '<span class="nltext">' + esc(n.text || '(음성 메모)') + '</span></span></button>').join('');
  box.querySelectorAll('.nlitem').forEach(b => b.onclick = () => {
    const n = N.list.find(x => x.id === b.dataset.id); if (!n) return;
    $('noteList').hidden = true;
    const after = () => { render(); flash(n.id); };
    if (S.kind === 'sheet' && n.sheet && n.sheet !== curSheet()){
      const t = Array.from(document.querySelectorAll('#sheetTabs button')).find(x => x.textContent === n.sheet);
      if (t){ t.click(); setTimeout(after, 100); return; }
    }
    if (S.pages > 1){ goTo(n.page); setTimeout(after, 450); } else after();
  });
}
$('noteListBtn').onclick = () => { $('sheet').hidden = true; $('more').classList.remove('on'); renderList(); $('noteList').hidden = false; };
$('nlClose').onclick = () => { $('noteList').hidden = true; };

// ---------------------------------------------------------------- export (people + AI tools + this app)
function exportText(){
  const info = docInfo(), o = ordered(), pct = v => Math.round(v * 100);
  const name = info.name || document.title, audio = [];
  const lines = [
    '[스마트 문서 뷰어 · 검토 의견]',
    '문서: ' + name,
    '문서 지문(SHA-256): ' + (info.hash || '-'),
    '내보낸 때: ' + stamp(new Date()) + ' · 의견 ' + o.length + '개',
    '',
    '이 파일은 위 문서에 대한 검토 의견입니다. 각 의견에는 ' + unitName() + ' 번호, 그 ' + unitName() +
      ' 안의 위치(왼쪽 위를 0%로 한 가로·세로 범위), 그 영역에 있는 원문을 함께 적었습니다.',
    '문서와 이 파일을 함께 보면 어느 부분에 대한 의견인지 찾을 수 있습니다.',
  ];
  o.forEach((n, i) => {
    const [x, y, w, h] = n.rect;
    lines.push('', '──────────',
      '의견 ' + (i + 1) + ' · ' + where(n) + ' · 위치: 가로 ' + pct(x) + '–' + pct(x + w) + '%, 세로 ' + pct(y) + '–' + pct(y + h) + '%',
      '원문: ' + (n.quote ? '“' + n.quote + '”' : '(글자 없는 영역: 그림·도형·표 등)'),
      '의견: ' + (n.text || '(음성 메모만 있음)'));
    if (n.audio){
      const as = '의견' + (i + 1) + '_음성.m4a'; audio.push({ file: n.audio.file, as });
      lines.push('음성 메모: ' + as + ' (' + Math.max(1, Math.round(n.audio.ms / 1000)) + '초, 함께 보낸 소리 파일)');
    }
    lines.push('작성: ' + n.created + (n.updated ? ' (수정 ' + n.updated + ')' : '') + (n.imported ? ' · 다른 사람에게 받은 의견' : ''));
  });
  const data = { v: 1, doc: { name, hash: info.hash || '', kind: S.kind, pages: S.pages },
    notes: o.map(n => { const c = Object.assign({}, n); if (c.audio) c.audio = { ms: c.audio.ms }; return c; }) };
  lines.push('', '──────────', '',
    '아래는 스마트 문서 뷰어가 이 의견들을 같은 위치에 다시 표시할 때 쓰는 데이터입니다. 수정하지 마세요.',
    'SDV-NOTES-V1', JSON.stringify(data));
  return { text: lines.join('\n'), audio };
}
$('nlExport').onclick = () => {
  const { text, audio } = exportText();
  if (A().notesExport) A().notesExport(text, JSON.stringify(audio));
  else { window.__lastExport = text; api.toast('내보내기는 휴대폰 앱에서 공유 창으로 열려요.'); }
};

// ---------------------------------------------------------------- wiring
$('noteBtn').onclick = () => drawMode(!N.drawing);
$('drawCancel').onclick = () => drawMode(false);
window.addEventListener('viewer:ready', () => {
  load(); save(); render();
  $('noteBtn').hidden = false;
  if (N.list.some(n => n.imported) && N.list.length) setTimeout(() => api.toast('이 문서에 의견 ' + N.list.length + '개가 있어요. ⋯ › 검토 의견에서 볼 수 있어요.'), 1200);
});
window.addEventListener('viewer:relayout', () => requestAnimationFrame(render));
let rz; window.addEventListener('resize', () => { clearTimeout(rz); rz = setTimeout(render, 400); });
window.viewerNotesBack = () => {
  if (!$('noteEd').hidden){ $('edCancel').click(); return true; }
  if (!$('noteList').hidden){ $('noteList').hidden = true; return true; }
  if (N.drawing){ drawMode(false); return true; }
  return false;
};
window.__notes = N; window.__notesExport = exportText; // for tests
})();
