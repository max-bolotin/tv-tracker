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

## Configuration

| Property | Default | Description |
|---|---|---|
| `app.storage.path` | `./data/users/` | Per-user JSON files directory (files named `<userId>.json`) |
| `app.tmdb.api-key` | *(empty)* | TMDB API key — set via env var `TMDB_API_KEY` |
| `app.scheduler.cron` | `0 0 3 * * *` | Daily update check schedule |
| `features.ai-match.enabled` | `true` | Enables the AI match feature |
| `features.ai-match.mode` | `ALL` | `ALL` or `PREMIUM` account access mode |
| `features.ai-match.min-ratings` | `10` | Rated shows required before heuristic matching |
| `features.ai-match.providers` | `groq,gemini,openai,openrouter` | Comma-separated OpenAI-compatible provider fallback order |
| `features.ai-match.debug-logging` | `false` | When enabled, logs provider/model, response status and parsed score/reason (never the prompt or API key) |
| `features.ai-match.cache-ttl` | `P30D` | Match score cache lifetime |
| `features.ai-match.cooldown` | `PT5S` | Per-user, per-item POST cooldown |
| `features.ai-match.provider-cooldown` | `PT10M` | Default provider cooldown after HTTP 429/5xx |
| `features.ai-match.llm-daily-limit` | `10` | Maximum LLM calls per user per day |
| `features.ai-match.heuristic-weight` | `0.6` | Final score heuristic weight |
| `features.ai-match.llm-weight` | `0.4` | Final score LLM weight |

AI match provider environment variables:

| Provider | Default API base URL (override env var) | API key env var | Model env var | Timeout env var | Get a key |
|---|---|---|---|---|---|
| Groq | `https://api.groq.com/openai/v1` (`GROQ_BASE_URL`) | `GROQ_API_KEY` | `GROQ_MODEL` | `GROQ_TIMEOUT` | [Groq console](https://console.groq.com/keys) |
| Gemini | `https://generativelanguage.googleapis.com/v1beta/openai` (`GEMINI_BASE_URL`) | `GEMINI_API_KEY` | `GEMINI_MODEL` | `GEMINI_TIMEOUT` | [Google AI Studio](https://aistudio.google.com/app/apikey) |
| OpenAI | `https://api.openai.com/v1` (`OPENAI_BASE_URL`) | `OPENAI_API_KEY` | `OPENAI_MODEL` | `OPENAI_TIMEOUT` | [OpenAI API keys](https://platform.openai.com/api-keys) |
| OpenRouter | `https://openrouter.ai/api/v1` (`OPENROUTER_BASE_URL`) | `OPENROUTER_API_KEY` | `OPENROUTER_MODEL` | `OPENROUTER_TIMEOUT` | [OpenRouter keys](https://openrouter.ai/keys) |

The API base URLs are configured by default. Each enabled provider also needs its API key and a model ID in environment variables; the app deliberately does not assume model IDs remain current. For local debugging, set `AI_MATCH_DEBUG_LOGGING=true` to log the provider/model, HTTP status, parsed percentage, confidence and short response reason. It does not log prompts, credentials or user identifiers. Set the key and model values in your local process environment or `.env` properties file, then restart Spring Boot. For example, provide `GROQ_API_KEY` and `GROQ_MODEL`, and/or `GEMINI_API_KEY` and `GEMINI_MODEL`; your existing API keys are not enough until a model ID is configured too.

To add another provider, add its environment-backed settings to `application.properties`, add it to `features.ai-match.providers`, and configure a named `OpenAiCompatibleClient` in `MatchProviderChain`. Providers missing a key or model are skipped. At startup, the active provider names are logged; if none are configured, the app warns that predictions are heuristic-only.

If `TMDB_API_KEY` is not set, metadata calls fall back to TVMaze where possible.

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

OCI (Compute / Container Instances): set the same environment variables in the container configuration or in your deployment manifest. For OCI Container Engine (OKE), include them in the Pod/Deployment env section.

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
