# Harvester of Sorrow (HOS)

Self-hosted download manager for movies and TV shows from **VixSrc** (TMDB-indexed) and **RaiPlay**.
Spring Boot 3 (Java 21) backend with a React UI, SQLite, ffmpeg, live progress over Server-Sent Events.
One container, one port, no authentication (run it behind your reverse proxy).

> Upgrading from 3.x (VixsrcDownloader)? Read [docs/UPGRADING.md](docs/UPGRADING.md).

## Features

- Search VixSrc (via TMDB) and RaiPlay; results are filtered by real availability
- Queue a movie, a whole show, whole seasons or picked episodes (episode lists come from the source)
- Multiple audio languages and subtitles per download, quality selection
- Live queue: per-track progress, speed, ETA, cancel, retry, clear finished
- TV library: monitor show folders and auto-queue new episodes
- **For you**: suggestions picked from what you watch in Jellyfin, your watchlist, library and searches, built to
  find things you don't know yet
- Responsive UI (phone: bottom tab bar, cards), dark and light themes
- Upload your own movies and episodes (resumable tus uploads, from the API or a script), or drop them in a folder
- REST API with OpenAPI docs at `/swagger-ui.html`

## Quick start (Docker)

```bash
git clone https://github.com/stormino/harvester-of-sorrow.git
cd harvester-of-sorrow
cp .env.example .env        # set TMDB_API_KEY
docker compose up -d --build
```

Open http://localhost:8080. Or use the published image `ghcr.io/stormino/harvester-of-sorrow:latest`
(uncomment `image:` in `docker-compose.yml`).

Keep `.env` comments on their own line: `docker --env-file` keeps inline `# …` as part of the value.

## Configuration

All settings are environment variables; the Settings screen shows them read-only. Change and restart.

