'use strict';
(() => {
  const $ = (id) => document.getElementById(id);
  const api = window.api;

  // ---- tiny helpers ----------------------------------------------------------------
  function h(tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      if (v === false || v == null) continue;
      if (k === 'class') el.className = v;
      else if (k === 'text') el.textContent = v;
      else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
      else el.setAttribute(k, v === true ? '' : v);
    }
    for (const kid of kids.flat()) if (kid != null && kid !== false) el.append(kid.nodeType ? kid : document.createTextNode(kid));
    return el;
  }
  const svgIcon = (d) => { const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); s.setAttribute('viewBox', '0 0 24 24'); const p = document.createElementNS('http://www.w3.org/2000/svg', 'path'); p.setAttribute('d', d); s.append(p); return s; };
  let toastTimer;
  function toast(text) {
    const t = $('toast'); t.textContent = text; t.hidden = false;
    clearTimeout(toastTimer); toastTimer = setTimeout(() => { t.hidden = true; }, 3200);
  }
  function modal(build) {
    const box = $('modalBox'); box.textContent = '';
    const close = () => { $('modal').hidden = true; };
    build(box, close);
    $('modal').hidden = false;
    return close;
  }
  $('modal').addEventListener('mousedown', (e) => { if (e.target === $('modal')) $('modal').hidden = true; });

  // ---- navigation ---------------------------------------------------------------------
  let view = 'home';
  function show(name) {
    view = name;
    for (const el of document.querySelectorAll('.view')) el.hidden = el.id !== 'view-' + name;
    for (const b of document.querySelectorAll('.nav')) b.classList.toggle('on', b.dataset.view === name);
    $('accountBtn').classList.toggle('on', name === 'account');
    if (name === 'history') renderHistory();
    if (name === 'account') renderAccount();
    if (name === 'downloads') renderJobs(jobsCache);
    if (name !== 'player') { /* video keeps playing in background only on the player view */ }
  }
  for (const b of document.querySelectorAll('.nav')) b.addEventListener('click', () => show(b.dataset.view));
  $('accountBtn').addEventListener('click', () => show('account'));

  // ---- state / gate ----------------------------------------------------------------------
  let st = {};
  async function refreshState() {
    st = await api.state();
    $('verLabel').textContent = 'เวอร์ชัน ' + st.version;
    $('gate').hidden = !!st.licensed;
    $('app').hidden = !st.licensed;
    $('acctName').textContent = st.account ? (st.account.name || st.account.username) : 'บัญชีผู้ใช้';
    $('acctSub').textContent = st.account ? '@' + st.account.username + ' · ซิงก์แล้ว' : 'ยังไม่ได้เข้าสู่ระบบ';
    $('acctAvatar').textContent = (st.account ? (st.account.name || st.account.username) : '?').slice(0, 1).toUpperCase();
    $('dirLabel').textContent = 'บันทึกไว้ที่ ' + st.downloadDir;
    if (typeof updateConvertButton === 'function') updateConvertButton();
  }

  async function doActivate() {
    const status = $('gateStatus');
    status.className = 'status info'; status.textContent = 'กำลังเปิดใช้งาน…';
    $('gateGo').disabled = true;
    const r = await api.activate($('gateCode').value, $('gateName').value);
    $('gateGo').disabled = false;
    if (r.error) { status.className = 'status'; status.textContent = r.error; return; }
    await refreshState();
    boot();
  }
  $('gateGo').addEventListener('click', doActivate);
  $('gateCode').addEventListener('keydown', (e) => { if (e.key === 'Enter') doActivate(); });
  api.onActivateCode((code) => {
    $('gateCode').value = code;
    $('gateStatus').className = 'status info';
    $('gateStatus').textContent = 'ใส่ชื่อของคุณ (ไม่บังคับ) แล้วกด “เปิดใช้งาน”';
    $('gateName').focus();
  });
  api.onRevoked(() => { toast('ลิงก์เชิญของคุณถูกยกเลิก'); refreshState(); });

  // ---- search + suggestions -----------------------------------------------------------------
  const CHIPS = [
    ['แนะนำ', 'เพลงไทยยอดนิยม'], ['เพลงใหม่', 'เพลงใหม่ล่าสุด'], ['ลูกทุ่ง', 'เพลงลูกทุ่งฮิต'], ['คาราโอเกะ', 'karaoke เพลงไทย'],
    ['ภาพยนตร์', 'ตัวอย่างหนังใหม่'], ['ข่าว', 'ข่าวล่าสุดวันนี้'], ['เกม', 'เกมมิ่ง ไทย'],
  ];
  const feedCache = new Map();
  let chipIndex = 0;
  let results = [];
  let searchSeq = 0;

  function renderChips() {
    const box = $('chips'); box.textContent = '';
    CHIPS.forEach(([label], i) => box.append(h('button', { class: 'chip' + (i === chipIndex && !$('q').value.trim() ? ' on' : ''), text: label, onclick: () => { $('q').value = ''; $('qClear').hidden = true; chipIndex = i; renderChips(); loadFeed(i); } })));
  }

  function setLoading() { $('grid').textContent = ''; $('homeMsg').textContent = ''; $('grid').append(h('div', { class: 'spinner' })); }
  function showResults(list, errorText) {
    results = list;
    const grid = $('grid'); grid.textContent = '';
    $('homeMsg').textContent = '';
    if (!list.length) { $('homeMsg').textContent = errorText || 'ไม่พบผลลัพธ์'; return; }
    list.forEach((v, i) => grid.append(card(v, i)));
    api.prefetch(list.slice(0, 2).map((v) => v.id), modeName());   // first results: link ready before the click
  }
  function card(v, index) {
    const dl = h('div', { class: 'dl-btns' },
      h('button', { text: 'MP3', title: 'ดาวน์โหลดเป็น MP3', onclick: (e) => { e.stopPropagation(); startDownload(v, 'mp3'); } }),
      h('button', { text: 'MP4', title: 'ดาวน์โหลดวิดีโอ MP4', onclick: (e) => { e.stopPropagation(); chooseQuality(v); } }));
    let hoverTimer = 0;
    return h('div', { class: 'card-v', onclick: () => play(index),
      onmouseenter: () => { hoverTimer = setTimeout(() => api.prefetch([v.id], modeName()), 250); },
      onmouseleave: () => clearTimeout(hoverTimer) },
      h('div', { class: 'thumb' }, h('img', { src: v.thumb, alt: '', loading: 'lazy' }), v.len ? h('div', { class: 'len', text: v.len }) : null, dl),
      h('div', { class: 'v-title', text: v.title }),
      h('div', { class: 'v-meta', text: v.meta || '' }));
  }

  async function loadFeed(i) {
    const key = CHIPS[i][1];
    if (feedCache.has(key)) { showResults(feedCache.get(key)); return; }
    setLoading();
    const seq = ++searchSeq;
    const r = await api.search(key);
    if (seq !== searchSeq) return;
    if (r.items.length) feedCache.set(key, r.items);
    showResults(r.items, r.error || 'โหลดคลิปไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต แล้วแตะหมวดด้านบนเพื่อลองใหม่');
  }

  async function doSearch(text) {
    const q = (text ?? $('q').value).trim();
    hideSuggest();
    if (!q) { chipIndex = 0; renderChips(); loadFeed(0); return; }
    $('q').value = q; $('qClear').hidden = false;
    show('home'); renderChips();
    if (!/^https?:\/\//i.test(q)) api.history.record(q);
    setLoading();
    const seq = ++searchSeq;
    const r = await api.search(q);
    if (seq !== searchSeq) return;
    showResults(r.items, r.error);
  }

  let sgItems = [], sgSel = -1;
  async function refreshSuggest() {
    const typed = $('q').value;
    if (/^https?:\/\//i.test(typed.trim())) { hideSuggest(); return; }
    sgItems = await api.history.suggest(typed);
    sgSel = -1;
    const box = $('suggest'); box.textContent = '';
    if (!sgItems.length) { box.hidden = true; return; }
    box.append(h('div', { class: 'sg-head' }, h('div', { class: 'grow', text: typed.trim() ? 'จากประวัติการค้นหา' : 'ค้นหาบ่อย / ล่าสุด' }),
      h('button', { text: 'ล้างทั้งหมด', onmousedown: async (e) => { e.preventDefault(); await api.history.clear(); hideSuggest(); } })));
    sgItems.forEach((it) => box.append(h('div', { class: 'sg-row', onmousedown: (e) => { e.preventDefault(); $('q').value = it.q; doSearch(it.q); } },
      svgIcon('M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 7v5l3 2'),
      h('div', { class: 'q', text: it.q }),
      it.n > 1 ? h('div', { class: 'n', text: it.n + '×' }) : null,
      h('button', { class: 'x', 'aria-label': 'ลบออกจากประวัติ', text: '✕', onmousedown: async (e) => { e.preventDefault(); e.stopPropagation(); await api.history.remove(it.q); refreshSuggest(); } }))));
    box.hidden = false;
  }
  function hideSuggest() { $('suggest').hidden = true; }

  $('q').addEventListener('focus', refreshSuggest);
  $('q').addEventListener('blur', () => setTimeout(hideSuggest, 120));
  $('q').addEventListener('input', () => { $('qClear').hidden = !$('q').value; refreshSuggest(); });
  $('q').addEventListener('keydown', (e) => {
    const rows = [...document.querySelectorAll('.sg-row')];
    if (e.key === 'Enter') { e.preventDefault(); doSearch(sgSel >= 0 && sgItems[sgSel] ? sgItems[sgSel].q : undefined); }
    else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      if (!rows.length) return;
      e.preventDefault();
      sgSel = (sgSel + (e.key === 'ArrowDown' ? 1 : -1) + rows.length) % rows.length;
      rows.forEach((r, i) => r.classList.toggle('sel', i === sgSel));
    } else if (e.key === 'Escape') hideSuggest();
  });
  $('qClear').addEventListener('click', () => { $('q').value = ''; $('qClear').hidden = true; $('q').focus(); chipIndex = 0; renderChips(); loadFeed(0); });
  $('searchGo').addEventListener('click', () => doSearch());
  $('pasteBtn').addEventListener('click', async () => {
    try { const t = await navigator.clipboard.readText(); if (t) { $('q').value = t.trim(); doSearch(); } } catch { toast('วางลิงก์ไม่ได้ ลองกด Ctrl+V ในช่องค้นหา'); }
  });

  // ---- downloads ---------------------------------------------------------------------------------
  function chooseQuality(v) {
    modal((box, close) => {
      box.append(h('h3', { text: 'ดาวน์โหลดวิดีโอ MP4' }), h('p', { text: v.title }));
      for (const q of [1080, 720, 480, 360]) box.append(h('button', { class: 'q-opt', text: q + 'p' + (q === 1080 ? ' · คมชัดสุด' : q === 360 ? ' · ไฟล์เล็ก' : ''), onclick: () => { close(); startDownload(v, 'mp4', q); } }));
      box.append(h('div', { class: 'row' }, h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: close })));
    });
  }
  async function startDownload(v, kind, quality) {
    const r = await api.download(v, kind, quality);
    if (r.error) toast(r.error); else toast('เริ่มดาวน์โหลดแล้ว · ดูความคืบหน้าในหน้า “ดาวน์โหลด”');
  }

  let jobsCache = [];
  const STATE_TEXT = { queued: 'รอคิว…', downloading: 'กำลังดาวน์โหลด', converting: 'กำลังแปลงไฟล์…', done: 'เสร็จแล้ว', failed: 'ไม่สำเร็จ' };
  function renderJobs(list) {
    jobsCache = list;
    const active = list.filter((j) => j.state === 'queued' || j.state === 'downloading' || j.state === 'converting').length;
    $('dlBadge').hidden = !active; $('dlBadge').textContent = active;
    $('jobsEmpty').hidden = list.length > 0;
    if (view !== 'downloads') return;
    const box = $('jobs'); box.textContent = '';
    for (const j of [...list].reverse()) {
      const running = j.state === 'queued' || j.state === 'downloading' || j.state === 'converting';
      const color = j.state === 'done' ? 'var(--ok)' : j.state === 'failed' ? 'var(--bad)' : '#B0B0BC';
      let status = STATE_TEXT[j.state] || j.state;
      if (j.state === 'downloading') status += ` ${j.pct}%` + (j.speed ? ' · ' + j.speed : '');
      if (j.state === 'done' && j.size) status += ' · ' + (j.size / 1048576).toFixed(1) + ' MB';
      if (j.state === 'failed' && j.error) status += ' · ' + j.error;
      const action = running ? h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: () => api.cancel(j.id) })
        : j.state === 'done' ? h('button', { class: 'btn glass sm-btn', text: 'เปิดไฟล์', onclick: () => api.openFile(j.id) })
          : h('button', { class: 'btn glass sm-btn', text: 'ลองใหม่', onclick: () => api.retry(j.id) });
      box.append(h('div', { class: 'job' },
        h('div', { class: 't' + (j.local ? ' local' : ''), style: j.thumb ? `background-image:url("${j.thumb}")` : '' }, j.local ? 'MP3' : null),
        h('div', { class: 'grow' },
          h('div', {}, h('span', { class: 'tag', text: j.label }), h('span', { class: 'jt', text: j.title })),
          h('div', { class: 'bar' }, h('i', { style: `width:${j.state === 'converting' ? 100 : j.pct}%;` + (j.state === 'failed' ? 'background:var(--bad)' : j.state === 'done' ? 'background:var(--ok)' : '') })),
          h('div', { class: 'st', style: 'color:' + color, text: status })),
        action,
        running ? null : h('button', { class: 'x', 'aria-label': 'ลบออกจากรายการ', text: '✕', onclick: () => api.remove(j.id) })));
    }
  }
  api.onJobs(renderJobs);
  function addonDialog(prefill) {
    modal((box, close) => {
      const code = field('ลิงก์หรือรหัสส่วนเสริม'); code.value = prefill || '';
      const s = h('div', { class: 'status' });
      box.append(h('h3', { text: 'ปลดล็อกส่วนเสริม' }), h('p', { text: 'ฟังก์ชัน “แปลงวีดีโอในเครื่องเป็น MP3” เป็นส่วนเสริม ขอลิงก์ส่วนเสริมจากผู้ดูแล แล้ววางลิงก์หรือรหัสที่นี่' }), code, s,
        h('div', { class: 'row' }, h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: close }),
          h('button', { class: 'btn primary sm-btn', text: 'ปลดล็อก', onclick: async () => {
            s.className = 'status info'; s.textContent = 'กำลังตรวจสอบ…';
            const r = await api.redeemAddon(code.value);
            if (r.error) { s.className = 'status'; s.textContent = r.error; return; }
            close(); toast('ปลดล็อกเรียบร้อย'); await refreshState(); updateConvertButton();
          } })));
    });
  }
  function updateConvertButton() {
    const on = (st.addons || []).includes('mp3_convert');
    $('convertBtn').textContent = on ? 'แปลงวีดีโอในเครื่องเป็น MP3' : '🔒 แปลงวีดีโอเป็น MP3 (ส่วนเสริม)';
  }
  api.onAddonsChanged(async () => { await refreshState(); updateConvertButton(); });
  api.onAddonCode((code) => addonDialog(code));
  $('convertBtn').addEventListener('click', () => {
    if (!(st.addons || []).includes('mp3_convert')) { addonDialog(''); return; }
    modal((box, close) => {
      box.append(h('h3', { text: 'แปลงวีดีโอในเครื่องเป็น MP3' }), h('p', { text: 'เลือกคุณภาพเสียง แล้วเลือกไฟล์วีดีโอ (เลือกได้หลายไฟล์) ไฟล์ MP3 จะถูกบันทึกในโฟลเดอร์ดาวน์โหลด' }));
      for (const [k, label] of [[128, '128 kbps · ไฟล์เล็ก'], [192, '192 kbps · แนะนำ'], [320, '320 kbps · คุณภาพสูงสุด']]) {
        box.append(h('button', { class: 'q-opt', text: label, onclick: async () => {
          close();
          const r = await api.convertLocal(k);
          if (r.error) toast(r.error); else if (r.count) toast(`เริ่มแปลง ${r.count} ไฟล์ · ดูความคืบหน้าด้านล่าง`);
        } }));
      }
      box.append(h('div', { class: 'row' }, h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: close })));
    });
  });
  $('openDir').addEventListener('click', () => api.openFolder());
  $('chooseDir').addEventListener('click', async () => { const d = await api.chooseFolder(); $('dirLabel').textContent = 'บันทึกไว้ที่ ' + d; });
  $('ytdlpBtn').addEventListener('click', async () => {
    $('ytdlpBtn').disabled = true; toast('กำลังอัปเดต yt-dlp…');
    const r = await api.updateYtdlp();
    $('ytdlpBtn').disabled = false;
    toast(r.ok ? 'yt-dlp: ' + (r.message || 'อัปเดตเรียบร้อย') : 'อัปเดต yt-dlp ไม่สำเร็จ: ' + r.message);
  });

  // ---- history page ----------------------------------------------------------------------------------
  async function renderHistory() {
    const items = await api.history.suggest('', 200);
    const box = $('histList'); box.textContent = '';
    $('histEmpty').hidden = items.length > 0;
    for (const it of items) box.append(h('div', { class: 'hist-row', onclick: () => { $('q').value = it.q; doSearch(it.q); } },
      svgIcon('M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 7v5l3 2'),
      h('div', { class: 'q', text: it.q }), h('div', { class: 'n', text: it.n > 1 ? it.n + ' ครั้ง' : '' }),
      h('button', { class: 'x', text: '✕', 'aria-label': 'ลบ', onclick: async (e) => { e.stopPropagation(); await api.history.remove(it.q); renderHistory(); } })));
  }
  $('histClear').addEventListener('click', async () => { await api.history.clear(); renderHistory(); });

  // ---- player ------------------------------------------------------------------------------------------------
  const video = $('video');
  let queue = [], qIndex = -1, speed = 10, autoplay = true, playSeq = 0;
  // Listening mode: audio only (a few MB instead of the picture), starts much faster.
  let listening = false;
  try { listening = localStorage.getItem('listening') === '1'; } catch { /* storage unavailable */ }
  const modeName = () => (listening ? 'audio' : 'video');
  // Where the waiting time goes (shown under the STREAM card).
  let stat = { extract: null, cached: false, ready: null, stalls: 0, stallMs: 0 };
  let t0 = 0, stallAt = 0;

  function renderStats() {
    const parts = [];
    if (stat.extract !== null) parts.push(stat.cached ? 'ลิงก์เตรียมไว้แล้ว' : 'หาลิงก์ ' + (stat.extract / 1000).toFixed(1) + ' วิ');
    if (stat.ready !== null) parts.push('เริ่มเล่น ' + (stat.ready / 1000).toFixed(1) + ' วิ');
    if (stat.ready !== null) parts.push(stat.stalls ? `ค้าง ${stat.stalls} ครั้ง (${(stat.stallMs / 1000).toFixed(1)} วิ)` : 'ไม่ค้าง');
    $('streamStats').textContent = parts.join(' · ');
    $('streamVal').textContent = listening ? 'โหมดฟังเพลง · เสียงอย่างเดียว' : 'โหมดภาพ';
    $('streamVal').classList.toggle('hot', listening);
    $('listenBtn').textContent = listening ? 'ฟังเพลง ✓' : 'ฟังเพลง';
  }

  async function play(index, list, resumeAt) {
    if (list) queue = list; else queue = results.slice();
    qIndex = index;
    const v = queue[qIndex];
    if (!v) return;
    show('player');
    $('pTitle').textContent = v.title; $('pMeta').textContent = v.meta || '';
    renderQueue();
    const msg = $('videoMsg'); msg.hidden = false; msg.textContent = 'กำลังโหลดคลิป…';
    video.removeAttribute('src'); video.load();
    video.poster = listening ? v.thumb : '';
    stat = { extract: null, cached: false, ready: null, stalls: 0, stallMs: 0 }; stallAt = 0;
    renderStats();
    t0 = performance.now();
    const seq = ++playSeq;
    const r = await api.stream(v.id, modeName());
    if (seq !== playSeq) return;
    if (r.error) { msg.textContent = r.error; return; }
    stat.extract = r.ms || 0; stat.cached = !!r.cached; renderStats();
    msg.hidden = true;
    if (r.audioOnly) { video.poster = v.thumb; msg.hidden = false; msg.textContent = 'คลิปนี้เล่นภาพไม่ได้ ตอนนี้เล่นเสียงอย่างเดียว'; setTimeout(() => { if (seq === playSeq) msg.hidden = true; }, 4000); }
    video.src = r.url;
    if (resumeAt > 1) video.addEventListener('loadedmetadata', () => { video.currentTime = resumeAt; }, { once: true });
    applySpeed();
    video.play().catch(() => {});
    // Get the next link ready so the next track starts at once.
    const nx = queue[qIndex + 1];
    if (nx) api.prefetch([nx.id], modeName());
  }
  video.addEventListener('loadeddata', () => { if (stat.ready === null && t0) { stat.ready = performance.now() - t0; renderStats(); } });
  video.addEventListener('waiting', () => { if (stat.ready !== null && !stallAt) { stallAt = performance.now(); stat.stalls++; renderStats(); } });
  video.addEventListener('playing', () => { if (stallAt) { stat.stallMs += performance.now() - stallAt; stallAt = 0; renderStats(); } });
  $('listenBtn').addEventListener('click', () => {
    listening = !listening;
    try { localStorage.setItem('listening', listening ? '1' : '0'); } catch { /* ignore */ }
    if (queue[qIndex]) play(qIndex, queue, video.currentTime); else renderStats();
  });
  renderStats();
  function renderQueue() {
    const box = $('queue'); box.textContent = '';
    queue.forEach((v, i) => box.append(h('div', { class: 'q-item' + (i === qIndex ? ' on' : ''), onclick: () => play(i, queue) },
      h('div', { class: 't', style: `background-image:url("${v.thumb}")` }),
      h('div', {}, h('div', { class: 'tt', text: v.title }), h('div', { class: 'dim sm', text: i === qIndex ? 'กำลังเล่น' : (v.meta || '') })))));
  }
  function next(step) { if (!queue.length) return; const i = qIndex + step; if (i >= 0 && i < queue.length) play(i, queue); }
  video.addEventListener('ended', () => { if (autoplay) next(1); });
  video.addEventListener('error', () => { if (video.getAttribute('src')) { $('videoMsg').hidden = false; $('videoMsg').textContent = 'เล่นคลิปไม่ได้ (ตัวเล่นแจ้งข้อผิดพลาด ' + ((video.error && video.error.code) || '?') + ') ลองอัปเดต yt-dlp ในหน้าดาวน์โหลด แต่ยังดาวน์โหลดได้ตามปกติ'; } });
  video.addEventListener('play', () => { $('playIcon').innerHTML = '<path d="M6 4h4v16H6zM14 4h4v16h-4z"/>'; });
  video.addEventListener('pause', () => { $('playIcon').innerHTML = '<path d="M7 4.5v15l13-7.5z"/>'; });
  $('playBtn').addEventListener('click', () => { if (video.paused) video.play().catch(() => {}); else video.pause(); });
  $('prevBtn').addEventListener('click', () => next(-1));
  $('nextBtn').addEventListener('click', () => next(1));
  $('backBtn').addEventListener('click', () => { video.pause(); show('home'); });
  $('dlMp3').addEventListener('click', () => { const v = queue[qIndex]; if (v) startDownload(v, 'mp3'); });
  $('dlMp4').addEventListener('click', () => { const v = queue[qIndex]; if (v) chooseQuality(v); });

  function applySpeed() {
    video.preservesPitch = true;            // speed changes the tempo only, not the pitch
    video.playbackRate = speed / 10;
    $('speedVal').textContent = speed === 10 ? 'ความเร็วปกติ' : 'ความเร็ว ' + (speed / 10).toFixed(1) + 'x';
    $('speedVal').classList.toggle('hot', speed !== 10);
    $('speedDown').disabled = speed <= 5; $('speedUp').disabled = speed >= 20; $('speedReset').disabled = speed === 10;
  }
  function setSpeed(s) { speed = Math.max(5, Math.min(20, s)); applySpeed(); }
  $('speedDown').addEventListener('click', () => setSpeed(speed - 1));
  $('speedUp').addEventListener('click', () => setSpeed(speed + 1));
  $('speedReset').addEventListener('click', () => setSpeed(10));
  video.addEventListener('loadedmetadata', applySpeed);
  $('autoBtn').addEventListener('click', () => { autoplay = !autoplay; $('autoVal').textContent = 'เล่นต่ออัตโนมัติ · ' + (autoplay ? 'เปิด' : 'ปิด'); });

  document.addEventListener('keydown', (e) => {
    const tag = (e.target.tagName || '').toLowerCase();
    if (tag === 'input' || tag === 'textarea') return;
    if (view !== 'player') return;
    if (e.code === 'Space') { e.preventDefault(); $('playBtn').click(); }
    else if (e.key === 'ArrowRight') { video.currentTime += 10; e.preventDefault(); }
    else if (e.key === 'ArrowLeft') { video.currentTime -= 10; e.preventDefault(); }
    else if (e.key.toLowerCase() === 'f') { if (document.fullscreenElement) document.exitFullscreen(); else video.requestFullscreen(); }
    else if (e.key === 'n' || e.key === 'N') next(1);
    else if (e.key === 'p' || e.key === 'P') next(-1);
  });
  document.addEventListener('keydown', (e) => { if (e.ctrlKey && e.key.toLowerCase() === 'f') { e.preventDefault(); show('home'); $('q').focus(); } });

  // ---- account page ----------------------------------------------------------------------------------------------
  let registerMode = false;
  function field(ph, type, id) { return h('input', { class: 'field', placeholder: ph, type: type || 'text', id, autocomplete: 'off' }); }
  async function renderAccount() {
    await refreshState();
    const box = $('acctBody'); box.textContent = '';
    if (st.account) {
      box.append(h('div', { class: 'h1', text: st.account.name || st.account.username }),
        h('div', { class: 'dim', style: 'margin:4px 0', text: `@${st.account.username} · ประวัติการค้นหา ${st.historyCount} คำ` }),
        h('div', { class: 'dim sm', text: 'ประวัติการค้นหาตามไปทุกเครื่องที่เข้าสู่ระบบ' }),
        h('div', { class: 'stack' },
          h('button', { class: 'btn glass', text: 'เปลี่ยนรหัสผ่าน', onclick: changePassword }),
          h('button', { class: 'btn glass', text: 'ล้างประวัติการค้นหา', onclick: async () => { await api.history.clear(); toast('ล้างแล้ว'); renderAccount(); } }),
          h('button', { class: 'btn glass', text: 'ออกจากระบบ', onclick: async () => { await api.account.logout(); toast('ออกจากระบบแล้ว'); renderAccount(); } }),
          h('button', { class: 'btn glass', style: 'color:var(--bad)', text: 'ลบบัญชี', onclick: deleteAccount })),
        updateBlock());
      return;
    }
    const user = field('ชื่อผู้ใช้ (a-z 0-9 _ .)', 'text', 'aUser');
    const name = field('ชื่อที่แสดง (ไม่บังคับ)', 'text', 'aName');
    const pass = field('รหัสผ่าน (อย่างน้อย 6 ตัว)', 'password', 'aPass');
    const status = h('div', { class: 'status' });
    const go = h('button', { class: 'btn primary wide', text: registerMode ? 'สมัครและเข้าสู่ระบบ' : 'เข้าสู่ระบบ' });
    const submit = async () => {
      go.disabled = true; status.className = 'status info'; status.textContent = 'กำลังดำเนินการ…';
      const r = registerMode ? await api.account.register(user.value, pass.value, name.value) : await api.account.login(user.value, pass.value);
      go.disabled = false;
      if (r.error) { status.className = 'status'; status.textContent = r.error; return; }
      toast(registerMode ? 'สมัครเรียบร้อย' : 'เข้าสู่ระบบแล้ว'); renderAccount();
    };
    go.addEventListener('click', submit);
    pass.addEventListener('keydown', (e) => { if (e.key === 'Enter') submit(); });
    box.append(h('div', { class: 'h1', text: 'บัญชีผู้ใช้' }),
      h('div', { class: 'dim', style: 'margin-top:4px', text: 'ไม่บังคับ — สมัครแล้วประวัติการค้นหาจะถูกเก็บไว้ และตามไปทุกเครื่องที่เข้าสู่ระบบ' }),
      h('div', { class: 'tabs' },
        h('button', { class: 'btn ' + (registerMode ? 'glass' : 'primary'), text: 'เข้าสู่ระบบ', onclick: () => { registerMode = false; renderAccount(); } }),
        h('button', { class: 'btn ' + (registerMode ? 'primary' : 'glass'), text: 'สมัครใหม่', onclick: () => { registerMode = true; renderAccount(); } })),
      user, registerMode ? name : null, pass, status, go,
      registerMode ? null : h('div', { class: 'stack' }, h('button', { class: 'link', text: 'ลืมรหัสผ่าน?', onclick: () => forgot(user.value) })),
      updateBlock());
  }
  function updateBlock() {
    return h('div', { class: 'stack', style: 'margin-top:28px' },
      h('button', { class: 'btn glass', text: 'ตรวจสอบอัปเดตโปรแกรม (ตอนนี้ ' + st.version + ')', onclick: () => checkUpdates(true) }));
  }
  function forgot(prefill) {
    modal((box, close) => {
      const u = field('ชื่อผู้ใช้'); u.value = prefill || '';
      const c = field('รหัสรีเซ็ต'); const p = field('รหัสผ่านใหม่', 'password');
      const s = h('div', { class: 'status' });
      box.append(h('h3', { text: 'รีเซ็ตรหัสผ่าน' }), h('p', { text: 'ขอรหัสรีเซ็ตจากผู้ดูแลระบบ (ใช้ได้ 24 ชั่วโมง ครั้งเดียว) แล้วใส่ที่นี่' }), u, c, p, s,
        h('div', { class: 'row' }, h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: close }),
          h('button', { class: 'btn primary sm-btn', text: 'ตั้งรหัสผ่านใหม่', onclick: async () => {
            const r = await api.account.reset(u.value, c.value, p.value);
            if (r.error) { s.textContent = r.error; return; }
            close(); toast('ตั้งรหัสผ่านใหม่แล้ว'); renderAccount();
          } })));
    });
  }
  function changePassword() {
    modal((box, close) => {
      const o = field('รหัสผ่านเดิม', 'password'); const n = field('รหัสผ่านใหม่ (อย่างน้อย 6 ตัว)', 'password'); const s = h('div', { class: 'status' });
      box.append(h('h3', { text: 'เปลี่ยนรหัสผ่าน' }), o, n, s,
        h('div', { class: 'row' }, h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: close }),
          h('button', { class: 'btn primary sm-btn', text: 'เปลี่ยน', onclick: async () => {
            const r = await api.account.password(o.value, n.value);
            if (r.error) { s.textContent = r.error; return; }
            close(); toast('เปลี่ยนรหัสผ่านแล้ว');
          } })));
    });
  }
  function deleteAccount() {
    modal((box, close) => {
      const p = field('รหัสผ่าน', 'password'); const s = h('div', { class: 'status' });
      box.append(h('h3', { text: 'ลบบัญชีถาวร' }), h('p', { text: 'บัญชีและประวัติการค้นหาบนเซิร์ฟเวอร์จะถูกลบ ใส่รหัสผ่านเพื่อยืนยัน' }), p, s,
        h('div', { class: 'row' }, h('button', { class: 'btn glass sm-btn', text: 'ยกเลิก', onclick: close }),
          h('button', { class: 'btn primary sm-btn', text: 'ลบบัญชี', onclick: async () => {
            const r = await api.account.delete(p.value);
            if (r.error) { s.textContent = r.error; return; }
            close(); toast('ลบบัญชีแล้ว'); renderAccount();
          } })));
    });
  }

  // ---- updates ---------------------------------------------------------------------------------------------------------
  let pendingUpdate = null;
  async function checkUpdates(manual) {
    const r = await api.checkUpdate(manual);
    if (!r.available) { if (manual) toast(r.failed ? 'ตรวจสอบอัปเดตไม่สำเร็จ' : 'โปรแกรมเป็นเวอร์ชันล่าสุดแล้ว (' + st.version + ')'); return; }
    pendingUpdate = r;
    $('updateText').textContent = `มีเวอร์ชันใหม่ ${r.name}` + (r.notes ? ' · ' + r.notes.split('\n')[0] : '') + (r.mandatory ? ' · ต้องอัปเดตก่อนใช้งานต่อ' : '');
    $('updateLater').hidden = !!r.mandatory;
    $('updateBar').hidden = false;
  }
  $('updateLater').addEventListener('click', () => { $('updateBar').hidden = true; });
  $('updateGo').addEventListener('click', async () => {
    $('updateGo').disabled = true; $('updateText').textContent = 'กำลังดาวน์โหลดอัปเดต… 0%';
    const off = api.onUpdateProgress((p) => { $('updateText').textContent = `กำลังดาวน์โหลดอัปเดต… ${p.pct}%`; });
    const r = await api.installUpdate();
    off();
    if (r.error) { $('updateGo').disabled = false; $('updateText').textContent = 'อัปเดตไม่สำเร็จ: ' + r.error; }
    else $('updateText').textContent = 'กำลังติดตั้ง แล้วโปรแกรมจะเปิดใหม่เอง…';
  });

  // ---- boot --------------------------------------------------------------------------------------------------------------------
  let booted = false;
  async function boot() {
    if (booted || !st.licensed) return;
    booted = true;
    renderChips(); loadFeed(0);
    renderJobs(await api.jobs());
    checkUpdates(false);
    setInterval(() => checkUpdates(false), 3 * 3600 * 1000);
    show('home');
  }
  (async () => { await refreshState(); boot(); })();
})();
