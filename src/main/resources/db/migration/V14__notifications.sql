-- Push notifications (ntfy): each user's choices, and what is waiting to be sent (batched each minute, held in quiet hours).
CREATE TABLE notify_settings (
    user_name   TEXT PRIMARY KEY,
    topic       TEXT NOT NULL,          -- random, so only who knows it can subscribe
    enabled     INTEGER NOT NULL DEFAULT 0,
    events      TEXT NOT NULL,          -- comma-separated Notice.Kind names
    quiet_from  TEXT,                   -- "23:00": with quiet_to, nothing is sent in between (held until then)
    quiet_to    TEXT
);

CREATE TABLE notify_pending (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    user_name   TEXT NOT NULL,
    kind        TEXT NOT NULL,
    title       TEXT NOT NULL,
    body        TEXT,
    image       TEXT,
    link        TEXT,
    at          TEXT NOT NULL
);
CREATE INDEX notify_pending_user ON notify_pending (user_name);
