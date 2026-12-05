# HoS UI: working notes for Claude

React 19 + TypeScript + Vite. TanStack Query for server state, react-router for routes. Built into the jar
(`ui/dist` → Spring `static/`). Repo-wide rules (branches, CHANGELOG, releases) are in `../CLAUDE.md`.

## Build and test

There is no local Node. Run in the rsync copy described in `../CLAUDE.md`:

```bash
docker run --rm -v $B/ui:/ui -w /ui node:22-alpine sh -c 'npm ci --no-audit --no-fund && npm test && npm run build'
```

`npm run build` runs `tsc -b` first, so type errors fail the build. `.npmrc` sets `legacy-peer-deps=true`; keep it.

## Where things go

- `src/App.tsx`: the routes. A new tab is a route here plus an entry in `NAV` in `src/shell/Shell.tsx`. `NAV` drives the sidebar, the mobile drawer and the phone's bottom tab bar. The tab bar holds 5; entries with `tab: false` (Settings) appear only in the sidebar and drawer.
- `src/api/schema.d.ts`: generated from `openapi.json`, never edit by hand (`npm run gen:api`). `client.ts` is the fetch wrapper (RFC 7807 errors). `queries.ts` holds the hooks and the query `keys`.
- Rotten Tomatoes scores: wrap a screen in `RatingsProvider` (`src/api/ratings.tsx`) with its title keys, then read one with `useTitleRating(key)` and show it with `<Tomato>`. One request per screen; it polls while titles are still being looked up.
- For you = the engine's rows (`api.suggestions`) followed by one row per followed MDBList list (`api.listRows`,
  managed in `ListsDialog`). Both share `Row`/`Card` and the feedback buttons.
- Watchlist panel = `TitleHeader` (shared with `TitlePanel`), where the title is (no live search: the button opens
  the search page), then `TitleAbout` (plot, facts, cast from `api.about`; facts built in `lib/about.ts`).
- `src/live`: the single SSE connection (`TaskStream`) and its pure reducer. Download state comes from here, not from polling.
- `src/components`: the design system (Button, Chip, Badge, Dialog, Segmented, Switch, Toast, Icons). Use these and the CSS tokens in `src/styles/tokens` (colors, spacing, typography). Don't hard-code colors; both dark and light themes must work.
- `src/screens`: one screen per tab, with CSS modules next to them. `TitlePanel` / `TitleActions` / `XdccReleases` are the shared title detail and download actions; reuse them for any list of titles. `LookupPanel` opens a title known only by name and TMDB id (watchlist, suggestions): it searches again to find where to download it. Both take `extraActions` for more buttons in the panel header.
- `src/lib`: pure helpers with vitest tests beside them (`*.test.ts`). Put logic here so it can be tested without rendering.

## Habits

- Phone first. Check the layout at 360px wide: cards, no horizontal scroll, and tap targets of 40px or more.
- Recent searches are in `localStorage` (`hos-recent-searches`) and the watchlist is on the server (`useWatchlist`).
- Copy is short and plain, and errors say what to do next. The UI is English, but titles may come in Italian.
