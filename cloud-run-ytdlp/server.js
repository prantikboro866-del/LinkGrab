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
const SHARED_SECRET = process.env.CLOUD_RUN_SHARED_SECRET || "";

const tempFiles = new Map();

function cleanupExpiredTempFiles() {
  const now = Date.now();
  for (const [token, entry] of tempFiles.entries()) {
    if (entry.expiresAt <= now) {
      tempFiles.delete(token);
      fs.rmSync(entry.jobDir, { recursive: true, force: true });
    }
  }
}

const cleanupTimer = setInterval(cleanupExpiredTempFiles, 5 * 60 * 1000);
cleanupTimer.unref();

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
  if (typeof rawUrl !== "string" || rawUrl.length < 4 || rawUrl.length > 4096) {
    throw new Error("Invalid URL length");
  }
  const parsed = new URL(rawUrl);
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error("Only http and https schemes are allowed");
  }
  const host = parsed.hostname.toLowerCase();
  const bareHost = host.replace(/^\[|\]$/g, "");
  if (
    host === "localhost" ||
    host.endsWith(".local") ||
    host.endsWith(".internal") ||
    host === "metadata.google.internal"
  ) {
    throw new Error("Blocked internal hostname");
  }
  if (net.isIP(bareHost)) {
    if (isPrivateIp(bareHost)) {
      throw new Error("Blocked private or loopback destination");
    }
    return parsed.toString();
  }
  const records = await dns.lookup(bareHost, { all: true });
  if (!records.length || records.some((r) => isPrivateIp(r.address))) {
    throw new Error("Blocked private or loopback destination");
  }
  return parsed.toString();
}

function sendJson(res, statusCode, payload, method = "GET") {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
  });
  if (method === "HEAD") {
    res.end();
  } else {
    res.end(body);
  }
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
        reject(new Error("Request body too large"));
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
        reject(new Error("Invalid JSON request body"));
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

