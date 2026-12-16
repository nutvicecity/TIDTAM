'use strict';
const { app, BrowserWindow, ipcMain, shell, dialog, Menu } = require('electron');
const path = require('path');
const fs = require('fs');
const os = require('os');
const crypto = require('crypto');
const { spawn } = require('child_process');
const createHistory = require('./history');

const SERVER = 'https://ddoe.nutvicecity.workers.dev';
const SMOKE = process.argv.includes('--smoke');

// ---- config / paths ----------------------------------------------------------------
function readConfig() {
  const f = app.isPackaged ? path.join(process.resourcesPath, 'config.json') : path.join(__dirname, 'config.json');
  try { return JSON.parse(fs.readFileSync(f, 'utf8')); } catch { return {}; }
}
const CFG = readConfig();                       // { pubkey, versionCode }
const VERSION = app.getVersion();
const VERSION_CODE = Number(CFG.versionCode || 1);
const BIN = app.isPackaged ? path.join(process.resourcesPath, 'bin') : path.join(__dirname, 'bin');
const exe = (n) => path.join(BIN, process.platform === 'win32' ? n + '.exe' : n);
// The "onedir" build of yt-dlp starts much faster than the single-file exe (which unpacks itself on every run).
const YTDLP = [path.join(BIN, 'yt-dlp', 'yt-dlp.exe'), exe('yt-dlp')].find((f) => fs.existsSync(f)) || exe('yt-dlp');
const DENO = exe('deno');

// ---- persistent state ----------------------------------------------------------------
let stateFile;
let state = {};
function loadState() {
  stateFile = path.join(app.getPath('userData'), 'state.json');
  try { state = JSON.parse(fs.readFileSync(stateFile, 'utf8')); } catch { state = {}; }
  if (!state.deviceId) state.deviceId = 'pc-' + crypto.randomUUID();
  if (!state.downloadDir) state.downloadDir = path.join(app.getPath('music'), 'ดาวน์โหลดเด้อ');
  saveState();
}
function saveState() { try { fs.writeFileSync(stateFile, JSON.stringify(state)); } catch { /* ignore */ } }

// ---- server API ------------------------------------------------------------------------
function appHeaders(extra = {}) {
  return {
    'content-type': 'application/json',
    'x-app': 'guest',
    'x-license-token': state.license?.token || '',
    'x-device': state.deviceId,
    ...extra,
  };
}
async function post(p, body, bearer) {
  const headers = appHeaders(bearer ? { authorization: 'Bearer ' + bearer } : {});
  const res = await fetch(SERVER + p, { method: 'POST', headers, body: JSON.stringify(body || {}), signal: AbortSignal.timeout(20000) });
  let j = {};
  try { j = await res.json(); } catch { /* not json */ }
  j._status = res.status;
  return j;
}
const accountPost = (p, body) => post(p, body, state.account?.token);

// ---- license (same scheme as the Android guest app) ---------------------------------------
function verifySig(payload, sigB64) {
  try {
    const key = crypto.createPublicKey({ key: Buffer.from(CFG.pubkey || '', 'base64'), format: 'der', type: 'spki' });
    return crypto.verify('sha256', Buffer.from(payload), { key, dsaEncoding: 'ieee-p1363' }, Buffer.from(sigB64, 'base64'));
  } catch { return false; }
}
function licensed() {
  const l = state.license;
  return !!(l && l.token && l.payload === `${l.token}|${state.deviceId}` && verifySig(l.payload, l.sig));
}
async function activate(code, name) {
  let t = String(code || '').trim();
  t = t.split('/').pop() || '';
  if (t.includes('t=')) t = t.split('t=').pop();
  t = t.trim();
  if (t.length < 6) return { error: 'รหัสไม่ถูกต้อง' };
  let r;
  try {
    r = await post('/api/activate', { t, device: state.deviceId, model: `Windows PC (${os.hostname().slice(0, 20)})`, name: String(name || '').trim() });
  } catch { return { error: 'เชื่อมต่อเซิร์ฟเวอร์ไม่ได้ ตรวจสอบอินเทอร์เน็ต' }; }
  if (r.error) return { error: r.error };
  if (!verifySig(r.payload, r.sig) || r.payload !== `${r.token}|${state.deviceId}`) return { error: 'การเปิดใช้งานไม่ถูกต้อง' };
  state.license = { token: r.token, payload: r.payload, sig: r.sig };
  saveState();
  return { ok: true };
}
async function checkRevoked() {
  if (!licensed()) return;
  try {
    const r = await post('/api/check', { t: state.license.token, device: state.deviceId });
    if (r.valid === false) {
      state.license = null; saveState();
      win?.webContents.send('revoked');
    }
  } catch { /* offline = still valid */ }
}

