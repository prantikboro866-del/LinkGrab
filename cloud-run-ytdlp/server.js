const http = require("node:http");
const { execFile } = require("node:child_process");
const { promisify } = require("node:util");
const dns = require("node:dns").promises;
const net = require("node:net");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const crypto = require("node:crypto");

const execFileAsync = promisify(execFile);

const WORK_BASE = path.resolve(os.tmpdir(), "linkgrab_jobs");
fs.mkdirSync(WORK_BASE, { recursive: true });

const ALLOWED_FORMATS = new Set(["MP4", "MP3"]);
const ALLOWED_QUALITIES = new Set(["1080p", "720p", "360p", "320kbps", "256kbps"]);
const MAX_DURATION_SECONDS = 3600;
const MAX_BODY_BYTES = 32 * 1024;
const TEMP_FILE_TTL_MS = 30 * 60 * 1000;
const JOB_HISTORY_TTL_MS = 60 * 60 * 1000;
const SHARED_SECRET = process.env.LINKGRAB_API_SECRET || process.env.CLOUD_RUN_SHARED_SECRET || "";

const tempFiles = new Map();
const jobStore = new Map();

let runtimeDiagnosticsCache = {
  checkedAt: 0,
  ytDlpBin: "yt-dlp",
  ytDlpInstalled: false,
  ytDlpVersion: null,
  ffmpegBin: "ffmpeg",
  ffmpegInstalled: false,
  denoInstalled: false,
  denoVersion: null,
  supportsJsRuntimesFlag: false,
  jsRuntimeSummary: `node ${process.version}`,
};

class AppError extends Error {
  constructor(code, httpStatus, userMessage, logDetail = "") {
    super(userMessage);
    this.name = "AppError";
    this.code = code;
    this.httpStatus = httpStatus;
    this.userMessage = userMessage;
    this.logDetail = logDetail;
  }
}

