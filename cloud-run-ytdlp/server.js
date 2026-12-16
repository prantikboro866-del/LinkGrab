const express = require("express");
const { execFile } = require("node:child_process");
const { promisify } = require("node:util");
const dns = require("node:dns").promises;
const net = require("node:net");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const crypto = require("node:crypto");

const execFileAsync = promisify(execFile);
const app = express();
app.use(express.json({ limit: "32kb" }));

const WORK_BASE = path.resolve(os.tmpdir(), "linkgrab_jobs");
fs.mkdirSync(WORK_BASE, { recursive: true });

const ALLOWED_FORMATS = new Set(["MP4", "MP3", "M4A"]);
const ALLOWED_QUALITIES = new Set(["1080p", "720p", "360p", "320kbps", "256kbps"]);
const MAX_DURATION_SECONDS = 3600;
const SHARED_SECRET = process.env.CLOUD_RUN_SHARED_SECRET || "";

function isPrivateIp(ip) {
  if (!net.isIP(ip)) return true;
  if (net.isIPv4(ip)) {
    const parts = ip.split(".").map(Number);
    const [a, b] = parts;
    if (a === 0 || a === 10 || a === 127 || a >= 224) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    return false;
  }
  const normalized = ip.toLowerCase();
  return (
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
  if (typeof rawUrl !== "string" || rawUrl.length < 4 || rawUrl.length > 2048) {
    throw new Error("Invalid URL length");
  }
  const parsed = new URL(rawUrl);
  if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
    throw new Error("Only http and https schemes are allowed");
  }
  const host = parsed.hostname.toLowerCase();
  if (
    host === "localhost" ||
    host.endsWith(".local") ||
    host.endsWith(".internal") ||
    host === "metadata.google.internal"
  ) {
    throw new Error("Blocked internal hostname");
  }
  const records = await dns.lookup(host, { all: true });
  if (!records.length || records.some((r) => isPrivateIp(r.address))) {
    throw new Error("Blocked private or loopback destination");
  }
  return parsed.toString();
}

function verifySecret(req, res, next) {
  if (!SHARED_SECRET) return next();
  const token = req.header("x-linkgrab-secret") || "";
  if (token.length !== SHARED_SECRET.length || !crypto.timingSafeEqual(Buffer.from(token), Buffer.from(SHARED_SECRET))) {
    return res.status(401).json({ error: "Unauthorized" });
  }
  return next();
}

app.get("/", (_req, res) => {
  return res.status(200).json({
    status: "success",
    message: "LinkGrab API is running!",
  });
});

app.get("/health", (_req, res) => {
  return res.status(200).json({ status: "ok" });
});

app.post("/extract", verifySecret, async (req, res) => {
  try {
    const safeUrl = await assertSafePublicUrl(req.body?.url);
    const { stdout } = await execFileAsync(
      "yt-dlp",
      ["--dump-single-json", "--no-warnings", "--flat-playlist", "--", safeUrl],
      { timeout: 30000, maxBuffer: 8 * 1024 * 1024 }
    );
    const meta = JSON.parse(stdout);
    const duration = Number(meta.duration || 0);
    if (duration > MAX_DURATION_SECONDS) {
      return res.status(400).json({ error: "Media exceeds 60-minute limit" });
    }
    const entries = Array.isArray(meta.entries)
      ? meta.entries.slice(0, 50).map((e, idx) => ({
          id: String(e.id || `item_${idx}`),
          title: String(e.title || `Track ${idx + 1}`).slice(0, 280),
          durationText: e.duration_string || "--:--",
          url: e.url || e.webpage_url || safeUrl,
        }))
      : [];

    return res.json({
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
        { format: "M4A", quality: "256kbps", available: true },
      ],
    });
  } catch (err) {
    return res.status(400).json({ error: err.message || "Metadata extraction failed" });
  }
});

app.post("/download", verifySecret, async (req, res) => {
  const jobDir = path.resolve(WORK_BASE, crypto.randomUUID());
  if (!jobDir.startsWith(WORK_BASE + path.sep)) {
    return res.status(400).json({ error: "Invalid job path" });
  }
  fs.mkdirSync(jobDir, { recursive: true });

  try {
    const safeUrl = await assertSafePublicUrl(req.body?.url);
    const format = ALLOWED_FORMATS.has(req.body?.format) ? req.body.format : "MP4";
    const quality = ALLOWED_QUALITIES.has(req.body?.quality) ? req.body.quality : "720p";

    const outTemplate = path.join(jobDir, "output.%(ext)s");
    const args = ["--no-warnings", "--max-filesize", "500M", "-o", outTemplate];

    if (format === "MP3" || format === "M4A") {
      args.push("-x", "--audio-format", format.toLowerCase());
    } else {
      const height = quality === "1080p" ? 1080 : quality === "360p" ? 360 : 720;
      args.push("-f", `bestvideo[height<=${height}]+bestaudio/best[height<=${height}]/best`, "--merge-output-format", "mp4");
    }
    args.push("--", safeUrl);

    await execFileAsync("yt-dlp", args, { timeout: 240000 });
    const files = fs.readdirSync(jobDir);
    if (!files.length) throw new Error("No output file produced");

    const outputPath = path.resolve(jobDir, files[0]);
    if (!outputPath.startsWith(jobDir + path.sep)) throw new Error("Unsafe output path");

    res.sendFile(outputPath, () => {
      fs.rmSync(jobDir, { recursive: true, force: true });
    });
  } catch (err) {
    fs.rmSync(jobDir, { recursive: true, force: true });
    res.status(400).json({ error: err.message || "Download failed" });
  }
});

const port = Number(process.env.PORT || 8080);
if (!Number.isInteger(port) || port < 1 || port > 65535) {
  throw new RangeError("PORT must be an integer between 1 and 65535");
}

const server = app.listen(port, "0.0.0.0", () => {
  console.log(`yt-dlp extractor listening on 0.0.0.0:${port}`);
});

let shuttingDown = false;
function shutdown(signal) {
  if (shuttingDown) return;
  shuttingDown = true;
  console.log(`${signal} received; closing HTTP server`);

  const shutdownTimeout = setTimeout(() => {
    console.error("HTTP server did not close before shutdown timeout");
    process.exit(1);
  }, 10000);
  shutdownTimeout.unref();

  server.close((error) => {
    clearTimeout(shutdownTimeout);
    if (error) {
      console.error("Failed to close HTTP server:", error);
      process.exitCode = 1;
      return;
    }
    process.exit(0);
  });
  server.closeAllConnections?.();
}

process.on("SIGTERM", () => shutdown("SIGTERM"));
process.on("SIGINT", () => shutdown("SIGINT"));
