# TV Tracker

A monolithic Spring Boot + React app for tracking TV show viewing progress.

## Prerequisites
- Java 21+
- Maven 3.9+
- Node.js 22+ (only needed for standalone frontend dev; Maven downloads its own Node for builds)

## Build & Run

### Full production build (React + Spring Boot JAR)
```bash
mvn clean package
java -jar target/tv-tracker-0.0.1-SNAPSHOT.jar
```
Then open http://localhost:8080

### Development mode (hot-reload)
Terminal 1 — Spring Boot backend:
```bash
mvn spring-boot:run
```
Terminal 2 — Vite dev server (proxies /api to :8080):
```bash
cd frontend
npm install
npm run dev
```
Then open http://localhost:5173

### OMDb key for local development

Spring Boot imports the repository-root `.env` as a properties file, and `.env` is ignored by Git. Add your existing OMDb key there (without quotes), then restart the Spring Boot backend:

```properties
OMDB_API_KEY=your_omdb_key
```

At startup, `OMDb provider configured` confirms that the key was detected; the key itself is never logged. If the startup log says the key is not configured, check that `.env` is in the repository root and that the backend was restarted.

## Configuration

| Property | Default | Description |
|---|---|---|
| `app.storage.path` | `./data/users/` | Per-user JSON files directory (files named `<userId>.json`) |
| `app.tmdb.api-key` | *(empty)* | TMDB API key — set via env var `TMDB_API_KEY` |
| `app.omdb.api-key` | *(empty)* | OMDb API key for IMDb/Rotten Tomatoes ratings — set via env var `OMDB_API_KEY` |
| `app.scheduler.cron` | `0 0 3 * * *` | Daily update check schedule |
| `features.ai-match.enabled` | `true` | Enables the AI match feature |
| `features.ai-match.mode` | `ALL` | `ALL` or `PREMIUM` account access mode |
| `features.ai-match.min-ratings` | `10` | Rated shows required before heuristic matching |
| `features.ai-match.providers` | `groq,gemini,openai,openrouter` | Comma-separated OpenAI-compatible provider fallback order |
| `features.ai-match.debug-logging` | `false` | When enabled, prompts and raw provider response bodies may be logged at DEBUG; API keys and Authorization headers are never logged |
| `features.ai-match.cache-ttl` | `P30D` | Match score cache lifetime |
| `features.ai-match.cooldown` | `PT5S` | Per-user, per-item POST cooldown |
| `features.ai-match.provider-cooldown` | `PT10M` | Provider cooldown after HTTP 5xx and hard failures |
| `features.ai-match.rate-limit-cooldown` | `PT2M` | Provider cooldown for HTTP 429 without `Retry-After` |
| `features.ai-match.max-reason-words` | `60` | Maximum words in a generated match reason |
| `features.ai-match.groq.max-total-tokens` | `7500` | Groq input-plus-completion token ceiling used to decide whether to retry a truncated response |
| `features.ai-match.llm-daily-limit` | `1000` | AI match computations per user per day |
| `features.ai-match.backfill.daily-limit` | `60` | Daily AI budget reserved for dossier backfill per user |
| `features.ai-match.backfill.meta-requests-per-run` | `5` | TMDB-only title metadata fetches per run (`AI_MATCH_BACKFILL_META_REQUESTS_PER_RUN`; cached 180 days; no AI budget used) |
| `features.ai-match.heuristic-weight` | `0.15` | Final score heuristic weight |
| `features.ai-match.llm-weight` | `0.85` | Final score LLM weight |

AI match provider environment variables:

