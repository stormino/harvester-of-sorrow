# Harvester of Sorrow (HoS): working notes for Claude

Self-hosted movie/TV download manager. Spring Boot 3 / Java 21 backend, React 19 + Vite UI (`ui/`, see
`ui/CLAUDE.md`), SQLite + Flyway, ffmpeg. One image, one port. README.md is the user-facing doc; this file is
how to work on the repo.

## Build and test (no local JDK or Node on this machine)

`target/` in the repo is root-owned, so build in a copy:

```bash
B=<scratchpad>/hos-build
rsync -a --delete --exclude target --exclude data --exclude logs --exclude .git --exclude ui/node_modules ./ $B/
docker run --rm -v hos-m2:/root/.m2 -v $B:/w -w /w maven:3.9-eclipse-temurin-21 mvn -q -o test
# one class:           ... mvn -q -o test -Dtest='XdccLinkProviderTest'
# API ITs (Spring ctx): ... mvn -o verify -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false -Dit.test='SystemApiIT'
docker run --rm -v $B/ui:/ui -w /ui node:22-alpine sh -c 'npm ci --no-audit --no-fund && npm test && npm run build'
```

- `-q` hides passing output: check `target/surefire-reports/*.txt` for the counts.
- The `hos-m2` volume holds the Maven cache, so `-o` (offline) works. Drop `-o` when you add a dependency.
- There is no CI test run on PRs. Run `mvn test` (and the ITs when you touch Spring wiring or controllers) before you open one.
- After changing the API, regenerate the UI types: `ui/openapi.json` + `npm run gen:api` (`fetch:api` needs a running backend).
  springdoc orders paths and lists differently on each run, so merge the new spec into the committed one, keeping
  its order, to keep the diff to what changed. Give every new endpoint method a unique name (they become operationIds).
- Try a feature on real data: build the image, then run it as a throwaway container on `home-server_proxy` with
  a *copy* of the live DB, the live TMDB key (`docker inspect home-server-hos-1` env) and `/mnt/nsa320s/video` mounted
  read-only. Take headless screenshots with `mcr.microsoft.com/playwright:v1.49.0-jammy`. Use `waitUntil: 'load'`:
  the SSE stream means the page never goes network-idle.

## Layout

```
api/v1, api/dto      REST controllers (/api/v1), DTOs; errors are RFC 7807 problem+json
api/events           SSE stream (/api/v1/events): snapshot + task.* events
config/AppProperties every setting; bound in application.yml as ${ENV_VAR:default}
service/             queue (DownloadQueueService), HLS + ffmpeg pipeline, TMDB (TmdbMetadataService),
                     monitoring (library auto-queue), DubUpgradeService (episodes on disk without the default
                     language, probed with ffprobe, re-downloaded when the source has it; dub_watch table),
                     watchlist + daily availability check
service/source       VixSrc (TMDB ids) and RaiPlay
service/link         link downloads (MEGA etc., archives) and service/link/xdcc (IRC, DCC, passive DCC, UPnP)
service/upload       uploads over tus via tus-java-server (UploadStore wraps it; UploadsController hands it the
                     POST/HEAD/PATCH/DELETE requests, adds a free-space check and one-shot queueing), stored under
                     UPLOAD_PATH/tus/uploads/<id>/{info,data} (no DB), owner = HoS user; and the INBOX_PATH drop folder;
                     both are the "upload" link provider (upload:<id>, inbox:<path>), reviewed and queued through
                     /links/*; one-shot uploads queue themselves from Upload-Metadata; Logbook skips /api/v1/uploads/**
service/suggest      "For you": SuggestionEngine (taste profile, candidates, scoring with MDBList scores via
                     RatingService.scoresNow, weak titles dropped, rows incl. Critics' picks), TmdbCatalog (own TMDB
                     v3 client, append_to_response, cached), JellyfinClient, SuggestionStore (JdbcClient)
service/ratings      scores (RT, IMDb, Metacritic, Letterboxd, MDBList) + age/awards from MDBList by TMDB id, batch
                     POST /tmdb/{movie|show} (200 ids = 1 request), cached in title_rating, fetched in the background
                     within MDBLIST_DAILY_LIMIT requests; GET /api/v1/ratings?titles=MOVIE:603,…
service/notify       push notifications: services publish a Notice event (or DownloadFinishedEvent); per-user
                     settings + random ntfy topic (notify_settings), queued in notify_pending, sent each minute
                     (batched, quiet hours) by NotificationService.flush
service/calendar     Calendar tab: TVmaze episodes (lookup by IMDb/TVDB id from TMDB external_ids, cached 6 h,
                     warmed every 6 h) for monitored + watchlisted shows, TMDB release_dates for watchlisted films
service/about        a title's plot, facts and cast from TMDB for the panels (GET /api/v1/content/about, via
                     TmdbCatalog.about, cached)
service/lists        MDBList lists followed per user (followed_list): a For you row each (GET /api/v1/lists/rows,
                     items kept 6 h), daily ListScheduler adds titles new on "auto" lists to the watchlist
persistence          JDBC repositories on SQLite; migrations in resources/db/migration (V1..V15)
```

