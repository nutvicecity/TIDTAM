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
