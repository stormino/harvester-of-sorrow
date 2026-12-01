import type { TitleRating } from '../api/types';
import { otherScores } from '../lib/ratings';
import s from './SiteScores.module.css';

/** IMDb, Metacritic and Letterboxd scores, the suggested age and the awards, for the title panel. */
export function SiteScores({ rating }: { rating: TitleRating | undefined }) {
  const scores = otherScores(rating);
  if (!rating || (!scores.length && rating.ageRating == null && !rating.awards)) return null;
  return (
    <div className={s.wrap} data-testid="site-scores">
      {(scores.length > 0 || rating.ageRating != null) && (
        <div className={s.scores}>
          {scores.map((x) => (
            <span key={x.site} className={s.score} title={x.label} aria-label={x.label}>
              <span className={s.site}>{x.site}</span>
              <strong>{x.value}</strong>
            </span>
          ))}
          {rating.ageRating != null && (
            <span className={s.age} title="Suggested minimum age (Common Sense Media)">{rating.ageRating}+</span>
          )}
        </div>
      )}
      {rating.awards && <p className={s.awards} title={rating.awards}>{rating.awards}</p>}
    </div>
  );
}
