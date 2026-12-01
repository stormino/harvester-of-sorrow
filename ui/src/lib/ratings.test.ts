import { describe, expect, it } from 'vitest';
import { compactCount, isFresh, otherScores, pollAfter, ratingKeys, ratingLabel } from './ratings';

describe('ratingKeys', () => {
  it('keeps TMDB titles only, once, sorted', () => {
    expect(ratingKeys(['TV:1399', 'MOVIE:603', null, 'MOVIE:the matrix:1999', 'TV:1399', undefined, 'MOVIE:12']))
      .toEqual(['MOVIE:12', 'MOVIE:603', 'TV:1399']);
  });
});

describe('ratings', () => {
  it('is fresh from 60%', () => {
    expect(isFresh(60)).toBe(true);
    expect(isFresh(59)).toBe(false);
  });
  it('labels what it has', () => {
    expect(ratingLabel({ tomatometer: 83, audience: 85 })).toBe('Rotten Tomatoes: 83% critics, 85% audience');
    expect(ratingLabel({ tomatometer: 40 })).toBe('Rotten Tomatoes: 40% critics');
    expect(ratingLabel({ audience: 70 })).toBe('Rotten Tomatoes: 70% audience');
  });
  it('polls while titles are pending, for a minute at most', () => {
    expect(pollAfter(3, 0)).toBe(3000);
    expect(pollAfter(0, 0)).toBe(false);
    expect(pollAfter(3, 20)).toBe(false);
  });
});

describe('other scores', () => {
  it('writes each site in its own scale', () => {
    expect(otherScores({ imdb: 87, imdbVotes: 2297342, metacritic: 73, letterboxd: 84, tomatometer: 83 })).toEqual([
      { site: 'IMDb', value: '8.7', label: 'IMDb 8.7/10 (2.3M votes)' },
      { site: 'Metacritic', value: '73', label: 'Metascore 73/100' },
      { site: 'Letterboxd', value: '4.2', label: 'Letterboxd 4.2/5' },
    ]);
    expect(otherScores({ tomatometer: 83 })).toEqual([]);
    expect(otherScores(undefined)).toEqual([]);
  });
  it('counts votes compactly', () => {
    expect(compactCount(950)).toBe('950');
    expect(compactCount(680460)).toBe('680K');
    expect(compactCount(1000000)).toBe('1M');
    expect(compactCount(12500000)).toBe('13M');
  });
});