function sanitizeFilename(name, fallbackExt = "mp4") {
  const base = path.basename(String(name || `output.${fallbackExt}`));
  const cleaned = base
    .replace(/[\r\n\0"\\/<>:|?*]+/g, "_")
    .replace(/^\.+/, "")
    .trim();
  return cleaned || `output.${fallbackExt}`;
}

function removeJobDirSafe(jobDir, jobId = "") {
  if (!jobDir) return;
  const resolved = path.resolve(jobDir);
  if (!resolved.startsWith(WORK_BASE + path.sep)) return;
  try {
    if (fs.existsSync(resolved)) {
      fs.rmSync(resolved, { recursive: true, force: true });
      console.log(`Cleanup completed${jobId ? `: job=${jobId}` : ""}`);
    }
  } catch (err) {
    console.error(`Cleanup warning${jobId ? ` job=${jobId}` : ""}:`, err.message);
  }
}

function cleanupExpiredEntries() {
  const now = Date.now();
  for (const [token, entry] of tempFiles.entries()) {
    if (entry.expiresAt <= now) {
      tempFiles.delete(token);
      removeJobDirSafe(entry.jobDir, entry.jobId);
    }
  }
  for (const [jobId, job] of jobStore.entries()) {
    if (now - job.updatedAtMs > JOB_HISTORY_TTL_MS) {
      jobStore.delete(jobId);
    }
  }
}

const cleanupTimer = setInterval(cleanupExpiredEntries, 5 * 60 * 1000);
cleanupTimer.unref();

async function probeBinary(cmd, args, timeoutMs = 5000) {
  try {
    const { stdout, stderr } = await execFileAsync(cmd, args, {
      timeout: timeoutMs,
      maxBuffer: 1024 * 1024,
    });
    return {
      ok: true,
      output: `${stdout || ""}\n${stderr || ""}`.trim(),
    };
  } catch (err) {
    return {
      ok: false,
      output: err.message || "",
    };
  }
}

function resolveFfmpegStaticPath() {
  try {
    const p = require("ffmpeg-static");
    return typeof p === "string" && p.trim() ? p : null;
  } catch {
    return null;
  }
}

async function resolveWorkingBinary(candidates, args) {
  const seen = new Set();
  for (const candidate of candidates) {
    if (!candidate || seen.has(candidate)) continue;
    seen.add(candidate);
    if (path.isAbsolute(candidate) && !fs.existsSync(candidate)) continue;
    const probe = await probeBinary(candidate, args);
    if (probe.ok) {
      return { bin: candidate, ok: true, output: probe.output };
    }
  }
  return { bin: candidates[candidates.length - 1], ok: false, output: "" };
}

async function refreshRuntimeDiagnostics(force = false) {
  const now = Date.now();
  if (!force && runtimeDiagnosticsCache.checkedAt > 0 && now - runtimeDiagnosticsCache.checkedAt < 60_000) {
    return runtimeDiagnosticsCache;
  }

  const ytDlpCandidates = [
    process.env.YTDLP_PATH,
    path.resolve(__dirname, "..", ".bin", "yt-dlp"),
    path.resolve(__dirname, ".bin", "yt-dlp"),
    path.resolve(__dirname, "..", ".ytdlp-venv", "bin", "yt-dlp"),
    "/opt/ytdlp-venv/bin/yt-dlp",
    "/usr/local/bin/yt-dlp",
    "yt-dlp",
  ];

  const ffmpegCandidates = [
    process.env.FFMPEG_PATH,
    "/usr/bin/ffmpeg",
    "/usr/local/bin/ffmpeg",
    "ffmpeg",
    resolveFfmpegStaticPath(),
    path.resolve(__dirname, "..", "node_modules", "ffmpeg-static", "ffmpeg"),
    path.resolve(__dirname, "node_modules", "ffmpeg-static", "ffmpeg"),
    path.resolve(__dirname, "..", ".bin", "ffmpeg"),
  ];

  const [ytDlpRes, ffmpegRes, denoVer] = await Promise.all([
    resolveWorkingBinary(ytDlpCandidates, ["--version"]),
    resolveWorkingBinary(ffmpegCandidates, ["-version"]),
    probeBinary("deno", ["--version"]),
  ]);

  const ytDlpHelp = ytDlpRes.ok ? await probeBinary(ytDlpRes.bin, ["--help"]) : { ok: false, output: "" };
  const ytDlpVersion = ytDlpRes.ok ? ytDlpRes.output.split(/\r?\n/)[0].trim() : null;
  const denoVersionLine = denoVer.ok
    ? denoVer.output.split(/\r?\n/).find((l) => l.toLowerCase().includes("deno")) || denoVer.output.split(/\r?\n/)[0]
    : null;
  const denoVersion = denoVersionLine ? denoVersionLine.trim() : null;
  const supportsJsRuntimesFlag = ytDlpHelp.ok && ytDlpHelp.output.includes("--js-runtimes");

  const runtimes = [];
  if (denoVer.ok) runtimes.push(denoVersion || "deno");
  runtimes.push(`node ${process.version}`);

  runtimeDiagnosticsCache = {
    checkedAt: now,
    ytDlpBin: ytDlpRes.bin,
    ytDlpInstalled: ytDlpRes.ok,
    ytDlpVersion,
    ffmpegBin: ffmpegRes.bin,
    ffmpegInstalled: ffmpegRes.ok,
    denoInstalled: denoVer.ok,
    denoVersion,
    supportsJsRuntimesFlag,
    jsRuntimeSummary: runtimes.join(", "),
  };

  return runtimeDiagnosticsCache;
}

function buildJsRuntimeArgs(diag) {
  if (!diag || !diag.supportsJsRuntimesFlag) return [];
  const runtimes = [];
  if (diag.denoInstalled) runtimes.push("deno");
  runtimes.push("node");
  return ["--js-runtimes", runtimes.join(",")];
}

function buildFfmpegArgs(diag) {
  if (!diag || !diag.ffmpegInstalled || !diag.ffmpegBin || diag.ffmpegBin === "ffmpeg") {
    return [];
  }
  return ["--ffmpeg-location", diag.ffmpegBin];
}

function isPrivateIp(ip) {
  const clean = String(ip || "").replace(/^\[|\]$/g, "");
  if (!net.isIP(clean)) return true;
  if (net.isIPv4(clean)) {
    const [a, b] = clean.split(".").map(Number);
    if (a === 0 || a === 10 || a === 127 || a >= 224) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    return false;
  }
  const normalized = clean.toLowerCase();
  return (
    normalized === "::" ||
    normalized === "::1" ||
    normalized.startsWith("fe80:") ||
    normalized.startsWith("fc") ||
    normalized.startsWith("fd") ||
    normalized.startsWith("::ffff:127.") ||
    normalized.startsWith("::ffff:10.") ||
    normalized.startsWith("::ffff:169.254.") ||
    normalized.startsWith("::ffff:192.168.")
  );
}

async function assertSafePublicUrl(rawUrl) {
  if (typeof rawUrl !== "string" || rawUrl.trim().length < 4 || rawUrl.length > 4096) {
    throw new AppError("INVALID_URL", 400, "Please enter a valid media URL.");
  }
  let parsed;
  try {
    parsed = new URL(rawUrl.trim());
  } catch {
    throw new AppError("INVALID_URL", 400, "Please enter a valid HTTP or HTTPS media URL.");
  }
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new AppError("INVALID_URL", 400, "Only HTTP and HTTPS media URLs are supported.");
  }
  const host = parsed.hostname.toLowerCase();
  const bareHost = host.replace(/^\[|\]$/g, "");
  if (
    host === "localhost" ||
    host.endsWith(".local") ||
    host.endsWith(".internal") ||
    host === "metadata.google.internal"
  ) {
    throw new AppError("INVALID_URL", 400, "Internal or private hostnames are not allowed.");
  }
  if (net.isIP(bareHost)) {
    if (isPrivateIp(bareHost)) {
      throw new AppError("INVALID_URL", 400, "Private or loopback IP addresses are not allowed.");
    }
    return parsed.toString();
  }
  let records;
  try {
    records = await dns.lookup(bareHost, { all: true });
  } catch (err) {
    throw new AppError(
      "INVALID_URL",
      400,
      "Unable to resolve the hostname for this URL.",
      err.message
    );
  }
  if (!records.length || records.some((r) => isPrivateIp(r.address))) {
    throw new AppError("INVALID_URL", 400, "Private or loopback destinations are not allowed.");
  }
  return parsed.toString();
}

function sendJson(res, statusCode, payload, method = "GET") {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
    "Cache-Control": "no-store",
  });
  if (method === "HEAD") {
    res.end();
  } else {
    res.end(body);
  }
}

