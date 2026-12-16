'use strict';
const { contextBridge, ipcRenderer } = require('electron');
const call = (ch, ...a) => ipcRenderer.invoke(ch, ...a);
const on = (ch, cb) => { const f = (_e, d) => cb(d); ipcRenderer.on(ch, f); return () => ipcRenderer.removeListener(ch, f); };

contextBridge.exposeInMainWorld('api', {
  state: () => call('state'),
  activate: (code, name) => call('license:activate', code, name),
  search: (q) => call('search', q),
  stream: (id, mode) => call('stream', id, mode),
  prefetch: (ids, mode) => call('stream:prefetch', ids, mode),
  download: (video, kind, quality) => call('download:start', video, kind, quality),
  jobs: () => call('download:list'),
  redeemAddon: (code) => call('addon:redeem', code),
  convertLocal: (kbps) => call('convert:local', kbps),
  cancel: (id) => call('download:cancel', id),
  retry: (id) => call('download:retry', id),
  remove: (id) => call('download:remove', id),
  openFile: (id) => call('download:open', id),
  openFolder: () => call('folder:open'),
  chooseFolder: () => call('folder:choose'),
  history: {
    suggest: (t) => call('history:suggest', t),
    record: (q) => call('history:record', q),
    remove: (q) => call('history:remove', q),
    clear: () => call('history:clear'),
  },
  account: {
    register: (u, p, n) => call('account:register', u, p, n),
    login: (u, p) => call('account:login', u, p),
    logout: () => call('account:logout'),
    reset: (u, c, p) => call('account:reset', u, c, p),
    password: (o, n) => call('account:password', o, n),
    delete: (p) => call('account:delete', p),
  },
  checkUpdate: (manual) => call('update:check', manual),
  installUpdate: () => call('update:install'),
  updateYtdlp: () => call('ytdlp:update'),
  onJobs: (cb) => on('jobs', cb),
  onUpdateProgress: (cb) => on('update:progress', cb),
  onActivateCode: (cb) => on('activate-code', cb),
  onAddonsChanged: (cb) => on('addons-changed', cb),
  onAddonCode: (cb) => on('addon-code', cb),
  onRevoked: (cb) => on('revoked', cb),
});
