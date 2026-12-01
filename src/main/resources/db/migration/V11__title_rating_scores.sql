-- More of what MDBList knows per title (all scores 0..100). Old rows only have the Rotten Tomatoes scores,
-- so they are marked old to be asked again (MDBList answers up to 200 titles per request).
ALTER TABLE title_rating ADD COLUMN imdb INTEGER;          -- IMDb x10
ALTER TABLE title_rating ADD COLUMN imdb_votes INTEGER;
ALTER TABLE title_rating ADD COLUMN metacritic INTEGER;
ALTER TABLE title_rating ADD COLUMN letterboxd INTEGER;    -- Letterboxd x20
ALTER TABLE title_rating ADD COLUMN score INTEGER;         -- MDBList's combined score
ALTER TABLE title_rating ADD COLUMN age_rating INTEGER;
ALTER TABLE title_rating ADD COLUMN awards TEXT;
UPDATE title_rating SET fetched_at = '2000-01-01T00:00';
