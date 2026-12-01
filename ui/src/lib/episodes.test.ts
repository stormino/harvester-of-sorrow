import { describe, expect, it } from 'vitest';
import { episodeRanges } from './episodes';

describe('episodeRanges', () => {
  it('joins runs of a season', () => {
    expect(episodeRanges(['S01E03', 'S01E01', 'S01E02', 'S01E05', 'S02E01'])).toBe('S01E01–E03, S01E05, S02E01');
    expect(episodeRanges(['S01E07'])).toBe('S01E07');
    expect(episodeRanges([])).toBe('');
  });
});