- API host (`API_HOST`): `ApiHostFilter` requires a personal token (`ApiTokenService`, table `api_token`, SHA-256
  only) on that host, serves only `/api/v1` (not `/api/v1/tokens`), and replaces `Remote-User` with the token's user.
  `scripts/hos-upload` (bash + curl tus client) is tested by hand against a throwaway container with `API_HOST` set.
- Users: Authelia sets the `Remote-User` header. Per-user data (the watchlist) is keyed on it, with "default" when the header is missing.
- Recent searches are kept in the browser (`localStorage` key `hos-recent-searches`). Since 8.0 the UI also posts
  searches and opened titles to `/api/v1/activity/*` (table `user_activity`) as signals for suggestions.
- Library = folders under `DOWNLOAD_TV_SHOWS_PATH` (and movies under `DOWNLOAD_MOVIES_PATH`). The `download_task` table is the download history.

## Conventions

- Work on a branch (`feat/…`, `fix/…`, `release/X.Y.Z`), open a PR, and merge with a merge commit (`gh pr merge N --merge -d`). Never squash and never force-push.
- Commit messages are conventional: `feat(xdcc): …`, `fix(ui): …`, `chore(release): X.Y.Z`. End them with the session's attribution lines. PR labels are `enhancement` / `bug`.
- New setting: an `AppProperties` field, then an `application.yml` env mapping, then a README configuration-table row. The Settings screen lists them read-only.
- DB change: add a new `V<n+1>__name.sql`. Never edit an existing migration. Back up the data volume before releasing a migration.
- Tests sit next to the code they cover. Uploads are tested with the official tus Java client (`UploadsApiIT`);
  it sends PATCH as POST + `X-HTTP-Method-Override`, and tus-java-server wants `Tus-Resumable` on every request but OPTIONS. Fakes are preferred over network access: `FakeIrcNetwork` and `UpnpPortMapperTest.FakeRouter` for XDCC, Mockito for TMDB and search.
- Every user-visible change gets an entry in `CHANGELOG.md` in the same PR. Write it in plain language, newest first, under `### New` / `### Fixed`, and say what the user notices, not class names.
- Keep `.env` comments on their own line (`docker --env-file` keeps inline `#` as part of the value).

## Releases (SemVer)

1. Merge the feature/fix PR (with its CHANGELOG section).
2. On branch `release/X.Y.Z`, bump the version in `pom.xml` (the `<!-- project-version -->` line),
   `ui/package.json`, `ui/package-lock.json` (2 places) and `ui/openapi.json`. Then PR and merge.
3. Tag `vX.Y.Z` on the merge commit and push it. `docker-publish.yml` builds `ghcr.io/stormino/harvester-of-sorrow:X.Y.Z`.
   A Maven Central 429 / "artifact absent" failure is transient: `gh run rerun <id> --failed`.
   Images are built only from tags (amd64 + arm64; the UI and the jar are compiled once, natively, via
   `--platform=$BUILDPLATFORM`). Pull requests build amd64 only, without pushing; merges to main build nothing.
4. Run `gh release create vX.Y.Z --notes-file <the CHANGELOG section + a link to CHANGELOG.md>`.

A docs-only or tooling-only change (like this file) needs no release: PR and merge only.

## Deploy (only when the user asks)

The deploy target is `~/dev/home-server/docker-compose.yml`, service `hos` (container `home-server-hos-1`).
1. Bump the image tag, then run `docker compose pull hos && docker compose up -d hos`.
2. Wait for `healthy` and check the image version. Never recreate other services; traefik going down takes every site down.
3. Don't commit in home-server unless the user says so. That file often has other uncommitted work.

Live debugging: `docker logs home-server-hos-1`. Useful greps are `XDCC`, `IRC:`, `UPnP:`, `passive DCC`, `Processing task`.

## Gotchas

- Bots renumber their XDCC packs. Never trust a pack number without checking the announced file name (`XdccTransfer.checkFile`).
- RaiPlay's image CDN returns 403 to HeadlessChrome, so posters look broken in headless screenshots even when they work.
- VixSrc search results are TMDB titles filtered by what VixSrc actually serves (`VixSrcAvailabilityService`).
- `e2e/` and `tasks/` are about the pre-5.0 Vaadin UI and are out of date.