async function runExtract(body) {
  const safeUrl = await assertSafePublicUrl(body?.url);
  const { stdout } = await execFileAsync(
    "yt-dlp",
    ["--dump-single-json", "--no-warnings", "--flat-playlist", "--", safeUrl],
    { timeout: 45000, maxBuffer: 8 * 1024 * 1024 }
  );
  const meta = JSON.parse(stdout);
  const duration = Number(meta.duration || 0);
  if (duration > MAX_DURATION_SECONDS) {
    throw new Error("Media exceeds 60-minute limit");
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
    sourceHost: new URL(safeUrl).hostname,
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

async function runDownloadToJobDir(body) {
  const jobDir = path.resolve(WORK_BASE, crypto.randomUUID());
  if (!jobDir.startsWith(WORK_BASE + path.sep)) {
    throw new Error("Invalid job path");
  }
  fs.mkdirSync(jobDir, { recursive: true });

  try {
    const safeUrl = await assertSafePublicUrl(body?.url);
    const requestedFormat =
      typeof body?.format === "string" ? body.format.trim().toUpperCase() : "MP4";
    if (!ALLOWED_FORMATS.has(requestedFormat)) {
      throw new Error("Only MP3 and MP4 formats are supported");
    }
    const format = requestedFormat;
    const quality = ALLOWED_QUALITIES.has(body?.quality) ? body.quality : "720p";

    const outTemplate = path.join(jobDir, "output.%(ext)s");
    const args = ["--no-warnings", "--no-playlist", "--max-filesize", "500M", "-o", outTemplate];

    if (format === "MP3") {
      const audioBitrate = quality === "256kbps" ? "256K" : "320K";
      args.push("-x", "--audio-format", "mp3", "--audio-quality", audioBitrate);
    } else {
      const height = quality === "1080p" ? 1080 : quality === "360p" ? 360 : 720;
      args.push(
        "-f",
        `bestvideo[height<=${height}]+bestaudio/best[height<=${height}]/best`,
        "--merge-output-format",
        "mp4"
      );
    }
    args.push("--", safeUrl);

    await execFileAsync("yt-dlp", args, { timeout: 240000 });
    const expectedExt = format === "MP3" ? ".mp3" : ".mp4";
    const files = fs.readdirSync(jobDir).filter((f) => f.toLowerCase().endsWith(expectedExt));
    if (!files.length) throw new Error(`No ${format} output file produced`);

    const outputPath = path.resolve(jobDir, files[0]);
    if (!outputPath.startsWith(jobDir + path.sep)) {
      throw new Error("Unsafe output path");
    }

    return { jobDir, outputPath, fileName: files[0], format };
  } catch (err) {
    fs.rmSync(jobDir, { recursive: true, force: true });
    throw err;
  }
}

function streamFileAndCleanup(res, outputPath, jobDir, contentType, fileName) {
  const stat = fs.statSync(outputPath);
  let cleaned = false;
  const cleanup = () => {
    if (cleaned) return;
    cleaned = true;
    fs.rmSync(jobDir, { recursive: true, force: true });
  };

  res.writeHead(200, {
    "Content-Type": contentType,
    "Content-Length": stat.size,
    "Content-Disposition": `attachment; filename="${fileName.replace(/"/g, "")}"`,
  });

  const stream = fs.createReadStream(outputPath);
  stream.on("error", () => {
    cleanup();
    if (!res.headersSent) {
      sendJson(res, 500, { error: "Failed to read output file" });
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
    return sendJson(res, 200, {
      status: "success",
      message: "LinkGrab API is running!",
    }, method);
  }

  if ((method === "GET" || method === "HEAD") && pathname === "/health") {
    return sendJson(res, 200, { status: "ok" }, method);
  }

  if (method === "GET" && pathname.startsWith("/files/")) {
    const token = pathname.slice("/files/".length);
    const entry = tempFiles.get(token);
    if (!entry || entry.expiresAt <= Date.now() || !fs.existsSync(entry.outputPath)) {
      if (entry) {
        tempFiles.delete(token);
        fs.rmSync(entry.jobDir, { recursive: true, force: true });
      }
      return sendJson(res, 404, { error: "Download link expired or not found" });
    }
    tempFiles.delete(token);
    return streamFileAndCleanup(
      res,
      entry.outputPath,
      entry.jobDir,
      mimeTypeForFormat(entry.format),
      entry.fileName
    );
  }

  if (method === "POST" && (pathname === "/extract" || pathname === "/fetchMediaInfo")) {
    if (!verifySecret(req)) {
      return sendJson(res, 401, { error: "Unauthorized" });
    }
    try {
      const body = await readJsonBody(req);
      const data = await runExtract(body);
      return sendJson(res, 200, data);
    } catch (err) {
      return sendJson(res, 400, { error: err.message || "Metadata extraction failed" });
    }
  }

  if (method === "POST" && pathname === "/download") {
    if (!verifySecret(req)) {
      return sendJson(res, 401, { error: "Unauthorized" });
    }
    try {
      const body = await readJsonBody(req);
      const result = await runDownloadToJobDir(body);
      return streamFileAndCleanup(
        res,
        result.outputPath,
        result.jobDir,
        mimeTypeForFormat(result.format),
        result.fileName
      );
    } catch (err) {
      return sendJson(res, 400, { error: err.message || "Download failed" });
    }
  }

  if (method === "POST" && pathname === "/createDownload") {
    if (!verifySecret(req)) {
      return sendJson(res, 401, { error: "Unauthorized" });
    }
    try {
      const body = await readJsonBody(req);
      const result = await runDownloadToJobDir(body);
      const token = crypto.randomBytes(24).toString("hex");
      tempFiles.set(token, {
        ...result,
        expiresAt: Date.now() + TEMP_FILE_TTL_MS,
      });
      const baseUrl = buildPublicBaseUrl(req);
      const downloadUrl = `${baseUrl}/files/${token}`;
      return sendJson(res, 200, {
        downloadUrl,
        storagePath: `temp/${token}/${result.fileName}`,
      });
    } catch (err) {
      return sendJson(res, 400, { error: err.message || "Download failed" });
    }
  }

  return sendJson(res, 404, { status: "error", message: "Not found" }, method);
});

const port = Number(process.env.PORT || 8080);
if (!Number.isInteger(port) || port < 1 || port > 65535) {
  throw new RangeError("PORT must be an integer between 1 and 65535");
}

server.listen(port, "0.0.0.0", () => {
  console.log(`LinkGrab yt-dlp API listening on 0.0.0.0:${port}`);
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