function sendError(res, err, contextLabel = "request", jobId = "") {
  const appErr = classifyError(err);
  const logPrefix = jobId ? `[job=${jobId}] ` : "";
  console.error(
    `${logPrefix}${contextLabel} failed: code=${appErr.code} status=${appErr.httpStatus} detail=${appErr.logDetail || err?.stderr || err?.message || "unknown"}`
  );
  return sendJson(res, appErr.httpStatus, {
    success: false,
    error: {
      code: appErr.code,
      message: appErr.userMessage,
    },
  });
}

function classifyError(err) {
  if (err instanceof AppError) return err;

  const stderrText = typeof err?.stderr === "string" ? err.stderr : "";
  const stdoutText = typeof err?.stdout === "string" ? err.stdout : "";
  // Strip Node execFile's "Command failed: <cmd ...>" line so CLI flags like "--max-filesize" never trigger false matches.
  const messageWithoutCmd =
    typeof err?.message === "string"
      ? err.message.replace(/^Command failed:[^\n]*\n?/i, "")
      : "";

  const diagnosticText = [stderrText, stdoutText, messageWithoutCmd]
    .filter((v) => typeof v === "string" && v.trim())
    .join(" | ");
  const rawDetail = diagnosticText || (typeof err?.message === "string" ? err.message : "");
  const lower = diagnosticText.toLowerCase();

  if (err?.code === "ENOENT" && String(err?.message || rawDetail).toLowerCase().includes("yt-dlp")) {
    return new AppError(
      "YTDLP_UNAVAILABLE",
      503,
      "Media extractor is currently unavailable on the server.",
      rawDetail
    );
  }
  if (lower.includes("ffmpeg") && (lower.includes("not found") || lower.includes("enoent"))) {
    return new AppError(
      "FFMPEG_UNAVAILABLE",
      503,
      "Audio conversion tool (FFmpeg) is unavailable on the server.",
      rawDetail
    );
  }
  if (err?.killed || lower.includes("etimedout") || lower.includes("timed out")) {
    return new AppError(
      "DOWNLOAD_TIMEOUT",
      504,
      "Media processing timed out. Please retry or choose a lower quality.",
      rawDetail
    );
  }
  if (
    lower.includes("file is larger than max-filesize") ||
    lower.includes("larger than max-filesize") ||
    /(?:^|[^-])max-filesize\s+exceeded/i.test(diagnosticText)
  ) {
    return new AppError(
      "FILE_TOO_LARGE",
      413,
      "This media file exceeds the 500 MB safety limit. Try a lower quality or MP3 format.",
      rawDetail
    );
  }
  if (lower.includes("60-minute limit") || lower.includes("exceeds 60-minute")) {
    return new AppError(
      "MEDIA_TOO_LONG",
      400,
      "This media exceeds the 60-minute safety duration limit.",
      rawDetail
    );
  }
  if (
    lower.includes("sign in to confirm") ||
    lower.includes("confirm you're not a bot") ||
    lower.includes("confirm you’re not a bot")
  ) {
    return new AppError(
      "YTDLP_BOT_CHECK",
      422,
      "YouTube requested bot verification from the server IP. Please retry in a moment or try another link.",
      rawDetail
    );
  }
  if (lower.includes("http error 403") || lower.includes("403: forbidden")) {
    return new AppError(
      "YTDLP_FORBIDDEN",
      422,
      "Media source blocked this server download request (HTTP 403). Please try again.",
      rawDetail
    );
  }
  if (lower.includes("requested format is not available")) {
    return new AppError(
      "FORMAT_UNAVAILABLE",
      422,
      "Requested format or quality is unavailable for this media. Try another quality.",
      rawDetail
    );
  }
  if (
    lower.includes("failed to extract any player response") ||
    lower.includes("unsupported url") ||
    lower.includes("video unavailable") ||
    lower.includes("this video is unavailable") ||
    lower.includes("private video") ||
    lower.includes("unable to extract") ||
    lower.includes("error:")
  ) {
    return new AppError(
      "YTDLP_EXTRACTION_FAILED",
      422,
      "Unable to extract media information from this URL. Please check the link and try again.",
      rawDetail
    );
  }

  return new AppError(
    "DOWNLOAD_FAILED",
    500,
    "Unable to process this media request right now. Please try again.",
    rawDetail
  );
}

