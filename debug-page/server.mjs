#!/usr/bin/env node
/**
 * Minimal upload/view backend for debug.cosvast.com (DiKa recorded logs).
 *
 *   POST /api/logs            raw text/plain body + X-File-Name / X-App-Version / X-Device-Model
 *   GET  /api/logs/:id        raw log text
 *   GET  /api/logs/:id/meta   JSON metadata
 *   GET  /                    debug-page/index.html
 *
 * Storage is a plain directory (DEBUG_LOG_DIR, default ./data), so it can be pointed at a
 * mounted volume or an object-storage FUSE mount. No external dependencies: Node >= 18.
 */
import { createServer } from "node:http";
import { randomBytes } from "node:crypto";
import { promises as fs, createReadStream } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const INDEX_FILE = path.join(ROOT, "index.html");
const PORT = Number.parseInt(process.env.PORT ?? "8787", 10);
const HOST = process.env.HOST ?? "0.0.0.0";
const PUBLIC_BASE_URL = (process.env.PUBLIC_BASE_URL ?? "https://debug.cosvast.com").replace(/\/+$/, "");
const DATA_DIR = path.resolve(process.env.DEBUG_LOG_DIR ?? path.join(ROOT, "data"));
const MAX_LOG_BYTES = Number.parseInt(process.env.MAX_LOG_BYTES ?? String(50 * 1024 * 1024), 10);
const RETENTION_DAYS = Number.parseInt(process.env.RETENTION_DAYS ?? "90", 10);
const ID_PATTERN = /^[A-Za-z0-9_-]{8,40}$/;
const API_PREFIX = "/api/logs";
const CAR_HEADERS = [
  "X-Car-Auto-Type",
  "X-Car-Powertrain",
  "X-Car-Profile",
  "X-Car-Fingerprint",
  "X-Car-Strategies",
];
const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": [
    "Content-Type",
    "X-File-Name",
    "X-App-Version",
    "X-Device-Model",
    "X-Device-Code",
    ...CAR_HEADERS,
  ].join(", "),
};

/** One-line header value for the stored metadata (defends against header injection). */
function headerValue(req, name, max) {
  return String(req.headers[name.toLowerCase()] ?? "")
    .replace(/[\r\n]+/g, " ")
    .trim()
    .slice(0, max);
}

function log(message) {
  console.log(`${new Date().toISOString()} ${message}`);
}

function sendJson(res, status, body) {
  const payload = Buffer.from(JSON.stringify(body));
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": payload.length,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    ...CORS_HEADERS,
  });
  res.end(payload);
}

function sendText(res, status, text) {
  const payload = Buffer.from(text);
  res.writeHead(status, {
    "Content-Type": "text/plain; charset=utf-8",
    "Content-Length": payload.length,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
  });
  res.end(payload);
}

/** Decodes a percent-encoded header value into a safe single-line display filename. */
export function sanitizeFileName(raw) {
  let name = raw ?? "";
  try {
    name = decodeURIComponent(name);
  } catch {
    // Keep the raw value when it is not valid percent-encoding.
  }
  name = path
    .basename(name.replace(/\\/g, "/"))
    .replace(/[\u0000-\u001f\u007f]/g, "_")
    .trim();
  if (!name) name = "dika.log";
  return name.slice(0, 120);
}

function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let tooLarge = false;
    req.on("data", (chunk) => {
      if (tooLarge) return;
      total += chunk.length;
      if (total > limit) {
        tooLarge = true;
        chunks.length = 0;
        resolve({ tooLarge: true });
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (!tooLarge) resolve({ tooLarge: false, buffer: Buffer.concat(chunks, total) });
    });
    req.on("error", reject);
  });
}

async function writeAtomic(target, data) {
  const tmp = `${target}.${randomBytes(4).toString("hex")}.tmp`;
  await fs.writeFile(tmp, data);
  await fs.rename(tmp, target);
}

async function cleanupRetention() {
  if (!(RETENTION_DAYS > 0)) return;
  const cutoff = Date.now() - RETENTION_DAYS * 24 * 60 * 60 * 1000;
  const entries = await fs.readdir(DATA_DIR).catch(() => []);
  for (const name of entries) {
    if (!name.endsWith(".log") && !name.endsWith(".json")) continue;
    const file = path.join(DATA_DIR, name);
    try {
      const stat = await fs.stat(file);
      if (stat.isFile() && stat.mtimeMs < cutoff) await fs.unlink(file);
    } catch {
      // Best-effort cleanup; a racing delete or permission error is fine.
    }
  }
}

