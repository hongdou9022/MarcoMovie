-- Single administrator setting shared by all devices. There are no bearer
-- credentials here. A revision change invalidates an in-flight fetch.
CREATE TABLE client_updates (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  revision INTEGER NOT NULL DEFAULT 0,
  provider TEXT NOT NULL DEFAULT 'github' CHECK (provider = 'github'),
  repository TEXT NOT NULL DEFAULT 'hongdou9022/MarcoMovie',
  enabled INTEGER NOT NULL DEFAULT 0 CHECK (enabled IN (0, 1)),
  allow_preview INTEGER NOT NULL DEFAULT 0 CHECK (allow_preview IN (0, 1)),
  interval_hours INTEGER NOT NULL DEFAULT 6 CHECK (interval_hours BETWEEN 1 AND 24),
  proxies TEXT NOT NULL,
  state TEXT NOT NULL DEFAULT 'never',
  last_attempt INTEGER NOT NULL DEFAULT 0,
  last_success INTEGER NOT NULL DEFAULT 0,
  next_check INTEGER NOT NULL DEFAULT 0,
  lease_until INTEGER NOT NULL DEFAULT 0,
  etag TEXT NOT NULL DEFAULT '',
  manifest TEXT NOT NULL DEFAULT '',
  expires_at INTEGER NOT NULL DEFAULT 0,
  serial INTEGER NOT NULL DEFAULT 0,
  history TEXT NOT NULL DEFAULT '{}'
);
INSERT INTO client_updates(id, proxies) VALUES
  (1, '[{"url":"https://gh-proxy.org/","enabled":true},{"url":"https://ghfast.top/","enabled":true}]');
