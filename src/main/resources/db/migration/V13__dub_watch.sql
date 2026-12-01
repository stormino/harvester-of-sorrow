-- Episodes of monitored shows on disk without audio in the default language, checked until the source has it
-- (then downloaded again to replace the file).
CREATE TABLE dub_watch (
    show_id     TEXT NOT NULL,
    season      INTEGER NOT NULL,
    episode     INTEGER NOT NULL,
    path        TEXT NOT NULL,      -- the file without the language
    language    TEXT NOT NULL,      -- the one waited for, e.g. "it"
    first_seen  TEXT NOT NULL,
    task_id     TEXT,               -- the download replacing it, while it runs
    task_path   TEXT,               -- where that download writes
    attempts    INTEGER NOT NULL DEFAULT 0,
    gave_up     INTEGER NOT NULL DEFAULT 0,   -- downloads kept coming without the language: left as it is
    PRIMARY KEY (show_id, season, episode)
);
