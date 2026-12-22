-- A database as version 1 of the schema leaves it. Never change this file, add one per version.
CREATE TABLE specs (
  id TEXT PRIMARY KEY NOT NULL,
  kind TEXT NOT NULL,
  json TEXT NOT NULL,
  active_from TEXT NOT NULL,
  active_from_low TEXT,
  updated_at INTEGER NOT NULL
);
CREATE TABLE occurrences (
  spec_id TEXT NOT NULL,
  occurrence TEXT NOT NULL,
  status TEXT NOT NULL,
  started_at INTEGER,
  progress_at INTEGER,
  snoozed_until INTEGER,
  stage INTEGER NOT NULL DEFAULT 0,
  rings_until INTEGER,
  rings_through TEXT,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (spec_id, occurrence)
);
CREATE TABLE outbox (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  spec_id TEXT NOT NULL UNIQUE,
  occurrence TEXT NOT NULL,
  stage INTEGER NOT NULL,
  level TEXT NOT NULL,
  planned_at INTEGER NOT NULL,
  missed INTEGER NOT NULL,
  silent INTEGER NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE registrations (
  identifier TEXT PRIMARY KEY NOT NULL,
  system TEXT NOT NULL,
  spec_id TEXT NOT NULL,
  occurrence TEXT,
  nudge INTEGER NOT NULL,
  at INTEGER NOT NULL,
  local TEXT,
  zone TEXT NOT NULL
);
CREATE TABLE events (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  event_id TEXT NOT NULL UNIQUE,
  dedupe_key TEXT UNIQUE,
  json TEXT NOT NULL
);
CREATE TABLE meta (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL);
INSERT INTO specs VALUES ('plants','reminder','{"actions":[{"completes":true,"id":"done","opensApp":false,"title":"Done"},{"completes":false,"id":"later","opensApp":false,"title":"Remind me later"}],"id":"plants","lockScreen":"full","schedule":{"days":["mon","tue","wed","thu","fri","sat","sun"],"time":"08:00","type":"weekly"},"snoozeMinutes":10,"sound":"default","stages":[{"afterMinutes":0,"level":"quiet","title":"Water the plants"}],"timeZone":"follow-device","vibrate":true}','2026-12-22T07:00',NULL,1797919200000);
INSERT INTO occurrences VALUES ('plants','2026-12-22T08:00','completed',NULL,NULL,NULL,0,NULL,NULL,1797919200000);
INSERT INTO occurrences VALUES ('plants','2026-12-23T08:00','open',1797919200000,1797919200000,NULL,0,1797919200000,'alarm',1797919200000);
INSERT INTO outbox VALUES (1,'plants','2026-12-23T08:00',0,'quiet',1797919200000,0,0,0);
INSERT INTO registrations VALUES ('persistent-alarm|plants','notification','plants','2026-12-23T08:00',0,1797919200000,'2026-12-23T08:00','Europe/Berlin');
INSERT INTO events VALUES (1,'event-1',NULL,'{"eventId":"event-1"}');
INSERT INTO meta VALUES ('registration','failed');
PRAGMA user_version = 1;
