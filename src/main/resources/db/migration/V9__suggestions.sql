-- What a user searched for and which titles they opened: signals for the "For you" suggestions.
CREATE TABLE user_activity (
    id            TEXT PRIMARY KEY,
    user_name     TEXT NOT NULL,
    kind          TEXT NOT NULL,   -- SEARCH (query) or OPEN (a title opened from the results)
    query         TEXT,
    content_type  TEXT,
    tmdb_id       INTEGER,
    title         TEXT,
    at            TEXT NOT NULL
);
CREATE INDEX idx_activity_user ON user_activity(user_name, at);

-- What the user said about a suggestion: LIKE (more like this), DISMISS (not interested), SEEN.
CREATE TABLE suggestion_feedback (
    user_name     TEXT NOT NULL,
    content_type  TEXT NOT NULL,
    tmdb_id       INTEGER NOT NULL,
    verdict       TEXT NOT NULL,
    title         TEXT,
    at            TEXT NOT NULL,
    PRIMARY KEY (user_name, content_type, tmdb_id)
);

-- The last computed suggestions per user (JSON), so the tab opens instantly.
CREATE TABLE suggestion_snapshot (
    user_name     TEXT PRIMARY KEY,
    computed_at   TEXT NOT NULL,
    payload       TEXT NOT NULL CHECK (json_valid(payload))
);
