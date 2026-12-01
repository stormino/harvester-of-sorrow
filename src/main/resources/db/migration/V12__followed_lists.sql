-- MDBList lists a user follows: each is a row in For you, and may add its new titles to the watchlist.
CREATE TABLE followed_list (
    user_name       TEXT NOT NULL,
    list_id         INTEGER NOT NULL,   -- MDBList's list id
    name            TEXT NOT NULL,
    owner           TEXT,
    mediatype       TEXT,               -- movie, show, or null for both
    item_count      INTEGER,
    auto_watchlist  INTEGER NOT NULL DEFAULT 0,
    seen            TEXT NOT NULL DEFAULT '[]',  -- JSON array of title keys already on the list ("MOVIE:603")
    added_at        TEXT NOT NULL,
    PRIMARY KEY (user_name, list_id)
);
