const { execFileSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");
const https = require("node:https");

const repoRoot = path.resolve(__dirname, "..");
const binDir = path.join(repoRoot, ".bin");
const ytDlpTarget = path.join(binDir, process.platform === "win32" ? "yt-dlp.exe" : "yt-dlp");
const venvDir = path.join(repoRoot, ".ytdlp-venv");

function canRun(cmd, args = ["--version"]) {
  try {
    const out = execFileSync(cmd, args, { stdio: ["ignore", "pipe", "pipe"], timeout: 10000 });
    return out.toString().trim();
  } catch {
    return null;
  }
}

function downloadFile(url, destPath, redirectsLeft = 5) {
  return new Promise((resolve, reject) => {
    const req = https.get(
      url,
      { headers: { "User-Agent": "LinkGrab-Setup/1.0" }, timeout: 60000 },
      (res) => {
        if (
          res.statusCode &&
          res.statusCode >= 300 &&
          res.statusCode < 400 &&
          res.headers.location
        ) {
          res.resume();
          if (redirectsLeft <= 0) {
            return reject(new Error("Too many redirects downloading yt-dlp"));
          }
          const nextUrl = new URL(res.headers.location, url).toString();
          return resolve(downloadFile(nextUrl, destPath, redirectsLeft - 1));
        }
        if (res.statusCode !== 200) {
          res.resume();
          return reject(new Error(`HTTP ${res.statusCode} downloading ${url}`));
        }
        const tmpPath = `${destPath}.tmp`;
        const file = fs.createWriteStream(tmpPath);
        res.pipe(file);
        file.on("finish", () => {
          file.close(() => {
            fs.renameSync(tmpPath, destPath);
            fs.chmodSync(destPath, 0o755);
            resolve();
          });
        });
        file.on("error", (err) => {
          try {
            fs.unlinkSync(tmpPath);
          } catch {}
          reject(err);
        });
      }
    );
    req.on("timeout", () => {
      req.destroy(new Error(`Timeout downloading ${url}`));
    });
    req.on("error", reject);
  });
}

async function main() {
  const existingGlobal = canRun("yt-dlp");
  if (existingGlobal) {
    console.log(`[setup-ytdlp] System yt-dlp already available: ${existingGlobal}`);
    return;
  }

  const existingLocal = canRun(ytDlpTarget);
  if (existingLocal) {
    console.log(`[setup-ytdlp] Local yt-dlp already available: ${existingLocal}`);
    return;
  }

  if (process.platform !== "linux") {
    console.log(`[setup-ytdlp] Skipping Linux yt-dlp binary install on platform=${process.platform}`);
    return;
  }

  fs.mkdirSync(binDir, { recursive: true });

  // Strategy 1: Python venv with yt-dlp[default] (includes yt-dlp-ejs & default extractors)
  try {
    console.log("[setup-ytdlp] Attempting Python venv install for yt-dlp[default]...");
    execFileSync("python3", ["-m", "venv", venvDir], { stdio: "inherit", timeout: 60000 });
    const pipBin = path.join(venvDir, "bin", "pip");
    const venvYtDlp = path.join(venvDir, "bin", "yt-dlp");
    execFileSync(pipBin, ["install", "--no-cache-dir", "--upgrade", "pip", "yt-dlp[default]"], {
      stdio: "inherit",
      timeout: 180000,
    });
    const ver = canRun(venvYtDlp);
    if (ver) {
      try {
        fs.unlinkSync(ytDlpTarget);
      } catch {}
      fs.symlinkSync(venvYtDlp, ytDlpTarget);
      console.log(`[setup-ytdlp] Installed yt-dlp[default] via venv: ${ver}`);
      return;
    }
  } catch (err) {
    console.warn(`[setup-ytdlp] Python venv install skipped/failed: ${err.message}`);
  }

  // Strategy 2: Standalone Linux binary (bundles Python + yt-dlp-ejs + extractor deps)
  const arch = process.arch === "arm64" ? "yt-dlp_linux_aarch64" : "yt-dlp_linux";
  const downloadUrl = `https://github.com/yt-dlp/yt-dlp/releases/latest/download/${arch}`;
  console.log(`[setup-ytdlp] Downloading standalone ${arch} binary...`);
  await downloadFile(downloadUrl, ytDlpTarget);
  const ver = canRun(ytDlpTarget);
  if (!ver) {
    throw new Error("Downloaded yt-dlp binary failed verification");
  }
  console.log(`[setup-ytdlp] Installed standalone ${arch}: ${ver}`);
}

main().catch((err) => {
  console.error(`[setup-ytdlp] Warning: ${err.message}`);
  // Do not hard-fail npm install on non-Linux/offline dev machines; /health & /diagnostics will report status.
  process.exit(0);
});