// ---- add-ons (same signed entitlements as the Android app) -------------------------------------
const ADDON_NAMES = { mp3_convert: 'แปลงวีดีโอในเครื่องเป็น MP3' };
function unlockedAddons() {
  const set = new Set();
  for (const e of state.addons || []) {
    if (e && e.payload === `addon|${e.token}|${e.addons}|${state.deviceId}` && verifySig(e.payload, e.sig)) String(e.addons).split(',').forEach((a) => set.add(a));
  }
  return set;
}
async function redeemAddon(code) {
  let t = String(code || '').trim();
  t = t.split('/').pop() || '';
  if (t.includes('t=')) t = t.split('t=').pop();
  t = t.trim();
  if (t.length < 6) return { error: 'รหัสไม่ถูกต้อง' };
  let r;
  try { r = await post('/api/addon/redeem', { t, device: state.deviceId, model: `Windows PC (${os.hostname().slice(0, 20)})` }); } catch { return OFFLINE; }
  if (r.error) return { error: r.error };
  if (!verifySig(r.payload, r.sig)) return { error: 'การปลดล็อกไม่ถูกต้อง' };
  state.addons = (state.addons || []).filter((e) => e.token !== r.token).concat([{ token: r.token, addons: r.addons, payload: r.payload, sig: r.sig }]);
  saveState();
  return { ok: true };
}
async function syncAddons() {
  try {
    const r = await post('/api/addon/sync', { device: state.deviceId });
    if (Array.isArray(r.entitlements)) { state.addons = r.entitlements.map((e) => ({ token: e.token, addons: e.addons, payload: e.payload, sig: e.sig })); saveState(); }
  } catch { /* offline: keep what we have */ }
}

// ---- accounts ------------------------------------------------------------------------------
const deriveKey = (password, username) => new Promise((resolve, reject) => {
  crypto.pbkdf2(Buffer.from(password, 'utf8'), Buffer.from('ddoe-account-v1:' + username.toLowerCase()), 100000, 32, 'sha256', (e, k) =>
    e ? reject(e) : resolve(k.toString('base64url')));
});
const USER_RE = /^[A-Za-z0-9_.]{3,20}$/;
function checkInput(u, p) {
  if (!USER_RE.test(u)) return 'ชื่อผู้ใช้ 3-20 ตัว ใช้ a-z 0-9 _ . เท่านั้น';
  if (String(p).length < 6) return 'รหัสผ่านอย่างน้อย 6 ตัวอักษร';
  return null;
}
const failMsg = (r) => ({ error: r.error || `ไม่สำเร็จ (${r._status})` });
const OFFLINE = { error: 'เชื่อมต่อเซิร์ฟเวอร์ไม่ได้ ตรวจสอบอินเทอร์เน็ต' };
async function startSession(r) {
  state.account = { token: r.token, username: r.username, name: r.name || '' };
  saveState();
  await history.onLogin(r.username).catch(() => {});
  return { ok: true };
}
async function authCall(p, body, u, pass) {
  const bad = checkInput(u, pass);
  if (bad) return { error: bad };
  try {
    const name = u.toLowerCase();
    const r = await post(p, { username: name, key: await deriveKey(pass, name), ...body });
    return r.token ? startSession(r) : failMsg(r);
  } catch { return OFFLINE; }
}

// ---- history ---------------------------------------------------------------------------------
let history;
function remote(p, body) {
  if (!state.account?.token) return null;
  return accountPost(p, body).then((r) => {
    if (r._status === 401 && p.startsWith('/api/history')) { /* session expired: keep local history */ }
    return r;
  });
}

