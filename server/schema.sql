CREATE TABLE IF NOT EXISTS invites (
  token TEXT PRIMARY KEY,
  note TEXT,
  created INTEGER NOT NULL,
  expires INTEGER NOT NULL,
  downloads INTEGER NOT NULL DEFAULT 0,
  device TEXT,
  model TEXT,
  activated INTEGER,
  revoked INTEGER NOT NULL DEFAULT 0
);

-- Add-on unlock links (one device per link). addons = comma-separated ids.
CREATE TABLE IF NOT EXISTS addons (
  token TEXT PRIMARY KEY,
  addons TEXT NOT NULL,
  note TEXT,
  created INTEGER NOT NULL,
  expires INTEGER NOT NULL,
  device TEXT,
  model TEXT,
  activated INTEGER,
  revoked INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS addons_device ON addons(device);

-- Referral program. A guest's referral link is an ordinary invite row plus one row here.
-- status: new -> approved | rejected. "Qualified" = friend used the app for 2+ days after activating
-- (last_seen - activated >= 2 days); only the main (admin) app can approve.
CREATE TABLE IF NOT EXISTS referrals (
  token TEXT PRIMARY KEY,
  referrer TEXT NOT NULL,
  referee TEXT,
  activated INTEGER,
  last_seen INTEGER,
  status TEXT NOT NULL DEFAULT 'new',
  decided INTEGER
);
CREATE INDEX IF NOT EXISTS referrals_referrer ON referrals(referrer);
CREATE INDEX IF NOT EXISTS referrals_referee ON referrals(referee);

-- Every credit movement. Balance = SUM(delta) of this table - non-rejected withdrawals.
CREATE TABLE IF NOT EXISTS credit_ledger (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  device TEXT NOT NULL,
  delta INTEGER NOT NULL,
  token TEXT NOT NULL,
  level INTEGER NOT NULL,
  created INTEGER NOT NULL,
  UNIQUE (token, level)
);
CREATE INDEX IF NOT EXISTS ledger_device ON credit_ledger(device);

CREATE TABLE IF NOT EXISTS withdrawals (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  device TEXT NOT NULL,
  amount INTEGER NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  created INTEGER NOT NULL,
  decided INTEGER
);
CREATE INDEX IF NOT EXISTS withdrawals_device ON withdrawals(device);

-- Names. label = what the referrer called the friend (typed, or a random name when left empty);
-- friend_name = what the friend typed when activating (optional). Shown name = friend_name || label.
-- Separate table (not ALTER) so this file stays safe to re-run on every deploy.
CREATE TABLE IF NOT EXISTS ref_names (
  token TEXT PRIMARY KEY,
  label TEXT,
  label_auto INTEGER NOT NULL DEFAULT 0,
  friend_name TEXT
);

-- User accounts (optional) + synced search history.
-- The app derives a 32-byte key from the password with PBKDF2 and sends only that key; the server
-- stores sha256(salt|key), so it never sees the password and needs no slow hashing (free-plan CPU limit).
CREATE TABLE IF NOT EXISTS accounts (
  id TEXT PRIMARY KEY,
  username TEXT NOT NULL,
  display_name TEXT,
  salt TEXT NOT NULL,
  hash TEXT NOT NULL,
  created INTEGER NOT NULL,
  last_login INTEGER,
  reset_hash TEXT,
  reset_exp INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS accounts_username ON accounts(username);

CREATE TABLE IF NOT EXISTS sessions (
  token_hash TEXT PRIMARY KEY,
  account_id TEXT NOT NULL,
  created INTEGER NOT NULL,
  last_used INTEGER NOT NULL,
  device TEXT
);
CREATE INDEX IF NOT EXISTS sessions_account ON sessions(account_id, last_used);

-- One row per keyword per account: q = normalised key, shown = how it was last typed, cnt = times searched.
CREATE TABLE IF NOT EXISTS search_history (
  account_id TEXT NOT NULL,
  q TEXT NOT NULL,
  shown TEXT NOT NULL,
  cnt INTEGER NOT NULL DEFAULT 1,
  last_used INTEGER NOT NULL,
  PRIMARY KEY (account_id, q)
);
CREATE INDEX IF NOT EXISTS history_rank ON search_history(account_id, cnt DESC, last_used DESC);

-- Failed logins / reset attempts / registrations, for rate limiting (k = "u:<name>", "ip:<ip>", "r:<name>", "reg:<ip>").
CREATE TABLE IF NOT EXISTS login_attempts (
  k TEXT NOT NULL,
  ts INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS login_attempts_k ON login_attempts(k, ts);

-- GPS tags + trips ("Noad"): points the owner tagged and routes recorded by the owner's own phones.
CREATE TABLE IF NOT EXISTS gps_tags (
  id TEXT PRIMARY KEY,
  device TEXT,
  t INTEGER NOT NULL,
  lat REAL NOT NULL, lng REAL NOT NULL, acc REAL, alt REAL,
  name TEXT, note TEXT, color TEXT,
  created INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS gps_tags_t ON gps_tags(t);

CREATE TABLE IF NOT EXISTS gps_trips (
  id TEXT PRIMARY KEY,
  device TEXT,
  name TEXT,
  started INTEGER NOT NULL,
  ended INTEGER,
  last_t INTEGER, last_lat REAL, last_lng REAL, last_acc REAL, last_batt INTEGER,
  distance REAL NOT NULL DEFAULT 0,
  points INTEGER NOT NULL DEFAULT 0,
  live INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS gps_trips_started ON gps_trips(started);

CREATE TABLE IF NOT EXISTS gps_points (
  trip TEXT NOT NULL,
  t INTEGER NOT NULL,
  lat REAL NOT NULL, lng REAL NOT NULL, acc REAL, alt REAL, speed REAL,
  PRIMARY KEY (trip, t)
);

-- Logins of the GPS web app: revocable tokens (only the hash is stored), created from the phone app.
CREATE TABLE IF NOT EXISTS gps_web_tokens (
  token_hash TEXT PRIMARY KEY,
  created INTEGER NOT NULL,
  expires INTEGER NOT NULL,
  label TEXT
);

-- Geofences defined in the GPS app, and the enter / exit events it detected.
CREATE TABLE IF NOT EXISTS gps_fences (
  id TEXT PRIMARY KEY,
  device TEXT,
  name TEXT,
  lat REAL NOT NULL, lng REAL NOT NULL, radius REAL NOT NULL,
  color TEXT,
  on_enter INTEGER NOT NULL DEFAULT 1,
  on_exit INTEGER NOT NULL DEFAULT 1,
  active INTEGER NOT NULL DEFAULT 1,
  created INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS gps_fence_events (
  id TEXT PRIMARY KEY,
  fence TEXT NOT NULL,
  name TEXT,
  kind TEXT NOT NULL,
  t INTEGER NOT NULL,
  lat REAL, lng REAL,
  device TEXT
);
CREATE INDEX IF NOT EXISTS gps_fence_events_t ON gps_fence_events(t);

-- "Find my device": phones that switched the feature on in the Noad app, their last position and a pending "ring" request.
CREATE TABLE IF NOT EXISTS gps_devices (
  id TEXT PRIMARY KEY,
  name TEXT,
  last_t INTEGER, lat REAL, lng REAL, acc REAL, batt INTEGER,
  seen INTEGER NOT NULL,
  ring_req INTEGER NOT NULL DEFAULT 0
);
