import { describe, expect, it } from 'vitest';
import { isFresh, pollAfter, ratingKeys, ratingLabel } from './ratings';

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
