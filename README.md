# LinkGrab v1.0

LinkGrab is a Material 3 Jetpack Compose Android application backed by Firebase Authentication (Google Sign-In via Jetpack Credential Manager) and Cloud Firestore, paired with an optional Cloud Functions + Cloud Run (`yt-dlp` + `ffmpeg`) backend.

## Features
- **Dark & Light Glassmorphism UI**: Deep navy (`#050816`) radial-glow aesthetic with gradient typography, loading skeletons, snackbar notifications, and persisted theme preference.
- **Google Sign-In & Auth Gating**: Credential Manager `GetSignInWithGoogleOption` + silent auto sign-in (`GetGoogleIdOption`), legal copyright acknowledgment, and isolated per-user Firestore data.
- **URL Inspection & SSRF Protection**: Blocks `localhost`, loopback, private RFC1918, and link-local/metadata IP addresses both at input validation and DNS resolution.
- **Direct Media Downloads & Optional `yt-dlp` Cloud Run**: Inspects direct MP4/MP3/M4A links and oEmbed/OpenGraph metadata natively, streams downloads to `Downloads/LinkGrab` via `MediaStore`, and supports delegating platform/playlist transcoding to your Cloud Run `yt-dlp` backend.
- **Real-Time Firestore Job Tracking & History**: Syncs job state (`queued -> processing -> ready | failed`), enforces a 10 downloads/hour per-user rate limit, and supports re-download, open, and delete actions.

## Setup & Deployment

1. **Firebase Project & Auth**
   - Enable **Google Sign-In** in Firebase Authentication.
   - Ensure **Cloud Firestore** and **Cloud Storage** (optional, for Cloud Functions temporary outputs with a 1-hour lifecycle delete rule) are enabled on the Blaze plan if deploying Cloud Functions.
2. **Deploy Security Rules**
   ```bash
   firebase deploy --only firestore:rules,firestore:indexes,storage
   ```
3. **Deploy Optional Cloud Run `yt-dlp` Service**
   ```bash
   cd cloud-run-ytdlp
   gcloud run deploy linkgrab-ytdlp --source . --region asia-southeast1 --no-allow-unauthenticated
   ```
4. **Deploy Cloud Functions (2nd Gen, Node 20)**
   ```bash
   cd functions && npm install
   YTDLP_SERVICE_URL="https://your-cloud-run-url" firebase deploy --only functions
   ```
   Paste the deployed Cloud Functions base URL into **LinkGrab -> Settings -> yt-dlp Cloud Functions / Cloud Run URL**.
5. **Run Locally with Firebase Emulator Suite**
   ```bash
   firebase emulators:start --only firestore --project demo-no-project
   FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.test.js
   ```