| Provider | Default API base URL (override env var) | API key env var | Model env var | Timeout env var | Optional temperature env var | Get a key |
|---|---|---|---|---|---|---|
| Groq | `https://api.groq.com/openai/v1` (`GROQ_BASE_URL`) | `GROQ_API_KEY` | `GROQ_MODEL` | `GROQ_TIMEOUT` | `GROQ_TEMPERATURE` | [Groq console](https://console.groq.com/keys) |
| Gemini | `https://generativelanguage.googleapis.com/v1beta/openai` (`GEMINI_BASE_URL`) | `GEMINI_API_KEY` | `GEMINI_MODEL` | `GEMINI_TIMEOUT` | `GEMINI_TEMPERATURE` | [Google AI Studio](https://aistudio.google.com/app/apikey) |
| OpenAI | `https://api.openai.com/v1` (`OPENAI_BASE_URL`) | `OPENAI_API_KEY` | `OPENAI_MODEL` | `OPENAI_TIMEOUT` | `OPENAI_TEMPERATURE` | [OpenAI API keys](https://platform.openai.com/api-keys) |
| OpenRouter | `https://openrouter.ai/api/v1` (`OPENROUTER_BASE_URL`) | `OPENROUTER_API_KEY` | `OPENROUTER_MODEL` | `OPENROUTER_TIMEOUT` | `OPENROUTER_TEMPERATURE` | [OpenRouter keys](https://openrouter.ai/keys) |

Provider temperatures use `features.ai-match.<provider>.temperature`. Groq, Gemini, and OpenRouter default to `0.3`; OpenAI defaults to blank and omits the parameter. Override them with `GROQ_TEMPERATURE`, `GEMINI_TEMPERATURE`, `OPENROUTER_TEMPERATURE`, or `OPENAI_TEMPERATURE`. These settings also apply to user-provided clients. The API base URLs are configured by default. Each enabled provider also needs its API key and a model ID in environment variables; the app deliberately does not assume model IDs remain current. For local debugging, set `AI_MATCH_DEBUG_LOGGING=true` to enable DEBUG logging of prompts and raw response bodies. This can include title and rating data sent to the provider; never enable it in production unless that exposure is acceptable. API keys and Authorization headers are never logged. Set key, model, and optional temperature values in your local process environment or `.env` properties file, then restart Spring Boot.

To add another provider, add its environment-backed settings to `application.properties`, add it to `features.ai-match.providers`, and configure a named `OpenAiCompatibleClient` in `MatchProviderChain`. Providers missing a key or model are skipped. At startup, the active provider names are logged; if none are configured, the app warns that predictions are heuristic-only.

If `TMDB_API_KEY` is not set, metadata calls fall back to TVMaze where possible.

### AI Match backtest

The backtest runs with isolated storage under `target/ai-match-backtest/`; it does not edit the normal user files. Copy a local user's show JSON into `users/`, the matching movie JSON into `movies/`, and optionally `title-dossiers.json` into `users/`. `features.ai-match.backtest.delay` (environment variable `AI_MATCH_BACKTEST_DELAY`, default `PT0S`) inserts a pause between completed titles. Rate-limited predictions wait for the provider cooldown and retry the same title up to two times; if it remains rate-limited, the run aborts without adding a heuristic row for that title. For example:

```powershell
Copy-Item .\data\users\<user-id>.json .\target\ai-match-backtest\users\<user-id>.json
Copy-Item .\data\movies\<user-id>.json .\target\ai-match-backtest\movies\<user-id>.json
Copy-Item .\data\users\title-dossiers.json .\target\ai-match-backtest\users\title-dossiers.json
$env:SPRING_PROFILES_ACTIVE = "local,ai-match-backtest"
$env:AI_MATCH_BACKTEST_USER_ID = "<user-id>"
$env:AI_MATCH_BACKTEST_LIMIT = "30"
mvn spring-boot:run
```

The dossier file is optional; the backtest can generate missing dossiers when providers are configured. It records the raw heuristic and LLM percentages for each prediction, then reports accuracy and Brier scores for heuristic weights `0.0`, `0.15`, `0.4`, and `1.0` using only predictions with an LLM score (`blendN` in the summary log), plus a leave-one-out baseline Brier score that predicts the user's rated-at-or-above-threshold share from the remaining titles (50% if none remain). These comparisons reuse the same predictions and make no extra LLM calls.

Upload limits and configuration

- Default upload limits are controlled by environment variables (suitable for Docker/OCI):
  - UPLOAD_MAX_FILE_SIZE (e.g. "50MB") — maps to spring.servlet.multipart.max-file-size
  - UPLOAD_MAX_REQUEST_SIZE (e.g. "50MB") — maps to spring.servlet.multipart.max-request-size
  - MAX_SWALLOW_SIZE (bytes, e.g. 52428800) — maps to server.tomcat.max-swallow-size

Docker example (override limits at runtime):

```bash
docker run -e UPLOAD_MAX_FILE_SIZE=100MB -e UPLOAD_MAX_REQUEST_SIZE=100MB -e MAX_SWALLOW_SIZE=104857600 -p 8080:8080 tv-tracker
```

Docker Compose snippet:

```yaml
services:
  tv-tracker:
    image: tv-tracker:latest
    ports: ['8080:8080']
    environment:
      - UPLOAD_MAX_FILE_SIZE=100MB
      - UPLOAD_MAX_REQUEST_SIZE=100MB
      - MAX_SWALLOW_SIZE=104857600
```

OCI: provide `OMDB_API_KEY` as a runtime environment variable. For Container Instances, add it to the instance's Environment Variables. For a Compute VM running the app as a systemd service, put it in a protected environment file referenced by the service's `EnvironmentFile=` setting, then restart the service. For OKE, expose it to the Pod through a Kubernetes Secret using `secretKeyRef`. Prefer OCI Vault or another secret manager; do not commit the key in an image, manifest, or repository file.

API Endpoints

| Method | Path | Description |
|---|---|---|
| GET | `/api/shows` | List all tracked shows (optional `?status=` filter) |
| GET | `/api/shows/{id}` | Get single show |
| POST | `/api/shows` | Add show `{ tmdbId, tvmazeId }` |
| DELETE | `/api/shows/{id}` | Remove show |
| PATCH | `/api/shows/{id}/status` | Update watch status `{ status }` |
| PATCH | `/api/shows/{id}/seasons/{s}/episodes/{e}` | Toggle episode `{ watched }` |
| PATCH | `/api/shows/{id}/seasons/{s}` | Toggle entire season `{ watched }` |
| GET | `/api/shows/search?q=` | Search external APIs |
| GET | `/api/shows/popular?limit={n}` | Get up to `n` popular/trending shows from TMDB (unauthenticated) |
| GET | `/api/movies/search?q=` | Search movies in TMDB (unauthenticated) |
| GET | `/api/movies/details?tmdbId=` | Get movie details for a search preview (unauthenticated) |
| GET | `/api/movies` | List tracked movies (optional `?status=PLANNED` or `?status=WATCHED`) |
| GET | `/api/movies/{id}` | Get a tracked movie |
| POST | `/api/movies` | Track movie `{ tmdbId }` |
| PATCH | `/api/movies/{id}/status` | Update movie status `{ status }` |
| PATCH | `/api/movies/{id}/rating` | Set personal rating `{ personalRating }` |
| DELETE | `/api/movies/{id}` | Remove a tracked movie |
| PUT | `/api/movies/reorder` | Reorder tracked movies (JSON array of IDs) |
| POST | `/api/movies/{id}/refresh` | Refresh a movie's metadata |
| GET | `/api/data/export` | Download JSON backup |
| POST | `/api/data/import` | Upload JSON backup (multipart) |

Notes
- The app stores per-user data in `./data/users/{userId}.json`. For legacy single-file installs the app still supports a single JSON file (automatic migration planned).
- Imports keep the immediately previous version of each replaced data file in a sibling `.bak` file (for example `users/{userId}.json.bak` and `movies/{userId}.json.bak`). To restore a backup, stop the app, copy the desired `.bak` file over its matching `.json` file, then restart the app.
- Exports include saved show and season ratings. Imports make no metadata API calls; older backups still import, but any details or ratings they do not contain remain missing.
- To customize upload limits in production, set the environment variables shown above — do not edit the packaged JAR.
- Frontend file-size validation uses Vite env var `VITE_MAX_UPLOAD_BYTES` (bytes). Set this at build time if you want the client to enforce a different limit, e.g.: `VITE_MAX_UPLOAD_BYTES=104857600 npm run build`.