function newLogId() {
  return randomBytes(8).toString("base64url");
}

async function handleUpload(req, res) {
  const body = await readBody(req, MAX_LOG_BYTES);
  if (body.tooLarge) {
    req.resume();
    sendJson(res, 413, { ok: false, error: "too_large", maxBytes: MAX_LOG_BYTES });
    return;
  }
  if (body.buffer.length === 0) {
    sendJson(res, 400, { ok: false, error: "empty" });
    return;
  }

  const id = newLogId();
  const originalName = sanitizeFileName(req.headers["x-file-name"]);
  const meta = {
    id,
    originalName,
    size: body.buffer.length,
    receivedAt: new Date().toISOString(),
    appVersion: String(req.headers["x-app-version"] ?? "").slice(0, 64),
    deviceModel: String(req.headers["x-device-model"] ?? "").slice(0, 128),
    // Six-letter per-install code (DiKa DeviceCode): lets a developer list one unit's uploads
    // with GET /api/logs?device=CODE without any USB round-trip.
    deviceCode: String(req.headers["x-device-code"] ?? "").slice(0, 16).toUpperCase(),
    contentType: String(req.headers["content-type"] ?? "text/plain").slice(0, 64),
    // Car profile in force when the log was produced (CarProfile + configuration block).
    // Older app builds omit these headers, so every field defaults to an empty string.
    carAutoType: headerValue(req, "x-car-auto-type", 8),
    carPowertrain: headerValue(req, "x-car-powertrain", 16),
    carProfile: headerValue(req, "x-car-profile", 128),
    carFingerprint: headerValue(req, "x-car-fingerprint", 240),
    carStrategies: headerValue(req, "x-car-strategies", 240),
  };

  await writeAtomic(path.join(DATA_DIR, `${id}.log`), body.buffer);
  await writeAtomic(path.join(DATA_DIR, `${id}.json`), JSON.stringify(meta, null, 2));
  await cleanupRetention().catch(() => {});

  log(`stored ${id} ${body.buffer.length} bytes (${originalName})`);
  sendJson(res, 201, {
    ok: true,
    id,
    url: `${PUBLIC_BASE_URL}/?log=${encodeURIComponent(id)}`,
    size: body.buffer.length,
  });
}

async function streamFile(req, res, filePath, headers) {
  let stat;
  try {
    stat = await fs.stat(filePath);
  } catch {
    sendJson(res, 404, { ok: false, error: "not_found" });
    return;
  }
  if (!stat.isFile()) {
    sendJson(res, 404, { ok: false, error: "not_found" });
    return;
  }
  res.writeHead(200, {
    "Content-Length": stat.size,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    ...headers,
  });
  if (req.method === "HEAD") {
    res.end();
    return;
  }
  createReadStream(filePath).pipe(res);
}

/** GET /api/logs?device=CODE&limit=N — newest-first list of one unit's uploads (gap ⑧).
 *  ?model=SUBSTR matches a device-model fragment instead (finds uploads stored before the
 *  device-code header existed). ?profile=SUBSTR matches the car-profile block id that was in
 *  force. A file named bootreport_<CODE>_* / wakereport_<CODE>_* also matches its embedded
 *  code, rescuing uploads whose meta predates the deviceCode field. */
async function handleList(req, res, url) {
  const device = String(url.searchParams.get("device") ?? "").toUpperCase().slice(0, 16);
  const model = String(url.searchParams.get("model") ?? "").toLowerCase().slice(0, 64);
  const profile = String(url.searchParams.get("profile") ?? "").toLowerCase().slice(0, 64);
  const limit = Math.min(Number.parseInt(url.searchParams.get("limit") ?? "50", 10) || 50, 500);
  if (!device && !model && !profile) {
    sendJson(res, 400, { ok: false, error: "device_or_model_required" });
    return;
  }
  const entries = await fs.readdir(DATA_DIR).catch(() => []);
  const metas = [];
  for (const name of entries) {
    if (!name.endsWith(".json")) continue;
    const raw = await fs.readFile(path.join(DATA_DIR, name), "utf8").catch(() => null);
    if (!raw) continue;
    const meta = JSON.parse(raw);
    const embedded = String(meta.originalName ?? "").match(/^(?:boot|wake)report_([A-Z0-9]{6})_/)?.[1] ?? "";
    const hit =
      (device && (meta.deviceCode === device || embedded === device)) ||
      (model && String(meta.deviceModel ?? "").toLowerCase().includes(model)) ||
      (profile && String(meta.carProfile ?? "").toLowerCase().includes(profile));
    if (hit) {
      metas.push({
        id: meta.id, originalName: meta.originalName, receivedAt: meta.receivedAt,
        size: meta.size, appVersion: meta.appVersion,
        deviceCode: meta.deviceCode ?? "",
        deviceModel: meta.deviceModel ?? "",
        carProfile: meta.carProfile ?? "",
        carAutoType: meta.carAutoType ?? "",
        carPowertrain: meta.carPowertrain ?? "",
        carStrategies: meta.carStrategies ?? "",
      });
    }
  }
  metas.sort((a, b) => String(b.receivedAt ?? "").localeCompare(String(a.receivedAt ?? "")));
  sendJson(res, 200, { ok: true, deviceCode: device, total: metas.length, logs: metas.slice(0, limit) });
}