function verifySecret(req) {
  if (!SHARED_SECRET) return true;
  const token = String(req.headers["x-linkgrab-secret"] || "");
  const a = Buffer.from(token, "utf8");
  const b = Buffer.from(SHARED_SECRET, "utf8");
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    let total = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        reject(new AppError("PAYLOAD_TOO_LARGE", 413, "Request body too large."));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (!chunks.length) {
        resolve({});
        return;
      }
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      } catch {
        reject(new AppError("INVALID_JSON", 400, "Invalid JSON request body."));
      }
    });
    req.on("error", reject);
  });
}

function buildPublicBaseUrl(req) {
  const protoHeader = String(req.headers["x-forwarded-proto"] || "https").split(",")[0].trim();
  const hostHeader = String(req.headers["x-forwarded-host"] || req.headers.host || "").split(",")[0].trim();
  if (!hostHeader) return "";
  return `${protoHeader}://${hostHeader}`;
}

function mimeTypeForFormat(format) {
  return format === "MP3" ? "audio/mpeg" : "video/mp4";
}

function updateJobRecord(jobId, patch) {
  const existing = jobStore.get(jobId) || {
    jobId,
    status: "queued",
    createdAtMs: Date.now(),
  };
  const updated = {
    ...existing,
    ...patch,
    updatedAtMs: Date.now(),
  };
  jobStore.set(jobId, updated);
  return updated;
}

