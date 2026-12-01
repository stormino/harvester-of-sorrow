import { useQueries, useQuery } from '@tanstack/react-query';
import { Fragment, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { useSearchParams } from 'react-router';
import { api } from '../api/client';
import { RatingsProvider, useTitleRating } from '../api/ratings';
import { Button } from '../components/Button';
import { AlertIcon, DownloadIcon, RetryIcon, SearchIcon, StarIcon } from '../components/Icons';
import { SearchField } from '../components/Input';
import { Tomato } from '../components/Tomato';
import { band, bestRelease, downloadable, mergeTitles, notYetLabel, xdccAltNames, type TitleGroup } from '../lib/titles';
import { useWatchlist } from '../lib/useWatchlist';
import { LinkDialog, looksLikeLink } from './LinkDialog';
import { SaveButton } from './TitleActions';
import { TitlePanel } from './TitlePanel';
import s from './SearchScreen.module.css';
import base from './Screen.module.css';

type TypeFilter = 'ALL' | 'MOVIE' | 'TV';
const parseType = (t: string | null): TypeFilter => (t === 'MOVIE' || t === 'TV' ? t : 'ALL');

const RECENT_KEY = 'hos-recent-searches';
function readRecent(): string[] {
  try {
    const v = JSON.parse(localStorage.getItem(RECENT_KEY) ?? '[]');
    return Array.isArray(v) ? v.filter((x) => typeof x === 'string').slice(0, 8) : [];
  } catch {
    return [];
  }
}
function pushRecent(q: string): string[] {
  const next = [q, ...readRecent().filter((x) => x.toLowerCase() !== q.toLowerCase())].slice(0, 8);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(next));
  } catch {
    // ignore
  }
  return next;
}