async function handleLogGet(req, res, id, wantsMeta) {
  if (!ID_PATTERN.test(id)) {
    sendJson(res, 400, { ok: false, error: "bad_id" });
    return;
  }
  if (wantsMeta) {
    const raw = await fs.readFile(path.join(DATA_DIR, `${id}.json`), "utf8").catch(() => null);
    if (raw == null) {
      sendJson(res, 404, { ok: false, error: "not_found" });
      return;
    }
    try {
      sendJson(res, 200, JSON.parse(raw));
    } catch {
      sendJson(res, 500, { ok: false, error: "bad_meta" });
    }
    return;
  }
  let originalName = `${id}.log`;
  const rawMeta = await fs.readFile(path.join(DATA_DIR, `${id}.json`), "utf8").catch(() => null);
  if (rawMeta != null) {
    try {
      originalName = sanitizeFileName(encodeURIComponent(JSON.parse(rawMeta).originalName ?? originalName));
    } catch {
      // Fall back to the id-based name.
    }
  }
  await streamFile(req, res, path.join(DATA_DIR, `${id}.log`), {
    "Content-Type": "text/plain; charset=utf-8",
    "Content-Disposition": `inline; filename="${originalName.replace(/"/g, "_")}"`,
    ...CORS_HEADERS,
  });
}

async function handleStatic(req, res) {
  const url = new URL(req.url ?? "/", "http://localhost");
  if (url.pathname !== "/" && url.pathname !== "/index.html") {
    sendJson(res, 404, { ok: false, error: "not_found" });
    return;
  }
  await streamFile(req, res, INDEX_FILE, {
    "Content-Type": "text/html; charset=utf-8",
    "Cache-Control": "no-cache",
  });
}

const server = createServer(async (req, res) => {
  try {
    const method = req.method ?? "GET";
    const url = new URL(req.url ?? "/", "http://localhost");
    const pathname = url.pathname;

    if (pathname.startsWith(API_PREFIX)) {
      if (method === "OPTIONS") {
        res.writeHead(204, { ...CORS_HEADERS, "Cache-Control": "no-store" });
        res.end();
        return;
      }
      if (pathname === API_PREFIX && method === "POST") {
        await handleUpload(req, res);
        return;
      }
      if (pathname === API_PREFIX && (method === "GET" || method === "HEAD")) {
        await handleList(req, res, url);
        return;
      }
      if (method === "GET" || method === "HEAD") {
        const rest = pathname.slice(API_PREFIX.length).replace(/^\/+/, "");
        if (rest.endsWith("/meta")) {
          await handleLogGet(req, res, rest.slice(0, -"/meta".length), true);
          return;
        }
        if (rest && !rest.includes("/")) {
          await handleLogGet(req, res, rest, false);
          return;
        }
      }
      sendJson(res, 405, { ok: false, error: "method_not_allowed" });
      return;
    }

    if (method === "GET" || method === "HEAD") {
      await handleStatic(req, res);
      return;
    }
    sendJson(res, 405, { ok: false, error: "method_not_allowed" });
  } catch (error) {
    log(`request failed: ${error?.message ?? error}`);
    if (!res.headersSent) {
      sendJson(res, 500, { ok: false, error: "internal" });
    } else {
      res.end();
    }
  }
});

await fs.mkdir(DATA_DIR, { recursive: true });
await cleanupRetention().catch(() => {});
server.listen(PORT, HOST, () => {
  log(`debug-page listening on http://${HOST}:${PORT} (data: ${DATA_DIR})`);
});
