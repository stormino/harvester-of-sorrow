import type { TitleRating } from '../api/types';
import { isFresh, ratingLabel } from '../lib/ratings';
import s from './Tomato.module.css';

/** A tomato (fresh) or a splat (rotten): generic shapes, not Rotten Tomatoes' artwork. */
function Mark({ fresh, size }: { fresh: boolean; size: number }) {
  return fresh
    ? (
      <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden className={s.fresh}>
        <circle cx="12" cy="14" r="8.5" fill="currentColor" />
        <path d="M12 6.5c-1.6-2.2-4-2.6-5.5-2 1.3.6 2.3 1.6 2.6 2.8-1.7-.3-3.2.2-4.1 1.2 2.1.3 4.4.3 7-.4 2.6.7 4.9.7 7 .4-.9-1-2.4-1.5-4.1-1.2.3-1.2 1.3-2.2 2.6-2.8-1.5-.6-3.9-.2-5.5 2z" fill="var(--rt-leaf, #3d8b2f)" />
      </svg>
    )
    : (
      <svg width={size} height={size} viewBox="0 0 24 24" aria-hidden className={s.rotten}>
        <path d="M12 3.5l1.6 4.2 3.9-2.3-1.1 4.4 4.5.6-3.7 2.6 3.3 3.1-4.5-.1.6 4.5-3.5-2.9-1.1 4.4-1.6-4.2-3.4 3 .5-4.5-4.5.3 3.2-3.2-3.8-2.5 4.5-.7-1.2-4.4 4 2.2z" fill="currentColor" />
      </svg>
    );
}

/**
 * The Tomatometer ("🍅 83%"), or the audience score when critics have none. {@code full} shows both,
 * labelled. {@code onDark} keeps bright colours on the dark overlays of the For you cards.
 */
export function Tomato({ rating, size = 12, full, onDark, className }: {
  rating: TitleRating | undefined; size?: number; full?: boolean; onDark?: boolean; className?: string;
}) {
  if (!rating || (rating.tomatometer == null && rating.audience == null)) return null;
  const label = ratingLabel(rating);
  const cls = `${s.tomato} ${onDark ? s.onDark : ''} ${className ?? ''}`;
  if (full) {
    return (
      <span className={cls} title={label} aria-label={label} data-testid="tomato">
        {rating.tomatometer != null && (
          <span className={s.part}><Mark fresh={isFresh(rating.tomatometer)} size={size} />{rating.tomatometer}%</span>
        )}
        {rating.audience != null && (
          <span className={`${s.part} ${s.audience}`}>{rating.audience}% audience</span>
        )}
      </span>
    );
  }
  const score = rating.tomatometer ?? rating.audience!;
  return (
    <span className={cls} title={label} aria-label={label} data-testid="tomato">
      <span className={s.part}>
        <Mark fresh={isFresh(score)} size={size} />{score}%{rating.tomatometer == null && <span className={s.audienceMark}>aud.</span>}
      </span>
    </span>
  );
}