async function runExtract(body) {
  const safeUrl = await assertSafePublicUrl(body?.url);
  const diag = await refreshRuntimeDiagnostics();
  if (!diag.ytDlpInstalled) {
    throw new AppError("YTDLP_UNAVAILABLE", 503, "Media extractor is not installed on the server.");
  }

  const parsedHost = new URL(safeUrl).hostname;
  console.log(`URL received (extract): host=${parsedHost} yt-dlp version=${diag.ytDlpVersion}`);

  const args = [
    "--dump-single-json",
    "--no-warnings",
    "--flat-playlist",
    ...buildJsRuntimeArgs(diag),
    "--",
    safeUrl,
  ];

  let stdout;
  try {
    ({ stdout } = await execFileAsync(diag.ytDlpBin, args, {
      timeout: 60_000,
      maxBuffer: 8 * 1024 * 1024,
    }));
  } catch (err) {
    throw classifyError(err);
  }

  let meta;
  try {
    meta = JSON.parse(stdout);
  } catch (err) {
    throw new AppError(
      "YTDLP_EXTRACTION_FAILED",
      422,
      "Unable to parse media metadata for this URL.",
      err.message
    );
  }

  const duration = Number(meta.duration || 0);
  if (duration > MAX_DURATION_SECONDS) {
    throw new AppError("MEDIA_TOO_LONG", 400, "Media exceeds 60-minute limit.");
  }

  const entries = Array.isArray(meta.entries)
    ? meta.entries.slice(0, 50).map((e, idx) => ({
        id: String(e.id || `item_${idx}`),
        title: String(e.title || `Track ${idx + 1}`).slice(0, 280),
        durationText: e.duration_string || "--:--",
        url: e.url || e.webpage_url || safeUrl,
      }))
    : [];

  return {
    title: String(meta.title || "Untitled Media").slice(0, 280),
    uploader: String(meta.uploader || meta.channel || "Unknown").slice(0, 180),
    durationSeconds: duration || null,
    thumbnail: meta.thumbnail || null,
    sourceHost: parsedHost,
    playlistItems: entries,
    formats: [
      { format: "MP4", quality: "1080p", available: true },
      { format: "MP4", quality: "720p", available: true },
      { format: "MP4", quality: "360p", available: true },
      { format: "MP3", quality: "320kbps", available: true },
      { format: "MP3", quality: "256kbps", available: true },
    ],
  };
}

