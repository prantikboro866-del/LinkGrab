# LinkGrab v1.0

LinkGrab is a Material 3 Jetpack Compose Android application backed by Firebase Authentication (Google Sign-In via Jetpack Credential Manager) and Cloud Firestore, paired with a Render Web Service Docker backend (`yt-dlp[default]` + `deno` + `ffmpeg`).

## Features
- **Dark & Light Glassmorphism UI**: Deep navy (`#050816`) radial-glow aesthetic with gradient typography, loading skeletons, snackbar notifications, and persisted theme preference.
- **Google Sign-In & Auth Gating**: Credential Manager `GetSignInWithGoogleOption` + silent auto sign-in (`GetGoogleIdOption`), legal copyright acknowledgment, and isolated per-user Firestore data.
- **URL Inspection & SSRF Protection**: Blocks `localhost`, loopback, private RFC1918, and link-local/metadata IP addresses both at input validation and DNS resolution.
- **Direct Media Downloads & Render `yt-dlp` Backend**: Inspects direct MP4/MP3 links and delegates YouTube/playlist extraction and transcoding (MP4 `1080p`/`720p`/`360p` and MP3 `320kbps`/`256kbps`) to the Dockerized Render Web Service.
- **Render API Diagnostics**: Built-in `ApiHealthDiagnosticScreen` verifies `GET /`, `GET /health`, and `GET /diagnostics` with cold-start awareness.
- **Real-Time Firestore Job Tracking & History**: Syncs job state (`queued -> processing -> ready | failed`), enforces a 10 downloads/hour per-user rate limit, and supports re-download, open, and delete actions.

## Setup & Deployment

1. **Firebase Project & Auth**
   - Enable **Google Sign-In** in Firebase Authentication.
   - Ensure **Cloud Firestore** is enabled and deploy rules:
     ```bash
     firebase deploy --only firestore:rules,firestore:indexes
     ```
2. **Deploy Render Web Service (Docker)**
   - Service Type: **Web Service**
   - Environment / Runtime: **Docker** (`./Dockerfile` or `render.yaml`)
   - Health Check Path: `/health`
   - Optional Secret Env Var: `LINKGRAB_API_SECRET`
3. **Configure Android API Base URL**
   - Centralized in `.env.example` (`API_BASE_URL=https://linkgrab-1.onrender.com`), exposed via `BuildConfig.API_BASE_URL` and `UserSettings.DEFAULT_BACKEND_BASE_URL`.
