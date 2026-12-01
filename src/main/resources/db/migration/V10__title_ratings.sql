-- Rotten Tomatoes scores from MDBList, per TMDB title. A row with both scores null means MDBList had none
-- (asked again later). fetched_at says when, so old answers are refreshed.
CREATE TABLE title_rating (
    content_type  TEXT NOT NULL,     -- MOVIE or TV
    tmdb_id       INTEGER NOT NULL,
    tomatometer   INTEGER,           -- critics, 0..100
    audience      INTEGER,           -- Popcornmeter, 0..100
    fetched_at    TEXT NOT NULL,
    PRIMARY KEY (content_type, tmdb_id)
);