// ---- yt-dlp ---------------------------------------------------------------------------------------
const COMMON = () => [
  '--no-warnings', '--no-playlist', '--ignore-config',
  '--js-runtimes', 'deno:' + DENO,
  '--remote-components', 'ejs:github',
  '--ffmpeg-location', BIN,
];
function runYtdlp(args, { onLine, timeout = 90000 } = {}) {
  return new Promise((resolve) => {
    const p = spawn(YTDLP, [...COMMON(), ...args], { windowsHide: true });
    let out = '', err = '', buf = '';
    const timer = timeout ? setTimeout(() => p.kill(), timeout) : null;
    p.stdout.on('data', (d) => {
      const s = d.toString('utf8');
      out += s;
      if (onLine) {
        buf += s;
        let i;
        while ((i = buf.indexOf('\n')) >= 0) { onLine(buf.slice(0, i).trim()); buf = buf.slice(i + 1); }
      }
    });
    p.stderr.on('data', (d) => { err += d.toString('utf8'); });
    p.on('error', (e) => { if (timer) clearTimeout(timer); resolve({ code: -1, out, err: String(e) }); });
    p.on('close', (code) => { if (timer) clearTimeout(timer); resolve({ code, out, err }); });
  });
}
const thumbOf = (id) => `https://i.ytimg.com/vi/${id}/mqdefault.jpg`;
const fmtLen = (s) => {
  s = Math.round(Number(s) || 0);
  if (!s) return '';
  const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = s % 60;
  return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0');
};
const fmtViews = (n) => {
  n = Number(n) || 0;
  if (!n) return '';
  if (n >= 1e6) return (n / 1e6).toFixed(1).replace(/\.0$/, '') + ' ล้านครั้ง';
  if (n >= 1e3) return Math.round(n / 1e3) + ' พันครั้ง';
  return n + ' ครั้ง';
};
function videoFrom(j) {
  return {
    id: j.id, title: j.title || j.id, thumb: thumbOf(j.id), len: fmtLen(j.duration),
    meta: [j.channel || j.uploader, fmtViews(j.view_count)].filter(Boolean).join(' · '),
  };
}
const ID_RE = /(?:youtu\.be\/|youtube\.com\/(?:watch\?(?:.*&)?v=|shorts\/|embed\/|live\/))([A-Za-z0-9_-]{11})/;

async function search(q) {
  q = String(q || '').trim();
  if (!q) return { items: [] };
  const m = q.match(ID_RE);
  if (m) {
    const r = await runYtdlp(['--skip-download', '--ignore-no-formats-error', '--dump-json', 'https://www.youtube.com/watch?v=' + m[1]]);
    try { return { items: [videoFrom(JSON.parse(r.out.split('\n').find((l) => l.startsWith('{'))))] }; } catch {
      return { items: [{ id: m[1], title: 'วิดีโอ ' + m[1], thumb: thumbOf(m[1]), len: '', meta: '' }] };
    }
  }
  const r = await runYtdlp(['--flat-playlist', '--skip-download', '--dump-json', 'ytsearch24:' + q]);
  const items = [];
  for (const line of r.out.split('\n')) {
    if (!line.startsWith('{')) continue;
    try { const j = JSON.parse(line); if (j.id && j.id.length === 11) items.push(videoFrom(j)); } catch { /* skip */ }
  }
  if (!items.length) return { items, error: r.code === 0 ? null : 'ค้นหาไม่สำเร็จ ตรวจสอบอินเทอร์เน็ต หรือกดอัปเดต yt-dlp ในหน้าดาวน์โหลด' };
  return { items };
}

// Extra yt-dlp options for resolving stream links (tuned with the CI benchmark, see smoke()).
const STREAM_EXTRA = [];
const STREAM_TTL = 3 * 3600 * 1000;            // links stay valid for hours; reuse them
const streamCache = new Map();                 // "id|mode" -> { url, t }
const streamInflight = new Map();              // "id|mode" -> Promise
const streamFormat = (mode) => (mode === 'audio' ? '140/bestaudio[ext=m4a]/bestaudio' : '22/18/best[ext=mp4]/best');

const STREAM_FAIL = 'เล่นคลิปไม่ได้ ลองอัปเดต yt-dlp ในหน้าดาวน์โหลด แต่ยังดาวน์โหลดได้ตามปกติ';
const firstUrl = (r) => r.out.split('\n').map((x) => x.trim()).find((x) => x.startsWith('http'));
let ytdlpUpdated = false;

/** Resolves a playable link: cached links return at once, a lookup already running is shared.
 *  Tries the normal lookup first, then other YouTube clients, then (video mode) sound only,
 *  and as a last resort updates yt-dlp once and tries again. */