| Variable | Default | Description |
|---|---|---|
| `TMDB_API_KEY` | (none) | Required for VixSrc search and metadata ([get one](https://www.themoviedb.org/settings/api)) |
| `DOWNLOAD_MOVIES_PATH` | `/downloads/movies` (image) | Movies destination |
| `DOWNLOAD_TV_SHOWS_PATH` | `/downloads/tvshows` (image) | TV destination; also the Library root |
| `DOWNLOAD_TEMP_PATH` | `/downloads/temp` (image) | Work area for segments and merging |
| `UPLOAD_PATH` | `/downloads/.hos-uploads` (image) | Where uploaded files wait until they are placed. Keep it on the library's disk, so placing is a rename |
| `UPLOAD_MAX_SIZE` | `200GB` | Largest file that can be uploaded |
| `UPLOAD_EXPIRY_HOURS` | `24` | Unfinished uploads untouched for this long are deleted |
| `UPLOAD_READY_EXPIRY_DAYS` | `7` | Finished uploads that nobody queued are deleted after this many days |
| `INBOX_PATH` | (empty) | Drop folder: files copied here (SMB, scp, ...) are offered for review like uploads. Empty: off |
| `API_HOST` | (empty) | Host name for scripts (e.g. `download-api.example.org`): requests to it need a personal API token (Settings → API tokens) instead of the SSO login, and reach `/api/v1` only. Don't put Authelia in front of it, and have the proxy drop `Remote-User`/`Remote-Groups` there |
| `PARALLEL_DOWNLOADS` | `3` (compose) | Concurrent downloads |
| `SEGMENT_CONCURRENCY` | `5` | Concurrent HLS segment requests per track |
| `DEFAULT_QUALITY` | `best` | `best`, `1080`, `720`, `worst` |
| `DEFAULT_LANGUAGE` | `en` | Preselected audio language |
| `MONITORING_ENABLED` | `true` | Periodic check of monitored shows |
| `MONITORING_CRON` | `0 0 3,6 * * *` | When monitored shows are checked (Spring cron, server time zone): 03:00 and 06:00 |
| `MONITORING_LANGUAGE_WAIT_DAYS` | `7` | Days a new episode waits for audio in `DEFAULT_LANGUAGE` before it is downloaded anyway |
| `MONITORING_DUB_UPGRADE_DAYS` | `90` | Days (from the file's date) HoS keeps checking episodes of monitored shows that have no audio in `DEFAULT_LANGUAGE`; when the source gets it, the episode is downloaded again and replaces the old file. `0` turns it off |
| `WATCHLIST_CHECK_ENABLED` | `true` | Daily check of the watchlist titles no source had when they were saved |
| `WATCHLIST_CHECK_CRON` | `0 0 7 * * *` | When that check runs (Spring cron, server time zone): 07:00 |
| `SUGGESTIONS_ENABLED` | `true` | Nightly refresh of every user's "For you" suggestions (the tab works without it) |
| `SUGGESTIONS_CRON` | `0 30 4 * * *` | When that refresh runs (Spring cron, server time zone): 04:30 |
| `JELLYFIN_URL`, `JELLYFIN_API_KEY` | (none) | Jellyfin's address as HoS sees it (e.g. `http://jellyfin:8096`) and an API key (Jellyfin Dashboard › API Keys): suggestions then learn from what each user watched and marked as favourite |
| `JELLYFIN_USERS` | (none) | HoS user to Jellyfin user, e.g. `daniele=Daniele,anna=Anna`, where the names differ; others match by name (any case) |
| `MDBLIST_API_KEY` | (none) | [MDBList](https://mdblist.com) API key (sign in, then Preferences › API key): cards show Rotten Tomatoes scores; title details add IMDb, Metacritic, Letterboxd, the suggested age and awards. Titles are looked up up to 200 at a time and kept for a month |
| `NTFY_URL` | `https://ntfy.sh` | ntfy server for push notifications (each user turns them on in Settings and gets a random topic to subscribe to in the ntfy app) |
| `PUBLIC_URL` | (none) | Where users open HoS, e.g. `https://download.example.org`: tapping a notification opens it there |
| `MDBLIST_DAILY_LIMIT` | `900` | MDBList requests per day at most (the free plan allows 1,000; one request covers up to 200 titles); titles over the limit are looked up the next day |
| `RAIPLAY_USERNAME`, `RAIPLAY_PASSWORD` | (none) | Enable RaiPlay (both required) |
| `XDCC_IRC_TLS` | `true` | Connect to IRC with TLS on port 6697 first (certificate checked); plain IRC on the link's port if that fails |
| `XDCC_PASSIVE_PORTS` | (none) | Ports for bots that only offer passive DCC, e.g. `42010-42011` (one per concurrent XDCC download). Publish them in Docker and forward them on the router |
| `XDCC_PASSIVE_HOST` | (auto) | Public IPv4 given to those bots; found via `XDCC_PUBLIC_IP_URL` (`https://api.ipify.org`) when empty |
| `XDCC_UPNP_LAN_IP`, `XDCC_UPNP_URL` | (none) | Open the passive DCC port on the router via UPnP only while a bot connects. The LAN IP of the HoS machine, and the router's UPnP description URL (e.g. `http://192.168.0.1:52869/gatedesc.xml`; from Docker it cannot be discovered) |
| `XDCC_IRC_NICK`, `XDCC_IRC_PASSWORD` | (none) | Registered IRC nick for XDCC channels that only let registered users in. Normally set in **Settings › IRC Account**, which wins once saved |
| `XDCC_IRC_EMAIL`, `XDCC_IRC_AUTO_REGISTER` | (none), `false` | Register the nick with NickServ where it is not registered yet, with this e-mail |
| `SQLITE_DB_PATH` | `data/hos.db` | Database file (falls back to `data/vixsrc.db` if only that exists) |
| `SERVER_PORT` | `8080` | HTTP port |
| `LOG_LEVEL` | `INFO` | Application log level |
| `LOGBOOK_LEVEL` | `INFO` | HTTP access log (`WARN` to silence) |
| `JAVA_OPTS` | `-Xmx512m -Xms256m` | JVM options (image) |

Volumes: `/downloads` (media) and `/app/data` (database). Healthcheck: `GET /actuator/health`.

### Reverse proxy

Live updates use SSE on `GET /api/v1/events`. Disable buffering for that path, e.g. nginx:

```nginx
location /api/v1/events {
    proxy_pass http://hos:8080;
    proxy_http_version 1.1;
    proxy_set_header Connection "";
    proxy_buffering off;
    proxy_read_timeout 1h;
}
```

The server already sends `X-Accel-Buffering: no` and a heartbeat every 15 s.

Uploads go up in chunks: keep the proxy's request-body limit above the chunk size (`hos-upload` sends 50 MB;
Cloudflare's free plan refuses bodies over 100 MB) and don't buffer `/api/v1/uploads` in memory.

**API host for scripts.** With SSO in front of HoS (Authelia, …) scripts can't log in. Set `API_HOST` to a second
host name routed to the same container *without* the SSO middleware: requests there need a personal API token
(Settings → API tokens) and reach `/api/v1` only. Have the proxy remove `Remote-User` / `Remote-Groups` on that
host too (HoS ignores them there anyway). Traefik example:

```yaml
- "traefik.http.routers.hos-api.rule=Host(`download-api.example.org`)"
- "traefik.http.routers.hos-api.middlewares=hos-api-strip"
- "traefik.http.middlewares.hos-api-strip.headers.customrequestheaders.Remote-User="
- "traefik.http.middlewares.hos-api-strip.headers.customrequestheaders.Remote-Groups="
```

## API

- Swagger UI: `/swagger-ui.html`, spec: `/v3/api-docs`
- Everything under `/api/v1`; errors are RFC 7807 `application/problem+json`
- See [docs/REST_API_REFERENCE.md](docs/REST_API_REFERENCE.md)

### Uploading files

Uploads use the [tus](https://tus.io) resumable upload protocol at `/api/v1/uploads`, so any tus client works.
A finished upload waits for review (title, TMDB match, season/episode) like a link, unless its `Upload-Metadata`
already says what it is (`type`, `tmdbId` or `title` + `year`, `season`, `episode`, `subtitles`): then it is placed
as soon as the last byte arrives.

[`scripts/hos-upload`](scripts/hos-upload) does it with curl, resumes after an interruption (run the same command
again) and takes subtitles with the same name along:

```bash
export HOS_URL=https://download-api.example.org HOS_TOKEN=hos_...
scripts/hos-upload --tmdb 949 Heat.1995.1080p.mkv             # movie (+ Heat.1995.1080p.ita.srt if there)
scripts/hos-upload --tv --tmdb 1396 -s 2 -e 5 ep.mkv          # episode
scripts/hos-upload --review *.mkv                             # just upload, place them from the app
```

## Development

Requirements: Java 21, Maven, Node 22, ffmpeg (and rsync) on the PATH.

```bash
mvn spring-boot:run                 # backend on :8080 (reads .env)
cd ui && npm ci && npm run dev      # UI on :5173, proxies /api to :8080
```

| Command | What it runs |
|---|---|
| `mvn test` | Unit tests |
| `mvn verify` | Unit + API integration tests (`*IT`) |
| `cd ui && npm test` | UI unit tests (live-update reducer, formatters) |
| `cd ui && npm run build && cd .. && mvn package` | Jar with the UI bundled under `static/` |
| `docker build -t hos .` | Full image (Node builds the UI, Maven the jar) |

After changing the API, regenerate the UI types with a running backend: `cd ui && npm run fetch:api`.

### Layout

```
src/main/java/.../api        REST controllers (v1), DTOs, SSE event stream
src/main/java/.../service    Download engine: queue, HLS, ffmpeg, sources (VixSrc, RaiPlay), monitoring
src/main/java/.../persistence SQLite repositories (Flyway migrations in resources/db/migration)
ui/                          React 19 + TypeScript + Vite single-page app
e2e/                         Playwright suite for the pre-5.0 Vaadin UI (see e2e/README.md)
```

## Files on disk

```
movies/   Title.Year.mkv
tvshows/  Show.Year/Season 01/Show - S01E01 - Episode.mkv
```

Files are Matroska (`.mkv`; `.mp4` before 7.2.0) so players see every track properly: audio and
subtitles carry their language and name ("Italian", "Italian (Forced)"), the default-language audio is
the default track, subtitles start off, and forced subtitles in the audio language switch on by themselves.

Monitoring only queues episodes newer than the latest `SxxEyy` already in the show folder. It runs
overnight (`MONITORING_CRON`); "Check now" in the library runs it at any time. A new episode that does not
have audio in `DEFAULT_LANGUAGE` yet waits (VixSrc often gets the Italian dub a few days after the original),
up to `MONITORING_LANGUAGE_WAIT_DAYS` after it aired; later episodes of the show wait with it.

A film still in cinemas (or just out, but not on VixSrc yet) still shows up in search, marked "Not available
yet" or "Out 12 Dec 2026", so it can be saved to the watchlist. Every morning (`WATCHLIST_CHECK_CRON`) HoS
looks for the saved titles nothing could download yet: VixSrc by TMDB id, RaiPlay and XDCC by each of their
names. A title that turns up gets an "Available for download" badge, and the Watchlist tab shows how many;
"Find it" opens the search on it. "Check N waiting now" on the watchlist runs the check at any time.

## For you (suggestions)

The **For you** tab suggests films and shows per user (Authelia's `Remote-User`). Each suggestion says why
it is there ("Like Slow Horses", "From Taylor Sheridan", "Hidden gem · 8.1★ from 900 votes").

What it learns from, strongest first: Jellyfin favourites and what you watched (how much of a show, how
recently), "More like this", the watchlist, titles you opened from Search, and the library (monitored shows,
downloads, and the TV folders when Jellyfin is not connected). Anything you already know is never
suggested. "Not interested" also steers away from similar titles.

It builds a taste profile from those titles on TMDB: genres, keywords, directors, creators, writers, cast,
language, country and decade. Then it collects candidates from several directions:
- TMDB recommendations for your strongest titles;
- other work by people who come back across your titles;
- the rest of film collections you started;
- the best-rated titles on your favourite themes;
- acclaimed titles in languages you rarely watch ("Outside your bubble", which changes daily);
- new and upcoming titles.

Each candidate is scored on how well it matches your taste, how many directions found it, its rating (pulled
towards the middle when few people voted) and how little known it is. The rows are picked for variety.
"Ready" means VixSrc has it. Suggestions are worked out every night (`SUGGESTIONS_CRON`), and on **Refresh**.
The first run for a user takes about half a minute.

## Troubleshooting

- **No search results:** check `TMDB_API_KEY` in Settings; VixSrc results are limited to titles VixSrc serves.
- **"Failed to extract playlist URL":** the source is unreachable or changed; check the container log.
- **Queue does not update live:** the SSE path is buffered by a proxy (see above); the navbar pill shows the connection state.
- **ffmpeg missing:** Settings → Check Tools.

## License

MIT
