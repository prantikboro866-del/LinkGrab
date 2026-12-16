const { onRequest } = require("firebase-functions/v2/https");
const admin = require("firebase-admin");
const crypto = require("node:crypto");

admin.initializeApp();
const db = admin.firestore();
const bucket = admin.storage().bucket();

const YTDLP_SERVICE_URL = process.env.YTDLP_SERVICE_URL || "";
const CLOUD_RUN_SHARED_SECRET = process.env.CLOUD_RUN_SHARED_SECRET || "";
const HOURLY_LIMIT = 10;

async function authenticateRequest(req) {
  const authHeader = req.headers.authorization || "";
  if (!authHeader.startsWith("Bearer ")) {
    throw new Error("Missing Authorization Bearer token");
  }
  const idToken = authHeader.slice(7);
  const decoded = await admin.auth().verifyIdToken(idToken);
  if (!decoded.email_verified) {
    throw new Error("Email verification required before fetching or downloading");
  }
  return decoded;
}

exports.fetchMediaInfo = onRequest({ cors: false, timeoutSeconds: 60 }, async (req, res) => {
  if (req.method !== "POST") return res.status(405).json({ error: "Method not allowed" });
  try {
    await authenticateRequest(req);
  } catch (err) {
    return res.status(401).json({ error: err.message || "Unauthorized" });
  }
  if (!YTDLP_SERVICE_URL) {
    return res.status(503).json({ error: "YTDLP_SERVICE_URL not configured" });
  }

  try {
    const resp = await fetch(`${YTDLP_SERVICE_URL.replace(/\/$/, "")}/extract`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...(CLOUD_RUN_SHARED_SECRET ? { "x-linkgrab-secret": CLOUD_RUN_SHARED_SECRET } : {}),
      },
      body: JSON.stringify({ url: req.body?.url }),
    });
    const text = await resp.text();
    let data;
    try {
      data = JSON.parse(text);
    } catch {
      data = { error: text || `Upstream returned HTTP ${resp.status}` };
    }
    return res.status(resp.status).json(data);
  } catch (err) {
    return res.status(502).json({ error: err.message || "Upstream extractor unreachable" });
  }
});

exports.createDownload = onRequest({ cors: false, timeoutSeconds: 300, memory: "1GiB" }, async (req, res) => {
  try {
    if (req.method !== "POST") return res.status(405).json({ error: "Method not allowed" });
    const user = await authenticateRequest(req);
    if (!YTDLP_SERVICE_URL) {
      return res.status(503).json({ error: "YTDLP_SERVICE_URL not configured" });
    }

    const { url, format = "MP4", quality = "720p" } = req.body || {};
    const rateRef = db.collection("rateLimits").doc(user.uid);
    await db.runTransaction(async (tx) => {
      const snap = await tx.get(rateRef);
      const now = Date.now();
      const data = snap.exists ? snap.data() : null;
      const windowMs = data?.windowStart?.toMillis?.() || 0;
      const count = !data || now - windowMs >= 3600_000 ? 0 : Number(data.count || 0);
      if (count >= HOURLY_LIMIT) {
        throw new Error("Hourly rate limit exceeded (10 downloads/hour)");
      }
      tx.set(rateRef, {
        userId: user.uid,
        count: count + 1,
        windowStart: count === 0 ? admin.firestore.FieldValue.serverTimestamp() : data.windowStart,
        updatedAt: admin.firestore.FieldValue.serverTimestamp(),
      });
    });

    const resp = await fetch(`${YTDLP_SERVICE_URL.replace(/\/$/, "")}/download`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...(CLOUD_RUN_SHARED_SECRET ? { "x-linkgrab-secret": CLOUD_RUN_SHARED_SECRET } : {}),
      },
      body: JSON.stringify({ url, format, quality }),
    });

    if (!resp.ok) {
      const errData = await resp.json().catch(() => ({}));
      return res.status(resp.status).json({ error: errData.error || "Extraction failed" });
    }

    const buffer = Buffer.from(await resp.arrayBuffer());
    const ext = String(format).toLowerCase();
    const storagePath = `downloads/${user.uid}/${crypto.randomUUID()}.${ext}`;
    const file = bucket.file(storagePath);
    await file.save(buffer, { resumable: false });

    const [signedUrl] = await file.getSignedUrl({
      action: "read",
      expires: Date.now() + 60 * 60 * 1000,
    });

    return res.json({ downloadUrl: signedUrl, storagePath });
  } catch (err) {
    return res.status(400).json({ error: err.message || "Download failed" });
  }
});
