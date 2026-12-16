'use strict';
// Search history kept on this PC and mirrored to the account when signed in.
// Suggestions: keywords searched most often first, then the most recent ones.
const fs = require('fs');
const path = require('path');

const MAX = 500;
const norm = (q) => String(q || '').replace(/\s+/g, ' ').trim().toLowerCase().slice(0, 80);
const shown = (q) => String(q || '').replace(/\s+/g, ' ').trim().slice(0, 80);

module.exports = function createHistory(dir, remote) {
  // remote(path, body) -> Promise<json with _status> or null when not signed in
  const file = path.join(dir, 'search_history.json');
  let owner = '';
  let items = new Map();
  try {
    const o = JSON.parse(fs.readFileSync(file, 'utf8'));
    owner = o.owner || '';
    for (const e of o.items || []) {
      const k = norm(e.q);
      if (k) items.set(k, { q: shown(e.q), n: e.n | 0 || 1, t: +e.t || 0 });
    }
  } catch { /* first run */ }

  const save = () => {
    try { fs.writeFileSync(file, JSON.stringify({ owner, items: [...items.values()] })); } catch { /* ignore */ }
  };
  const trim = () => {
    if (items.size <= MAX) return;
    const drop = [...items.entries()].sort((a, b) => a[1].n - b[1].n || a[1].t - b[1].t).slice(0, items.size - MAX);
    for (const [k] of drop) items.delete(k);
  };
  const fire = (p, body) => { Promise.resolve(remote(p, body)).catch(() => {}); };

  return {
    record(q) {
      const s = shown(q);
      if (!s) return;
      const k = norm(s);
      items.set(k, { q: s, n: (items.get(k)?.n || 0) + 1, t: Date.now() });
      trim(); save();
      fire('/api/history/add', { q: s });
    },
    suggest(typed, limit = 8) {
      const t = norm(typed);
      const ranked = [...items.entries()]
        .filter(([k]) => !t || k.includes(t))
        .sort((a, b) => b[1].n - a[1].n || b[1].t - a[1].t);
      const starts = ranked.filter(([k]) => t && k.startsWith(t));
      const rest = ranked.filter((e) => !starts.includes(e));
      return [...starts, ...rest].slice(0, limit).map(([, v]) => ({ q: v.q, n: v.n, t: v.t }));
    },
    count: () => items.size,
    remove(q) { items.delete(norm(q)); save(); fire('/api/history/remove', { q }); },
    clear() { items.clear(); save(); fire('/api/history/clear', {}); },
    // After sign-in: anonymous history is uploaded, another account's history is dropped.
    async onLogin(username) {
      if (owner && owner !== username) items.clear();
      owner = username; save();
      await this.sync();
    },
    // Signing out removes the account's history from this PC (anonymous history stays).
    onLogout() { if (owner) items.clear(); owner = ''; save(); },
    // Upload local history (server keeps the larger counts) and adopt the server's list.
    async sync() {
      const up = [...items.values()].map((v) => ({ q: v.q, n: v.n, t: v.t }));
      const r = await remote('/api/history/merge', { items: up });
      if (!r || r._status === 401 || !Array.isArray(r.items)) return r ? r._status : 0;
      items = new Map();
      for (const e of r.items) {
        const k = norm(e.q);
        if (k) items.set(k, { q: shown(e.q), n: e.n | 0 || 1, t: +e.t || 0 });
      }
      save();
      return 200;
    },
  };
};