function streamUrl(id, mode = 'video') {
  const key = id + '|' + mode;
  const hit = streamCache.get(key);
  if (hit && Date.now() - hit.t < STREAM_TTL) return Promise.resolve({ url: hit.url, ms: 0, cached: true, audioOnly: hit.audioOnly });
  if (streamInflight.has(key)) return streamInflight.get(key);
  const page = 'https://www.youtube.com/watch?v=' + id;
  const clients = (c) => ['--extractor-args', 'youtube:player_client=' + c];
  const attempts = [
    { args: ['-f', streamFormat(mode), ...STREAM_EXTRA], timeout: 60000 },
    { args: ['-f', streamFormat(mode), ...clients('tv,android_vr')], timeout: 45000 },
    { args: ['-f', streamFormat(mode), ...clients('ios,mweb')], timeout: 45000 },
  ];
  if (mode === 'video') attempts.push({ args: ['-f', streamFormat('audio'), ...clients('tv,android_vr,web')], timeout: 45000, audioOnly: true });
  const p = (async () => {
    const t0 = Date.now();
    let lastErr = '';
    for (let round = 0; round < 2; round++) {
      for (const at of attempts) {
        const r = await runYtdlp(['-g', ...at.args, page], { timeout: at.timeout });
        const url = firstUrl(r);
        if (url) {
          streamCache.set(key, { url, t: Date.now(), audioOnly: !!at.audioOnly });
          return { url, ms: Date.now() - t0, cached: false, audioOnly: !!at.audioOnly };
        }
        lastErr = (r.err.trim().split('\n').pop() || '').replace(/^ERROR:\s*/, '').slice(0, 140) || lastErr;
      }
      if (round === 0 && !ytdlpUpdated) {
        ytdlpUpdated = true;
        const u = await runYtdlp(['-U'], { timeout: 120000 });
        if (u.code !== 0) break;
      } else break;
    }
    return { error: STREAM_FAIL + (lastErr ? '\n(' + lastErr + ')' : '') };
  })().finally(() => streamInflight.delete(key));
  streamInflight.set(key, p);
  return p;
}

// ---- downloads -----------------------------------------------------------------------------------
const jobs = new Map();
let jobSeq = 0;
const pub = (j) => ({ local: !!j.local, id: j.id, vid: j.vid, title: j.title, thumb: j.thumb, kind: j.kind, label: j.label, state: j.state, pct: j.pct, speed: j.speed, file: !!j.file, error: j.error, size: j.size });
const push = () => win?.webContents.send('jobs', [...jobs.values()].map(pub));