async function runDownloadToJobDir(body, jobId) {
  const jobDir = path.resolve(WORK_BASE, jobId);
  if (!jobDir.startsWith(WORK_BASE + path.sep)) {
    throw new AppError("DOWNLOAD_FAILED", 500, "Invalid workspace path.");
  }
  fs.mkdirSync(jobDir, { recursive: true });
  updateJobRecord(jobId, { status: "queued" });
  console.log(`Job created: job=${jobId}`);

  try {
    const safeUrl = await assertSafePublicUrl(body?.url);
    const requestedFormat =
      typeof body?.format === "string" ? body.format.trim().toUpperCase() : "MP4";
    if (!ALLOWED_FORMATS.has(requestedFormat)) {
      throw new AppError("UNSUPPORTED_FORMAT", 400, "Only MP3 and MP4 formats are supported.");
    }
    const format = requestedFormat;
    const defaultQuality = format === "MP3" ? "320kbps" : "720p";
    const quality = ALLOWED_QUALITIES.has(body?.quality) ? body.quality : defaultQuality;

    const diag = await refreshRuntimeDiagnostics();
    if (!diag.ytDlpInstalled) {
      throw new AppError("YTDLP_UNAVAILABLE", 503, "Media extractor is not available on the server.");
    }
    if (format === "MP3" && !diag.ffmpegInstalled) {
      throw new AppError("FFMPEG_UNAVAILABLE", 503, "FFmpeg is required for MP3 conversion.");
    }

    const host = new URL(safeUrl).hostname;
    console.log(`URL received: job=${jobId} host=${host} format=${format} quality=${quality}`);
    console.log(`yt-dlp version: ${diag.ytDlpVersion} (js_runtime=${diag.jsRuntimeSummary})`);

    updateJobRecord(jobId, { status: "processing", format, quality });
    console.log(`Download started: job=${jobId} format=${format} quality=${quality}`);

    const outTemplate = path.join(jobDir, "output.%(ext)s");
    const args = [
      "--no-warnings",
      "--no-playlist",
      "--max-filesize",
      "500M",
      ...buildJsRuntimeArgs(diag),
      ...buildFfmpegArgs(diag),
      "-o",
      outTemplate,
    ];

    if (format === "MP3") {
      const audioBitrate = quality === "256kbps" ? "256K" : "320K";
      args.push(
        "-f",
        "bestaudio[ext=m4a]/bestaudio[ext=webm]/bestaudio/best",
        "-x",
        "--audio-format",
        "mp3",
        "--audio-quality",
        audioBitrate
      );
    } else {
      const height = quality === "1080p" ? 1080 : quality === "360p" ? 360 : 720;
      args.push(
        "-f",
        `bestvideo[ext=mp4][height<=${height}][filesize<?500M]+bestaudio[ext=m4a]/bestvideo[height<=${height}][filesize<?500M]+bestaudio/best[height<=${height}][filesize<?500M]/bestvideo[ext=mp4][height<=${height}]+bestaudio[ext=m4a]/bestvideo[height<=${height}]+bestaudio/best[height<=${height}]/best`,
        "--merge-output-format",
        "mp4"
      );
    }
    args.push("--", safeUrl);

    await execFileAsync(diag.ytDlpBin, args, {
      timeout: 240_000,
      maxBuffer: 8 * 1024 * 1024,
    });

    const expectedExt = format === "MP3" ? ".mp3" : ".mp4";
    const files = fs.readdirSync(jobDir).filter((f) => f.toLowerCase().endsWith(expectedExt));
    if (!files.length) {
      throw new AppError(
        "YTDLP_EXTRACTION_FAILED",
        422,
        `Unable to produce a ${format} file for this URL.`
      );
    }

    const rawFileName = files[0];
    const outputPath = path.resolve(jobDir, rawFileName);
    if (!outputPath.startsWith(jobDir + path.sep)) {
      throw new AppError("DOWNLOAD_FAILED", 500, "Invalid output file path.");
    }

    const stat = fs.statSync(outputPath);
    const safeFileName = sanitizeFilename(rawFileName, format.toLowerCase());
    console.log(
      `Download completed: job=${jobId} file=${safeFileName} bytes=${stat.size}`
    );
    updateJobRecord(jobId, { status: "completed", fileName: safeFileName, bytes: stat.size });

    return { jobId, jobDir, outputPath, fileName: safeFileName, format, quality };
  } catch (err) {
    const appErr = classifyError(err);
    updateJobRecord(jobId, {
      status: "failed",
      errorCode: appErr.code,
      errorMessage: appErr.userMessage,
    });
    removeJobDirSafe(jobDir, jobId);
    throw appErr;
  }
}

