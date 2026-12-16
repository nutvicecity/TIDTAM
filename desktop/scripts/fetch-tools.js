'use strict';
// Downloads yt-dlp.exe, ffmpeg.exe and deno.exe into desktop/bin (CI, Windows).
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const BIN = path.join(__dirname, '..', 'bin');
fs.mkdirSync(BIN, { recursive: true });
const TMP = fs.mkdtempSync(path.join(require('os').tmpdir(), 'ddoe-'));

async function get(url, dest) {
  console.log('download', url);
  const res = await fetch(url, { redirect: 'follow' });
  if (!res.ok) throw new Error(`${url} -> HTTP ${res.status}`);
  fs.writeFileSync(dest, Buffer.from(await res.arrayBuffer()));
}
function unzip(zip, dir) {
  fs.mkdirSync(dir, { recursive: true });
  execFileSync('powershell', ['-NoProfile', '-Command', `Expand-Archive -Force -Path '${zip}' -DestinationPath '${dir}'`], { stdio: 'inherit' });
}
function find(dir, name) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) { const r = find(p, name); if (r) return r; } else if (e.name.toLowerCase() === name) return p;
  }
  return null;
}

(async () => {
  // "onedir" build: starts much faster than the single-file exe (which unpacks itself on every launch)
  const yz = path.join(TMP, 'yt-dlp_win.zip');
  await get('https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_win.zip', yz);
  unzip(yz, path.join(TMP, 'yd'));
  const ydExe = find(path.join(TMP, 'yd'), 'yt-dlp.exe');
  if (!ydExe) throw new Error('yt-dlp.exe not found in yt-dlp_win.zip');
  fs.cpSync(path.dirname(ydExe), path.join(BIN, 'yt-dlp'), { recursive: true });

  const ff = path.join(TMP, 'ffmpeg.zip');
  try { await get('https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip', ff); } catch (e) {
    console.log('gyan.dev failed (' + e.message + '), using BtbN builds');
    await get('https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-win64-gpl.zip', ff);
  }
  unzip(ff, path.join(TMP, 'ff'));
  fs.copyFileSync(find(path.join(TMP, 'ff'), 'ffmpeg.exe'), path.join(BIN, 'ffmpeg.exe'));

  // JS runtime yt-dlp needs to solve YouTube's player challenges
  const dn = path.join(TMP, 'deno.zip');
  await get('https://github.com/denoland/deno/releases/latest/download/deno-x86_64-pc-windows-msvc.zip', dn);
  unzip(dn, path.join(TMP, 'dn'));
  fs.copyFileSync(find(path.join(TMP, 'dn'), 'deno.exe'), path.join(BIN, 'deno.exe'));

  for (const f of fs.readdirSync(BIN)) { const st = fs.statSync(path.join(BIN, f)); console.log(f, st.isDirectory() ? '(dir)' : (st.size / 1048576).toFixed(1) + ' MB'); }
})().catch((e) => { console.error(e); process.exit(1); });