function startJob(j) {
  const dir = state.downloadDir;
  try { fs.mkdirSync(dir, { recursive: true }); } catch { /* ignore */ }
  j.state = 'downloading'; j.pct = 0; j.speed = ''; j.error = ''; j.file = '';
  const args = [
    '--newline', '--progress', '--windows-filenames', '--no-mtime',
    '--progress-template', 'download:DL|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s',
    '--print', 'after_move:FILE|%(filepath)s',
    '-o', path.join(dir, '%(title).120B.%(ext)s'),
  ];
  if (j.kind === 'mp3') args.push('-f', 'bestaudio/best', '-x', '--audio-format', 'mp3', '--audio-quality', '0');
  else {
    const q = j.quality || 1080;
    args.push('-f', `bv*[height<=${q}]+ba/b[height<=${q}]/b`, '--merge-output-format', 'mp4');
  }
  args.push('https://www.youtube.com/watch?v=' + j.vid);
  let lastErr = '';
  const p = spawn(YTDLP, [...COMMON(), ...args], { windowsHide: true });
  j.proc = p;
  let buf = '';
  const onLine = (line) => {
    if (line.startsWith('download:DL|') || line.startsWith('DL|')) {
      const [, got, tot, est, spd] = line.replace('download:', '').split('|');
      const total = Number(tot) || Number(est) || 0;
      if (total) j.pct = Math.min(99, Math.floor((Number(got) / total) * 100));
      j.speed = Number(spd) ? (Number(spd) / 1048576).toFixed(1) + ' MB/s' : '';
      j.size = total;
    } else if (line.startsWith('FILE|')) j.file = line.slice(5);
    else if (/^\[(Merger|ExtractAudio|VideoConvertor|FFmpeg)/.test(line)) { j.state = 'converting'; j.pct = 100; }
    else if (/^ERROR/.test(line)) lastErr = line;
  };
  p.stdout.on('data', (d) => {
    buf += d.toString('utf8');
    let i;
    while ((i = buf.indexOf('\n')) >= 0) { onLine(buf.slice(0, i).trim()); buf = buf.slice(i + 1); }
    push();
  });
  p.stderr.on('data', (d) => { const s = d.toString('utf8'); if (/ERROR/.test(s)) lastErr = s.trim().split('\n').pop(); });
  p.on('error', (e) => { j.state = 'failed'; j.error = String(e.message || e); push(); });
  p.on('close', (code) => {
    j.proc = null;
    if (j.state === 'cancelled') { jobs.delete(j.id); }
    else if (code === 0 && j.file) { j.state = 'done'; j.pct = 100; j.speed = ''; if (!j.size) { try { j.size = fs.statSync(j.file).size; } catch { /* ignore */ } } }
    else { j.state = 'failed'; j.error = (lastErr || 'ดาวน์โหลดไม่สำเร็จ').replace(/^ERROR:\s*/, '').slice(0, 160); }
    push();
  });
  push();
}

// ---- convert local videos to MP3 (ffmpeg) -------------------------------------------------------
const toSec = (t) => { const m = /(\d+):(\d+):(\d+(?:\.\d+)?)/.exec(t || ''); return m ? (+m[1]) * 3600 + (+m[2]) * 60 + parseFloat(m[3]) : 0; };
function uniquePath(dir, stem, ext) {
  let p = path.join(dir, stem + ext), n = 1;
  while (fs.existsSync(p)) p = path.join(dir, `${stem} (${n++})${ext}`);
  return p;
}
function startConvert(j) {
  const dir = state.downloadDir;
  try { fs.mkdirSync(dir, { recursive: true }); } catch { /* ignore */ }
  j.state = 'converting'; j.pct = 0; j.speed = ''; j.error = ''; j.file = '';
  const stem = path.basename(j.src, path.extname(j.src)).replace(/[\\/:*?"<>|]/g, '_').slice(0, 120) || 'audio';
  const out = uniquePath(dir, stem, '.mp3');
  const args = ['-y', '-hide_banner', '-nostdin', '-i', j.src, '-vn', '-map', '0:a:0', '-c:a', 'libmp3lame', '-b:a', j.kbps + 'k', '-map_metadata', '0', '-id3v2_version', '3', out];
  const p = spawn(exe('ffmpeg'), args, { windowsHide: true });
  j.proc = p;
  let dur = 0, tail = '';
  p.stderr.on('data', (d) => {
    const s = d.toString('utf8');
    tail = (tail + s).slice(-600);
    if (!dur) { const m = /Duration:\s*(\d+:\d+:\d+(?:\.\d+)?)/.exec(s); if (m) dur = toSec(m[1]); }
    const t = [...s.matchAll(/time=(\d+:\d+:\d+(?:\.\d+)?)/g)].pop();
    if (t && dur) { j.pct = Math.min(99, Math.floor((toSec(t[1]) / dur) * 100)); push(); }
  });
  p.on('error', (e) => { j.state = 'failed'; j.error = String(e.message || e); push(); });
  p.on('close', (code) => {
    j.proc = null;
    if (j.state === 'cancelled') { try { fs.unlinkSync(out); } catch { /* ignore */ } jobs.delete(j.id); }
    else if (code === 0 && fs.existsSync(out)) { j.state = 'done'; j.pct = 100; j.file = out; try { j.size = fs.statSync(out).size; } catch { /* ignore */ } }
    else {
      try { fs.unlinkSync(out); } catch { /* ignore */ }
      j.state = 'failed';
      j.error = /matches no streams|does not contain any stream/i.test(tail) ? 'ไฟล์นี้ไม่มีเสียง' : (tail.trim().split('\n').pop() || 'แปลงไม่สำเร็จ').slice(0, 160);
    }
    push();
  });
  push();
}

// ---- updates ----------------------------------------------------------------------------------------
let updateInfo = null;
async function checkUpdate() {
  try {
    const res = await fetch(SERVER + '/api/update/win', { headers: appHeaders(), signal: AbortSignal.timeout(20000) });
    if (!res.ok) return { available: false };
    const j = await res.json();
    if (Number(j.versionCode) > VERSION_CODE) {
      updateInfo = j;
      return { available: true, name: j.versionName, notes: j.notes || '', mandatory: !!j.mandatory, size: j.size || 0 };
    }
  } catch { return { available: false, failed: true }; }
  return { available: false };
}
async function installUpdate() {
  const file = path.join(app.getPath('temp'), 'DownloadDer-Setup.exe');
  try {
    const res = await fetch(SERVER + '/api/update/win/apk', { headers: appHeaders() });
    if (!res.ok) return { error: 'HTTP ' + res.status };
    const total = Number(res.headers.get('content-length')) || updateInfo?.size || 0;
    const out = fs.createWriteStream(file);
    let done = 0, last = -1;
    for await (const chunk of res.body) {
      out.write(chunk); done += chunk.length;
      const pct = total ? Math.floor((done * 100) / total) : 0;
      if (pct !== last) { last = pct; win?.webContents.send('update:progress', { pct, done }); }
    }
    await new Promise((r) => out.end(r));
    if (total && done !== total) return { error: 'ดาวน์โหลดไม่ครบ' };
  } catch (e) { return { error: String(e.message || e) }; }
  spawn(file, ['/S'], { detached: true, stdio: 'ignore' }).unref();   // silent per-user install, relaunches the app
  setTimeout(() => app.quit(), 500);
  return { ok: true };
}

// ---- window / IPC --------------------------------------------------------------------------------------
let win;
let pendingCode = null;
function createWindow() {
  win = new BrowserWindow({
    width: 1280, height: 800, minWidth: 980, minHeight: 640,
    backgroundColor: '#0B0B12', title: 'ดาวน์โหลดเด้อ', autoHideMenuBar: true,
    titleBarStyle: 'hidden',
    titleBarOverlay: { color: '#08080D', symbolColor: '#9A9AA6', height: 36 },
    icon: path.join(__dirname, 'build', 'icon.png'),
    show: !SMOKE,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false, sandbox: true },
  });
  win.webContents.setWindowOpenHandler(({ url }) => { if (/^https:/.test(url)) shell.openExternal(url); return { action: 'deny' }; });
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.loadFile(path.join(__dirname, 'renderer', 'index.html'));
  win.webContents.on('did-finish-load', () => { if (pendingCode) { win.webContents.send('activate-code', pendingCode); pendingCode = null; } });
}

function handleProtocol(argv) {
  const u = (argv || []).find((a) => String(a).startsWith('ddoe://'));
  if (!u) return;
  try {
    const url = new URL(u);
    const t = url.searchParams.get('t');
    if (!t) return;
    const channel = url.host === 'addon' ? 'addon-code' : 'activate-code';
    if (win && !win.webContents.isLoading()) win.webContents.send(channel, t); else pendingCode = t;
  } catch { /* ignore */ }
}

function registerIpc() {
  ipcMain.handle('state', () => ({
    licensed: licensed(), version: VERSION, downloadDir: state.downloadDir,
    account: state.account ? { username: state.account.username, name: state.account.name } : null,
    historyCount: history.count(),
    addons: [...unlockedAddons()],
  }));
  ipcMain.handle('license:activate', (_e, code, name) => activate(code, name));
  ipcMain.handle('search', async (_e, q) => { try { return await search(q); } catch (e) { return { items: [], error: String(e.message || e) }; } });
  ipcMain.handle('stream', (_e, id, mode) => streamUrl(String(id), mode === 'audio' ? 'audio' : 'video'));
  // Resolve links in the background before the user presses play (at most 2 lookups at a time).
  ipcMain.handle('stream:prefetch', (_e, ids, mode) => {
    for (const id of (Array.isArray(ids) ? ids : []).slice(0, 2)) {
      if (/^[A-Za-z0-9_-]{11}$/.test(id) && streamInflight.size < 2) streamUrl(id, mode === 'audio' ? 'audio' : 'video').catch(() => {});
    }
  });
  ipcMain.handle('download:start', (_e, v, kind, quality) => {
    if (!licensed() || !v || !/^[A-Za-z0-9_-]{11}$/.test(v.id)) return { error: 'ไม่ได้รับอนุญาต' };
    const j = { id: ++jobSeq, vid: v.id, title: String(v.title || v.id).slice(0, 200), thumb: thumbOf(v.id), kind: kind === 'mp3' ? 'mp3' : 'mp4', quality: Number(quality) || 1080, state: 'queued', pct: 0 };
    j.label = j.kind === 'mp3' ? 'MP3' : `MP4 ${j.quality}p`;
    jobs.set(j.id, j);
    startJob(j);
    return { id: j.id };
  });
  ipcMain.handle('addon:redeem', (_e, code) => redeemAddon(code));
  ipcMain.handle('convert:local', async (_e, kbps) => {
    if (!licensed()) return { error: 'ไม่ได้รับอนุญาต' };
    if (!unlockedAddons().has('mp3_convert')) return { error: 'ฟังก์ชันนี้เป็นส่วนเสริม ปลดล็อกด้วยลิงก์จากผู้ดูแล' };
    const r = await dialog.showOpenDialog(win, {
      title: 'เลือกวีดีโอที่จะแปลงเป็น MP3', properties: ['openFile', 'multiSelections'],
      filters: [{ name: 'วีดีโอ', extensions: ['mp4', 'mkv', 'mov', 'avi', 'webm', 'flv', 'wmv', 'm4v', '3gp', 'ts', 'mpg', 'mpeg'] }, { name: 'ทุกไฟล์', extensions: ['*'] }],
    });
    if (r.canceled || !r.filePaths.length) return { count: 0 };
    const k = [128, 192, 320].includes(Number(kbps)) ? Number(kbps) : 192;
    for (const f of r.filePaths) {
      const j = { id: ++jobSeq, local: true, src: f, title: path.basename(f), thumb: '', kind: 'mp3', kbps: k, label: `MP3 ${k} kbps`, state: 'converting', pct: 0 };
      jobs.set(j.id, j);
      startConvert(j);
    }
    return { count: r.filePaths.length };
  });
  ipcMain.handle('download:list', () => [...jobs.values()].map(pub));
  ipcMain.handle('download:cancel', (_e, id) => { const j = jobs.get(id); if (j?.proc) { j.state = 'cancelled'; j.proc.kill(); } else if (j) { jobs.delete(id); push(); } });
  ipcMain.handle('download:retry', (_e, id) => { const j = jobs.get(id); if (j && !j.proc) { if (j.local) startConvert(j); else startJob(j); } });
  ipcMain.handle('download:remove', (_e, id) => { const j = jobs.get(id); if (j && !j.proc) { jobs.delete(id); push(); } });
  ipcMain.handle('download:open', (_e, id) => { const j = jobs.get(id); if (j?.file && fs.existsSync(j.file)) shell.showItemInFolder(j.file); else shell.openPath(state.downloadDir); });
  ipcMain.handle('folder:open', () => { fs.mkdirSync(state.downloadDir, { recursive: true }); return shell.openPath(state.downloadDir); });
  ipcMain.handle('folder:choose', async () => {
    const r = await dialog.showOpenDialog(win, { properties: ['openDirectory', 'createDirectory'], defaultPath: state.downloadDir });
    if (!r.canceled && r.filePaths[0]) { state.downloadDir = r.filePaths[0]; saveState(); }
    return state.downloadDir;
  });

  ipcMain.handle('history:suggest', (_e, t) => history.suggest(t));
  ipcMain.handle('history:record', (_e, q) => history.record(q));
  ipcMain.handle('history:remove', (_e, q) => history.remove(q));
  ipcMain.handle('history:clear', () => history.clear());

  ipcMain.handle('account:register', (_e, u, p, n) => authCall('/api/account/register', { name: String(n || '').trim() }, String(u).trim(), String(p)));
  ipcMain.handle('account:login', (_e, u, p) => authCall('/api/account/login', {}, String(u).trim(), String(p)));
  ipcMain.handle('account:reset', (_e, u, code, p) => authCall('/api/account/reset', { code: String(code).trim() }, String(u).trim(), String(p)));
  ipcMain.handle('account:logout', async () => {
    try { await accountPost('/api/account/logout', {}); } catch { /* offline */ }
    state.account = null; saveState(); history.onLogout();
    return { ok: true };
  });
  ipcMain.handle('account:password', async (_e, oldPass, newPass) => {
    const u = state.account?.username;
    if (!u) return { error: 'ยังไม่ได้เข้าสู่ระบบ' };
    if (String(newPass).length < 6) return { error: 'รหัสผ่านใหม่อย่างน้อย 6 ตัวอักษร' };
    try {
      const r = await accountPost('/api/account/password', { key: await deriveKey(String(oldPass), u), newKey: await deriveKey(String(newPass), u) });
      return r._status === 200 ? { ok: true } : failMsg(r);
    } catch { return OFFLINE; }
  });
  ipcMain.handle('account:delete', async (_e, pass) => {
    const u = state.account?.username;
    if (!u) return { error: 'ยังไม่ได้เข้าสู่ระบบ' };
    try {
      const r = await accountPost('/api/account/delete', { key: await deriveKey(String(pass), u) });
      if (r._status !== 200) return failMsg(r);
      state.account = null; saveState(); history.onLogout();
      return { ok: true };
    } catch { return OFFLINE; }
  });

  ipcMain.handle('update:check', () => checkUpdate());
  ipcMain.handle('update:install', () => installUpdate());
  ipcMain.handle('ytdlp:update', async () => {
    const r = await runYtdlp(['-U'], { timeout: 120000 });
    const text = (r.out + r.err).trim().split('\n').pop() || '';
    return { ok: r.code === 0, message: text.replace(/^ERROR:\s*/, '') };
  });
}

// How long does it take to get a playable link, and which yt-dlp client options are fastest? (CI only)
async function benchmark(ver) {
  const out = [];
  const t0 = Date.now();
  await ver(YTDLP, ['--version']);
  out.push({ name: 'yt-dlp --version (cold start)', ms: Date.now() - t0 });
  const variants = [
    ['default #1', []], ['default #2 (warm)', []],
    ['skip webpage', ['--extractor-args', 'youtube:player_skip=webpage']],
    ['client tv', ['--extractor-args', 'youtube:player_client=tv']],
    ['client android_vr', ['--extractor-args', 'youtube:player_client=android_vr']],
    ['client ios', ['--extractor-args', 'youtube:player_client=ios']],
    ['client mweb', ['--extractor-args', 'youtube:player_client=mweb']],
    ['client web_safari', ['--extractor-args', 'youtube:player_client=web_safari']],
  ];
  for (const mode of ['video', 'audio']) {
    for (const [name, extra] of variants) {
      const t = Date.now();
      const r = await runYtdlp(['-g', '-f', streamFormat(mode), ...extra, 'https://www.youtube.com/watch?v=jNQXAC9IVRw'], { timeout: 90000 });
      const url = r.out.split('\n').map((x) => x.trim()).find((x) => x.startsWith('http'));
      const itag = url ? (/[?&]itag=(\d+)/.exec(url) || [])[1] : null;
      out.push({ name: mode + ': ' + name, ms: Date.now() - t, ok: !!url, itag: itag || '', err: url ? '' : (r.err || '').trim().split('\n').pop().slice(0, 120) });
    }
  }
  return out;
}

// ---- smoke test (CI): the packaged app starts, tools run, the page loads -------------------------------
async function smoke() {
  const result = {};
  const ver = (bin, args) => new Promise((r) => {
    const p = spawn(bin, args, { windowsHide: true });
    let o = '';
    p.stdout.on('data', (d) => { o += d; });
    p.on('error', (e) => r('ERR ' + e.message));
    p.on('close', () => r(o.split('\n')[0].trim()));
  });
  result.ytdlp = await ver(YTDLP, ['--version']);
  result.ffmpeg = await ver(exe('ffmpeg'), ['-version']);
  result.deno = await ver(DENO, ['--version']);
  await new Promise((r) => (win.webContents.isLoading() ? win.webContents.once('did-finish-load', r) : r()));
  result.page = await win.webContents.executeJavaScript('document.title + "|" + (typeof window.api) + "|" + !!document.getElementById("gate")');
  result.version = VERSION + ' (' + VERSION_CODE + ')';
  // Informational only (YouTube may block CI datacenter IPs): does a search work from here?
  try { const r = await search('test'); result.search = r.items.length + ' results' + (r.error ? ' / ' + r.error : ''); } catch (e) { result.search = 'ERR ' + e.message; }
  if (process.env.DDOE_BENCH) result.bench = await benchmark(ver);
  const line = 'SMOKE ' + JSON.stringify(result);
  console.log(line);
  if (process.env.DDOE_SMOKE_OUT) { try { fs.writeFileSync(process.env.DDOE_SMOKE_OUT, line); } catch { /* ignore */ } }
  const ok = result.ytdlp && !result.ytdlp.startsWith('ERR') && result.ffmpeg.startsWith('ffmpeg') && result.deno.startsWith('deno') && result.page.endsWith('|object|true');
  app.exit(ok ? 0 : 1);
}

if (!app.requestSingleInstanceLock() && !SMOKE) {
  app.quit();
} else {
  app.on('second-instance', (_e, argv) => {
    handleProtocol(argv);
    if (win) { if (win.isMinimized()) win.restore(); win.focus(); }
  });
  app.whenReady().then(() => {
    Menu.setApplicationMenu(null);
    loadState();
    history = createHistory(app.getPath('userData'), remote);
    registerIpc();
    if (app.isPackaged) app.setAsDefaultProtocolClient('ddoe');
    handleProtocol(process.argv);
    createWindow();
    if (SMOKE) { smoke().catch((e) => { console.log('SMOKE FAIL ' + e); app.exit(1); }); return; }
    setTimeout(checkRevoked, 3000);
    setTimeout(() => syncAddons().then(() => win?.webContents.send('addons-changed')), 3500);
    if (state.account) setTimeout(() => history.sync().catch(() => {}), 4000);
  });
  app.on('window-all-closed', () => app.quit());
}