function streamFileAndCleanup(res, outputPath, jobDir, contentType, fileName, jobId = "") {
  const stat = fs.statSync(outputPath);
  const safeName = sanitizeFilename(fileName);
  let cleaned = false;
  const cleanup = () => {
    if (cleaned) return;
    cleaned = true;
    removeJobDirSafe(jobDir, jobId);
  };

  res.writeHead(200, {
    "Content-Type": contentType,
    "Content-Length": stat.size,
    "Content-Disposition": `attachment; filename="${safeName}"`,
  });

  const stream = fs.createReadStream(outputPath);
  stream.on("error", (err) => {
    console.error(`Stream read error job=${jobId}:`, err.message);
    cleanup();
    if (!res.headersSent) {
      sendJson(res, 500, {
        success: false,
        error: {
          code: "STREAM_READ_FAILED",
          message: "Failed to read prepared media file.",
        },
      });
    } else {
      res.destroy();
    }
  });
  res.on("close", cleanup);
  res.on("finish", cleanup);
  stream.pipe(res);
}

const server = http.createServer(async (req, res) => {
  const method = (req.method || "GET").toUpperCase();
  const pathname = new URL(req.url || "/", "http://localhost").pathname;

  if ((method === "GET" || method === "HEAD") && pathname === "/") {
    return sendJson(
      res,
      200,
      {
        status: "success",
        message: "LinkGrab API is running!",
      },
      method
    );
  }

  if ((method === "GET" || method === "HEAD") && pathname === "/health") {
    const diag = await refreshRuntimeDiagnostics();
    const allReady = diag.ytDlpInstalled && diag.ffmpegInstalled;
    return sendJson(
      res,
      allReady ? 200 : 503,
      {
        status: allReady ? "ok" : "degraded",
        yt_dlp: diag.ytDlpInstalled ? "installed" : "missing",
        ffmpeg: diag.ffmpegInstalled ? "installed" : "missing",
      },
      method
    );
  }

  if ((method === "GET" || method === "HEAD") && pathname === "/diagnostics") {
    const diag = await refreshRuntimeDiagnostics(true);
    const allReady = diag.ytDlpInstalled && diag.ffmpegInstalled;
    return sendJson(
      res,
      allReady ? 200 : 503,
      {
        status: allReady ? "ok" : "degraded",
        yt_dlp_version: diag.ytDlpVersion || "missing",
        ffmpeg_available: diag.ffmpegInstalled,
        node_version: process.version,
        js_runtime: diag.jsRuntimeSummary,
        uptime_seconds: Math.floor(process.uptime()),
      },
      method
    );
  }

  if (method === "GET" && pathname.startsWith("/jobs/")) {
    const jobId = pathname.slice("/jobs/".length);
    const job = jobStore.get(jobId);
    if (!job) {
      return sendJson(res, 404, {
        success: false,
        error: {
          code: "JOB_NOT_FOUND",
          message: "Download job not found or expired.",
        },
      });
    }
    return sendJson(res, 200, {
      success: true,
      job: {
        jobId: job.jobId,
        status: job.status,
        format: job.format || null,
        quality: job.quality || null,
        downloadUrl: job.downloadUrl || null,
        error: job.errorCode
          ? { code: job.errorCode, message: job.errorMessage }
          : null,
      },
    });
  }

  if (method === "GET" && pathname.startsWith("/files/")) {
    const token = pathname.slice("/files/".length);
    const entry = tempFiles.get(token);
    if (!entry || entry.expiresAt <= Date.now() || !fs.existsSync(entry.outputPath)) {
      if (entry) {
        tempFiles.delete(token);
        removeJobDirSafe(entry.jobDir, entry.jobId);
      }
      return sendJson(res, 404, {
        success: false,
        error: {
          code: "DOWNLOAD_EXPIRED",
          message: "Download link expired or not found.",
        },
      });
    }
    tempFiles.delete(token);
    return streamFileAndCleanup(
      res,
      entry.outputPath,
      entry.jobDir,
      mimeTypeForFormat(entry.format),
      entry.fileName,
      entry.jobId
    );
  }

  if (method === "POST" && (pathname === "/extract" || pathname === "/fetchMediaInfo")) {
    if (!verifySecret(req)) {
      return sendJson(res, 401, {
        success: false,
        error: { code: "UNAUTHORIZED", message: "Unauthorized request." },
      });
    }
    try {
      const body = await readJsonBody(req);
      const data = await runExtract(body);
      return sendJson(res, 200, data);
    } catch (err) {
      return sendError(res, err, "extract");
    }
  }

  if (method === "POST" && pathname === "/download") {
    if (!verifySecret(req)) {
      return sendJson(res, 401, {
        success: false,
        error: { code: "UNAUTHORIZED", message: "Unauthorized request." },
      });
    }
    const jobId = crypto.randomUUID();
    try {
      const body = await readJsonBody(req);
      const result = await runDownloadToJobDir(body, jobId);
      return streamFileAndCleanup(
        res,
        result.outputPath,
        result.jobDir,
        mimeTypeForFormat(result.format),
        result.fileName,
        jobId
      );
    } catch (err) {
      return sendError(res, err, "download", jobId);
    }
  }

  if (method === "POST" && pathname === "/createDownload") {
    if (!verifySecret(req)) {
      return sendJson(res, 401, {
        success: false,
        error: { code: "UNAUTHORIZED", message: "Unauthorized request." },
      });
    }
    const jobId = crypto.randomUUID();
    try {
      const body = await readJsonBody(req);
      const result = await runDownloadToJobDir(body, jobId);
      const token = crypto.randomBytes(24).toString("hex");
      const baseUrl = buildPublicBaseUrl(req);
      const downloadUrl = `${baseUrl}/files/${token}`;
      tempFiles.set(token, {
        ...result,
        expiresAt: Date.now() + TEMP_FILE_TTL_MS,
      });
      updateJobRecord(jobId, { downloadUrl });
      return sendJson(res, 200, {
        success: true,
        jobId,
        status: "completed",
        downloadUrl,
        storagePath: `temp/${token}/${result.fileName}`,
      });
    } catch (err) {
      return sendError(res, err, "createDownload", jobId);
    }
  }

  return sendJson(
    res,
    404,
    {
      success: false,
      error: {
        code: "NOT_FOUND",
        message: "Endpoint not found.",
      },
    },
    method
  );
});

