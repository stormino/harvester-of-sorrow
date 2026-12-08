-- Personal API tokens: scripts use them on the API host (API_HOST), where Authelia is not in front.
-- Only a SHA-256 of the token is kept: the token itself is shown once, when it is created.
CREATE TABLE api_token (
    id           TEXT PRIMARY KEY,
    user_name    TEXT NOT NULL,          -- the HoS user (Authelia's Remote-User) the token acts as
    name         TEXT NOT NULL,          -- what it is for ("laptop script")
    token_hash   TEXT NOT NULL UNIQUE,   -- hex SHA-256 of the token
    hint         TEXT NOT NULL,          -- last characters, to tell tokens apart
    created_at   TEXT NOT NULL,
    last_used_at TEXT
);
CREATE INDEX api_token_user ON api_token (user_name);