/** One search over every source (VixSrc, RaiPlay, XDCC); results grouped per title. */
export function SearchScreen() {
  // Search, type filter and the open title live in the URL, so back/refresh/links work.
  const [params, setParams] = useSearchParams();
  const q = params.get('q') ?? '';
  const type = parseType(params.get('type'));
  const openKey = params.get('open');
  const [input, setInput] = useState(q);
  const [recent, setRecent] = useState(readRecent);
  // undefined = closed; '' = open without a link; otherwise the link to inspect.
  const [link, setLink] = useState<string | undefined>(undefined);
  const inputRef = useRef<HTMLInputElement>(null);
  const watchlist = useWatchlist();
  const isLink = looksLikeLink(input);

  useEffect(() => setInput(q), [q]);

  // "/" focuses the search box from anywhere on the page.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement;
      if (e.key !== '/' || t.closest('input, textarea, select, [contenteditable]')) return;
      if (document.querySelector('[role="dialog"]')) return;
      e.preventDefault();
      inputRef.current?.focus();
      inputRef.current?.select();
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);

  const streams = useQuery({
    queryKey: ['search', q, 'BOTH'],
    queryFn: () => api.search(q, 'BOTH'),
    enabled: q.trim().length > 0,
    staleTime: 30 * 60_000,
    gcTime: 30 * 60_000,
    retry: false,
  });
  const xdccStatus = useQuery({ queryKey: ['xdcc-status'], queryFn: api.xdccStatus, staleTime: 60_000 });
  const xdccEnabled = q.trim().length >= 3 && !!xdccStatus.data?.available;
  const xdcc = useQuery({
    queryKey: ['xdcc-search', q],
    queryFn: () => api.xdccSearch(q),
    enabled: xdccEnabled,
    staleTime: 30 * 60_000,
    gcTime: 30 * 60_000,
    retry: false,
  });

  // The same search on XDCC by the titles' other names (Italian / English), once the streaming results name them
  const altNames = useMemo(() => (streams.data ? xdccAltNames(streams.data, q) : []), [streams.data, q]);
  const alts = useQueries({
    queries: altNames.map((name) => ({
      queryKey: ['xdcc-search', name],
      queryFn: () => api.xdccSearch(name),
      enabled: !!xdccStatus.data?.available,
      staleTime: 30 * 60_000,
      gcTime: 30 * 60_000,
      retry: false,
    })),
  });
  const altTitles = alts.flatMap((a) => a.data?.titles ?? []);
  const altKey = alts.map((a) => a.dataUpdatedAt).join(',');
  const altFetching = alts.some((a) => a.isFetching);
  const groups = useMemo(() => mergeTitles(streams.data ?? [], [...(xdcc.data?.titles ?? []), ...altTitles], q), [streams.data, xdcc.data, altKey, q]);
  const groupKeys = useMemo(() => groups.map((g) => g.key), [groups]);
  const movies = groups.filter((g) => g.contentType === 'MOVIE').length;
  const shows = groups.length - movies;
  const shown = type === 'ALL' ? groups : groups.filter((g) => g.contentType === type);
  const open = openKey ? groups.find((g) => g.key === openKey) : undefined;

  const update = (patch: Record<string, string | null>) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(patch)) {
      if (v == null || v === '') next.delete(k);
      else next.set(k, v);
    }
    setParams(next);
  };

  const run = (raw: string) => {
    const query = raw.trim();
    if (!query) return;
    if (looksLikeLink(query)) {
      setLink(query);
      return;
    }
    setRecent(pushRecent(query));
    void api.recordSearch(query).catch(() => undefined); // a signal for "For you"
    if (query === q) {
      void streams.refetch();
      if (xdccEnabled) void xdcc.refetch();
      alts.forEach((a) => void a.refetch());
    } else {
      setParams({ q: query });
    }
  };

  /** Empties the box and the results (back to the recent searches), keeping the focus in the box. */
  const clear = () => {
    setInput('');
    if (q) setParams({});
    inputRef.current?.focus();
  };

  const submit = (e: FormEvent) => {
    e.preventDefault();
    run(input);
  };

  const loading = streams.isFetching || xdcc.isFetching || altFetching;

  // A saved title waiting for a source that this search can download: it is no longer waiting
  useEffect(() => {
    if (loading) return;
    for (const g of groups) {
      if (watchlist.saved(g.key)?.waiting && downloadable(g)) void watchlist.refresh(g);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [loading, groups]);
  const nothing = q && !loading && groups.length === 0 && !streams.isError;

  return (
    <RatingsProvider keys={groupKeys}>
    <div className={base.screen}>
      <form className={s.toolbar} onSubmit={submit}>
        <SearchField ref={inputRef} id="search-input" wrapClassName={s.query} prefix={<SearchIcon size={18} />}
          value={input} onChange={(e) => setInput(e.target.value)}
          onClear={clear} clearLabel="Clear the search"
          placeholder="Search a film or a show, or paste a link…" aria-label="Search films and shows, or paste a link"
          autoComplete="off" enterKeyHint="search" autoFocus={!q} />
        <Button id="search-button" type="submit" size="xl" className={s.searchBtn}
          icon={isLink ? <DownloadIcon size={17} /> : <SearchIcon size={17} />} disabled={!input.trim()}>
          {isLink ? 'Open link' : 'Search'}
        </Button>
        <Button id="link-open" type="button" variant="ghost" size="xl" iconOnly icon={<DownloadIcon size={18} />}
          onClick={() => setLink('')} aria-label="Download from a link" title="Download from a link (Mega, direct file, XDCC)" />
      </form>

      {q && (
        <div className={s.statusRow}>
          <div className={s.status} data-testid="search-status">
            <SourceStatus name="VixSrc" loading={streams.isFetching} error={streams.error as Error | null}
              count={streams.data?.filter((r) => r.source === 'VIXSRC' && r.available !== false).length} onRetry={() => void streams.refetch()} />
            <SourceStatus name="RaiPlay" loading={streams.isFetching} error={streams.error as Error | null}
              count={streams.data?.filter((r) => r.source === 'RAIPLAY' && r.available !== false).length} onRetry={() => void streams.refetch()} />
            {xdccItems()}
          </div>
          {movies > 0 && shows > 0 && (
            <div className={s.filter} role="radiogroup" aria-label="Show">
              {([['ALL', 'All', groups.length], ['MOVIE', 'Films', movies], ['TV', 'Shows', shows]] as const).map(([v, label, n]) => (
                <button key={v} type="button" role="radio" aria-checked={type === v}
                  className={`${s.filterOpt} ${type === v ? s.filterOn : ''}`}
                  onClick={() => update({ type: v === 'ALL' ? null : v })}>
                  {label} <span className={s.filterCount}>{n}</span>
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      <div id="search-results" aria-busy={loading}>
        {!q && (
          <div className={s.hint}>
            <p>Search once: VixSrc, RaiPlay and XDCC are all looked up, and each title shows where you can get it.</p>
            <p className={s.hintDim}>Paste a Mega or direct link to download it · press <kbd>/</kbd> to search</p>
            {recent.length > 0 && (
              <div className={s.recent}>
                {recent.map((r) => (
                  <button key={r} type="button" className={s.recentChip} onClick={() => { setInput(r); run(r); }}>{r}</button>
                ))}
              </div>
            )}
          </div>
        )}
        {nothing && <div className={base.empty}>Nothing found for <span className={s.strong}>{q}</span></div>}

        {q && (shown.length > 0 || streams.isFetching) && (
          <div className={s.grid}>
            {shown.map((g, i) => (
              <Fragment key={g.key}>
                {band(g) === 1 && i > 0 && band(shown[i - 1]) === 0 && (
                  <div className={s.divider}><span>Other matches</span></div>
                )}
                <ResultCard g={g} xdccPending={xdcc.isFetching || altFetching} onOpen={() => {
                  update({ open: g.key });
                  if (g.tmdbId != null) void api.recordOpen(g.contentType, g.tmdbId, g.title).catch(() => undefined);
                }}
                  saved={!!watchlist.saved(g.key)} onToggleSave={() => void watchlist.toggle(g)} />
              </Fragment>
            ))}
            {streams.isFetching && groups.length === 0 && Array.from({ length: 6 }, (_, i) => <div key={i} className={s.skeleton} />)}
          </div>
        )}
      </div>

      {open && <TitlePanel key={open.key} group={open} onClose={() => update({ open: null })} />}
      {link !== undefined && <LinkDialog initialUrl={link || undefined} onClose={() => setLink(undefined)} />}
    </div>
    </RatingsProvider>
  );

  /** "3 packs" for the query plus the packs the searches by the titles' other names found. */
  function withAltPacks(source: string, message?: string) {
    const own = /^(\d+) packs?$/.exec(message ?? '');
    if (!own) return message;
    const more = alts.reduce((n, a) => {
      const m = /^(\d+) packs?$/.exec(a.data?.sources.find((x) => x.name === source)?.message ?? '');
      return n + (m ? Number(m[1]) : 0);
    }, 0);
    return `${Number(own[1]) + more} packs`;
  }

  function xdccItems() {
    if (xdccStatus.data && !xdccStatus.data.available) {
      return <SourceStatus name="XDCC" error={new Error(xdccStatus.data.sources.map((x) => x.message ?? 'unavailable').join('; '))} />;
    }
    if (q.trim().length < 3) return <SourceStatus name="XDCC" note="needs 3+ letters" />;
    if (xdcc.isError) return <SourceStatus name="XDCC" error={xdcc.error as Error} onRetry={() => void xdcc.refetch()} />;
    if (!xdcc.data || xdcc.isFetching || altFetching) return <SourceStatus name="XDCC" loading />;
    return (
      <>
        {xdcc.data.sources.map((x) => (
          <SourceStatus key={x.name} name={x.name} error={x.available ? null : new Error(x.message ?? 'unavailable')}
            note={x.available ? withAltPacks(x.name, x.message) : undefined} />
        ))}
      </>
    );
  }
}

function SourceStatus({ name, loading, error, count, note, onRetry }: {
  name: string; loading?: boolean; error?: Error | null; count?: number; note?: string; onRetry?: () => void;
}) {
  if (loading) return <span className={s.src}><span className={s.spinner} />{name}</span>;
  if (error) {
    return (
      <span className={`${s.src} ${s.srcErr}`} title={error.message}>
        <AlertIcon size={13} />{name}
        {onRetry && <button type="button" className={s.retry} onClick={onRetry} aria-label={`Retry ${name}`}><RetryIcon size={12} /></button>}
      </span>
    );
  }
  return (
    <span className={s.src} title={note}>
      <span className={s.ok}>✓</span>{name}
      {count != null && <span className={s.srcCount}>{count}</span>}
      {count == null && note && <span className={s.srcNote}>{note}</span>}
    </span>
  );
}

function ResultCard({ g, xdccPending, onOpen, saved, onToggleSave }: {
  g: TitleGroup; xdccPending: boolean; onOpen: () => void; saved: boolean; onToggleSave: () => void;
}) {
  const isTV = g.contentType === 'TV';
  const tomato = useTitleRating(g.key);
  const tv = g.streams.find((r) => r.contentType === 'TV' && r.seasons.length > 0);
  // The bookmark sits beside the card button, not inside it (no buttons in buttons).
  return (
    <div className={s.cardWrap}>
    <button type="button" className={`${s.card} ${isTV ? s.tv : ''}`} onClick={onOpen}
      data-testid="result-card" data-type={g.contentType} data-title={g.title}
      data-source={g.streams[0]?.source.toLowerCase() ?? (g.xdcc.length ? 'xdcc' : 'none')}>
      <div className={s.poster}>
        {g.posterUrl
          ? <img src={g.posterUrl} alt="" loading="lazy" referrerPolicy="no-referrer"
              onError={(e) => { e.currentTarget.style.display = 'none'; }} />
          : <span className={s.posterLabel}>{isTV ? 'tv' : 'film'}</span>}
      </div>
      <div className={s.info}>
        <div className={s.titleRow}>
          <h3 className={s.title}>{g.title}</h3>
        </div>
        {g.localTitle && <div className={s.localTitle}>{g.localTitle}</div>}
        <div className={s.meta}>
          <span className={s.kind}>{isTV ? 'TV' : 'Film'}</span>
          {g.year && <span>{g.year}</span>}
          {g.rating != null && g.rating > 0 && <span className={s.rating}><StarIcon size={12} />{g.rating.toFixed(1)}</span>}
          <Tomato rating={tomato} />
          {tv && <span>{tv.seasons.length}S</span>}
        </div>
        {g.overview && <p className={s.overview}>{g.overview}</p>}
        <div className={s.fill} />
        <ul className={s.sources} aria-label="Available from">
          {g.streams.map((r) => (
            <li key={r.source} className={`${s.source} ${s[`src${r.source}`] ?? ''}`}>
              <span className={s.dot} />{r.source === 'VIXSRC' ? 'VixSrc' : 'RaiPlay'}
            </li>
          ))}
          {g.xdcc.length > 0 && (
            <li className={`${s.source} ${s.srcXDCC}`}>
              <span className={s.dot} />XDCC <span className={s.sourceNote}>{[g.xdcc.length, bestRelease(g.xdcc)].filter(Boolean).join(' · ')}</span>
            </li>
          )}
          {g.xdcc.length === 0 && xdccPending && <li className={`${s.source} ${s.sourcePending}`}><span className={s.spinner} />XDCC</li>}
          {!downloadable(g) && !xdccPending && (
            <li className={`${s.source} ${s.sourceWaiting}`} data-testid="not-yet">
              <span className={s.dot} />{notYetLabel(g.releaseDate)}
            </li>
          )}
        </ul>
      </div>
    </button>
    <SaveButton saved={saved} title={g.title} onToggle={onToggleSave} className={s.cardSave} />
    </div>
  );
}