const port = Number(process.env.PORT || 10000);
if (!Number.isInteger(port) || port < 1 || port > 65535) {
  throw new RangeError("PORT must be an integer between 1 and 65535");
}

server.listen(port, "0.0.0.0", async () => {
  const diag = await refreshRuntimeDiagnostics(true);
  console.log(`yt-dlp version: ${diag.ytDlpVersion || "NOT INSTALLED"}`);
  console.log(`FFmpeg available: ${diag.ffmpegInstalled}`);
  console.log(`JS runtime: ${diag.jsRuntimeSummary}`);
  console.log(`LinkGrab API listening on 0.0.0.0:${port}`);
});

let shuttingDown = false;
function shutdown(signal) {
  if (shuttingDown) return;
  shuttingDown = true;
  console.log(`${signal} received; closing HTTP server`);

  const shutdownTimeout = setTimeout(() => {
    console.error("HTTP server did not close before shutdown timeout");
    process.exit(1);
  }, 5000);
  shutdownTimeout.unref();

  server.close((error) => {
    clearTimeout(shutdownTimeout);
    if (error) {
      console.error("Failed to close HTTP server:", error);
      process.exit(1);
      return;
    }
    process.exit(0);
  });
  server.closeAllConnections?.();
}

process.on("SIGTERM", () => shutdown("SIGTERM"));
process.on("SIGINT", () => shutdown("SIGINT"));
