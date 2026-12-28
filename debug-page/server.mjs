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
import { createHash, randomBytes } from "node:crypto";
import { gunzipSync } from "node:zlib";
import { promises as fs, createReadStream } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = path.dirname(fileURLToPath(import.meta.url));
const DIST_DIR = path.join(ROOT, "dist");
const INDEX_FILE = path.join(DIST_DIR, "index.html");
const PORT = Number.parseInt(process.env.PORT ?? "8787", 10);
const HOST = process.env.HOST ?? "0.0.0.0";
const PUBLIC_BASE_URL = (process.env.PUBLIC_BASE_URL ?? "https://debug.cosvast.com").replace(/\/+$/, "");
const DATA_DIR = path.resolve(process.env.DEBUG_LOG_DIR ?? path.join(ROOT, "data"));
const MAX_LOG_BYTES = Number.parseInt(process.env.MAX_LOG_BYTES ?? String(50 * 1024 * 1024), 10);
const RETENTION_DAYS = Number.parseInt(process.env.RETENTION_DAYS ?? "7", 10);
const CLEANUP_INTERVAL_MS = Number.parseInt(process.env.CLEANUP_INTERVAL_MS ?? String(60 * 60 * 1000), 10);
const ID_PATTERN = /^[A-Za-z0-9_-]{8,40}$/;
const API_PREFIX = "/api/logs";
const CAR_HEADERS = [
  "X-Car-Auto-Type",
  "X-Car-Powertrain",
  "X-Car-Profile",
  "X-Car-Fingerprint",
  "X-Car-Strategies",
  "X-Car-Model",
];
// Fixed device attributes (DiKa DeviceIdentityHeaders). Non-identifying hardware/platform facts, so
// "which head unit generation is failing" is answerable by filtering instead of log-by-log reading.
const DEVICE_HEADERS = [
  "X-Device-Brand",
  "X-Device-Manufacturer",
  "X-Device-Hardware",
  "X-Android-Version",
  "X-Android-Sdk",
  "X-Head-Unit",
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
    ...DEVICE_HEADERS,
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
      if (stat.isFile() && stat.mtimeMs < cutoff) {
        await fs.unlink(file);
        if (name.endsWith(".json")) {
          const id = name.slice(0, -".json".length);
          for (const [key, value] of dedupeIndex) {
            if (value === id) dedupeIndex.delete(key);
          }
        }
      }
    } catch {
      // Best-effort cleanup; a racing delete or permission error is fine.
    }
  }
}

function newLogId() {
  return randomBytes(8).toString("base64url");
}

// State reports repeat unchanged for minutes; only a changed state is worth another file.
const REPORT_PREFIXES = ["bootreport_", "wakereport_", "windowreport_", "wakeprobe_"];
const REPORT_STAMP_RE = /\b\d{8}_\d{6}\b/g;
const BOOT_STAMP_RE = /\b\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\b/g;
const REPORT_CODE_RE = /\bcode=[A-Z0-9]{6}\b/g;
const DEVICE_CODE_RE = /^[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{6}$/;
const HEAD_UNIT_MODEL_RE = /(dilink|for arm64|byd\s*auto|byd\s*dilink|automotive|head unit|headunit)/i;
const EMULATOR_MODEL_RE = /(sdk_gphone|sdk_phone|generic|emulator|goldfish|ranchu|vbox86|aosp_arm|android sdk built for|bluestacks|genymotion)/i;

/** Comma-separated OLD:NEW code pairs; old random-code history is folded into the current code. */
const CODE_ALIASES = new Map(
  String(process.env.VEHICLE_CODE_ALIASES ?? "")
    .split(",")
    .map((pair) => pair.split(":").map((part) => part.trim().toUpperCase()))
    .filter(([from, to]) => from && to && from !== to && DEVICE_CODE_RE.test(from) && DEVICE_CODE_RE.test(to)),
);

function canonicalCode(code) {
  let current = String(code ?? "").trim().toUpperCase();
  const seen = new Set();
  while (CODE_ALIASES.has(current) && !seen.has(current)) {
    seen.add(current);
    current = CODE_ALIASES.get(current);
  }
  return current;
}
// dedupeKey -> stored log id; rebuilt from meta files on startup.
const dedupeIndex = new Map();

function isReportFile(name) {
  return REPORT_PREFIXES.some((prefix) => String(name ?? "").startsWith(prefix));
}

function embeddedCodeFromName(name) {
  return String(name ?? "").match(/^(?:(?:boot|wake|window)report|wakeprobe)_([A-Z0-9]{6})_/)?.[1] ?? "";
}

/** Pulls the unit code out of a body that predates the X-Device-Code header. */
function codeFromBody(buffer) {
  const text = buffer.toString("utf8", 0, Math.min(buffer.length, 16 * 1024));
  const direct = text.match(/(?:^|\n)device_code=([A-Z0-9]{6})\b/)?.[1];
  if (direct) return direct.toUpperCase();
  const inline = text.match(/\bcode=([A-Z0-9]{6})\b/)?.[1];
  return inline ? inline.toUpperCase() : "";
}

function resolveDeviceCode(headerValue, originalName, buffer) {
  const candidates = [
    String(headerValue ?? "").trim().toUpperCase(),
    embeddedCodeFromName(originalName),
    codeFromBody(buffer),
  ];
  return candidates.find((code) => DEVICE_CODE_RE.test(code)) ?? "";
}

/** True for a DiLink head-unit Build.MODEL; phones, emulators and blank models are rejected. */
function isHeadUnitModel(model) {
  const value = String(model ?? "").trim();
  if (!value || EMULATOR_MODEL_RE.test(value)) return false;
  return HEAD_UNIT_MODEL_RE.test(value);
}

/** Fallback for uploads that predate the X-Device-Model header. */
function modelFromBody(buffer) {
  const text = buffer.toString("utf8", 0, Math.min(buffer.length, 8 * 1024));
  const inline = text.match(/\bmodel=(.+?)(?=\s+(?:code|android|deaths)=|\r?\n|$)/)?.[1];
  if (inline) return inline.trim();
  const dump = text.match(/^device:\s*(.+)$/m)?.[1];
  return dump ? dump.trim() : "";
}

function resolveDeviceModel(headerValue, buffer) {
  const header = String(headerValue ?? "").trim();
  return header || modelFromBody(buffer);
}

async function readLogPrefix(id, bytes = 8 * 1024) {
  const file = await fs.open(path.join(DATA_DIR, `${id}.log`), "r").catch(() => null);
  if (!file) return null;
  try {
    const buf = Buffer.alloc(bytes);
    const { bytesRead } = await file.read(buf, 0, bytes, 0);
    return buf.subarray(0, bytesRead);
  } finally {
    await file.close().catch(() => {});
  }
}

/** Drops the upload's own timestamps and code so the same state hashes the same on every report. */
function normalizeReportText(text) {
  return text
    .replace(REPORT_STAMP_RE, "<ts>")
    .replace(BOOT_STAMP_RE, "<ts>")
    .replace(REPORT_CODE_RE, "code=<code>");
}

function dedupeKeyOf(deviceCode, originalName, buffer) {
  if (!isReportFile(originalName)) return null;
  const kind = String(originalName).split("_")[0];
  const hash = createHash("sha256")
    .update(normalizeReportText(buffer.toString("utf8")))
    .digest("hex");
  return `${deviceCode}|${kind}|${hash}`;
}

async function deleteLogFiles(id) {
  await fs.unlink(path.join(DATA_DIR, `${id}.log`)).catch(() => {});
  await fs.unlink(path.join(DATA_DIR, `${id}.json`)).catch(() => {});
}

/** Removes legacy unlabelled logs and duplicate state reports already on disk. */
async function cleanupInvalidLogs() {
  const entries = await fs.readdir(DATA_DIR).catch(() => []);
  const metas = [];
  for (const name of entries) {
    if (!name.endsWith(".json")) continue;
    const raw = await fs.readFile(path.join(DATA_DIR, name), "utf8").catch(() => null);
    if (!raw) continue;
    let meta;
    try {
      meta = JSON.parse(raw);
    } catch {
      await deleteLogFiles(name.slice(0, -".json".length));
      continue;
    }
    const id = meta.id || name.slice(0, -".json".length);
    const originalName = meta.originalName ?? "";
    let code = String(meta.deviceCode ?? "").trim().toUpperCase();
    if (!DEVICE_CODE_RE.test(code)) code = embeddedCodeFromName(originalName);
    code = canonicalCode(code);
    if (!DEVICE_CODE_RE.test(code)) {
      await deleteLogFiles(id);
      log(`cleanup unlabelled ${id} (${originalName})`);
      continue;
    }
    let model = String(meta.deviceModel ?? "").trim();
    if (!isHeadUnitModel(model)) {
      const prefix = await readLogPrefix(id);
      if (prefix) model = modelFromBody(prefix);
    }
    if (!isHeadUnitModel(model)) {
      await deleteLogFiles(id);
      log(`cleanup unsupported-device ${id} (${originalName} model=${model || "-"})`);
      continue;
    }
    let metaChanged = false;
    if (meta.deviceCode !== code) {
      meta.deviceCode = code;
      metaChanged = true;
      log(`migrate code ${id} (${originalName}) -> ${code}`);
    }
    if (meta.deviceModel !== model) {
      meta.deviceModel = model;
      metaChanged = true;
    }
    if (metaChanged) {
      await writeAtomic(path.join(DATA_DIR, `${id}.json`), JSON.stringify(meta, null, 2)).catch(() => {});
    }
    metas.push({ id, originalName, code, receivedAt: meta.receivedAt ?? "" });
  }
  // Newest first: keep the newest copy of an identical report, delete the older repeats.
  metas.sort((a, b) => String(b.receivedAt).localeCompare(String(a.receivedAt)));
  const seen = new Set();
  for (const meta of metas) {
    if (!isReportFile(meta.originalName)) continue;
    const buffer = await fs.readFile(path.join(DATA_DIR, `${meta.id}.log`)).catch(() => null);
    if (!buffer) continue;
    const key = dedupeKeyOf(meta.code, meta.originalName, buffer);
    if (!key) continue;
    const metaPath = path.join(DATA_DIR, `${meta.id}.json`);
    const raw = await fs.readFile(metaPath, "utf8").catch(() => null);
    if (raw) {
      try {
        const parsed = JSON.parse(raw);
        if (parsed.dedupeKey !== key) {
          parsed.deviceCode = meta.code;
          parsed.dedupeKey = key;
          await writeAtomic(metaPath, JSON.stringify(parsed, null, 2));
        }
      } catch {
        // A racing write is fine; the next cleanup recomputes the key.
      }
    }
    if (seen.has(key)) {
      await deleteLogFiles(meta.id);
      log(`cleanup duplicate ${meta.id} (${meta.originalName})`);
    } else {
      seen.add(key);
    }
  }
}

async function loadDedupeIndex() {
  dedupeIndex.clear();
  const entries = await fs.readdir(DATA_DIR).catch(() => []);
  for (const name of entries) {
    if (!name.endsWith(".json")) continue;
    const raw = await fs.readFile(path.join(DATA_DIR, name), "utf8").catch(() => null);
    if (!raw) continue;
    try {
      const meta = JSON.parse(raw);
      if (meta.dedupeKey && meta.id) dedupeIndex.set(meta.dedupeKey, meta.id);
    } catch {
      // A corrupt meta file is skipped; the upload path still works without an index entry.
    }
  }
}

async function housekeeping() {
  await cleanupInvalidLogs().catch(() => {});
  await cleanupRetention().catch(() => {});
  await loadDedupeIndex().catch(() => {});
}

async function handleUpload(req, res) {
  const body = await readBody(req, MAX_LOG_BYTES);
  if (body.tooLarge) {
    req.resume();
    sendJson(res, 413, { ok: false, error: "too_large", maxBytes: MAX_LOG_BYTES });
    return;
  }
  let raw = body.buffer;
  const encoding = String(req.headers["content-encoding"] ?? "").toLowerCase();
  const gzipped = encoding.includes("gzip") || (raw.length >= 2 && raw[0] === 0x1f && raw[1] === 0x8b);
  if (gzipped) {
    try {
      raw = gunzipSync(raw, { maxOutputLength: MAX_LOG_BYTES });
    } catch (error) {
      const tooLarge = /larger than|too large|ERR_BUFFER_TOO_LARGE/i.test(
        `${error?.code ?? ""} ${error?.message ?? ""}`,
      );
      if (tooLarge) {
        sendJson(res, 413, { ok: false, error: "too_large", maxBytes: MAX_LOG_BYTES });
        return;
      }
      sendJson(res, 400, { ok: false, error: "bad_gzip" });
      return;
    }
  }
  if (raw.length === 0) {
    sendJson(res, 400, { ok: false, error: "empty" });
    return;
  }

  const id = newLogId();
  const originalName = sanitizeFileName(req.headers["x-file-name"]);
  const resolvedCode = resolveDeviceCode(req.headers["x-device-code"], originalName, raw);
  if (!DEVICE_CODE_RE.test(resolvedCode)) {
    sendJson(res, 400, { ok: false, error: "device_code_required" });
    return;
  }
  const deviceCode = canonicalCode(resolvedCode);
  const deviceModel = resolveDeviceModel(req.headers["x-device-model"], raw);
  if (!isHeadUnitModel(deviceModel)) {
    sendJson(res, 400, { ok: false, error: "head_unit_only" });
    return;
  }
  const dedupeKey = dedupeKeyOf(deviceCode, originalName, raw);
  if (dedupeKey) {
    const existingId = dedupeIndex.get(dedupeKey);
    if (existingId) {
      const existingFile = path.join(DATA_DIR, `${existingId}.log`);
      const stat = await fs.stat(existingFile).catch(() => null);
      if (stat && stat.isFile()) {
        log(`duplicate ${originalName} -> ${existingId}`);
        sendJson(res, 200, {
          ok: true,
          duplicate: true,
          id: existingId,
          url: `${PUBLIC_BASE_URL}/?log=${encodeURIComponent(existingId)}`,
          size: stat.size,
        });
        return;
      }
      dedupeIndex.delete(dedupeKey);
    }
  }
  const meta = {
    id,
    originalName,
    size: raw.length,
    receivedAt: new Date().toISOString(),
    appVersion: String(req.headers["x-app-version"] ?? "").slice(0, 64),
    deviceModel: deviceModel.slice(0, 128),
    // Six-letter per-install code (DiKa DeviceCode): lets a developer list one unit's uploads
    // with GET /api/logs?device=CODE without any USB round-trip.
    deviceCode,
    contentType: String(req.headers["content-type"] ?? "text/plain").slice(0, 64),
    // Car profile in force when the log was produced (CarProfile + configuration block).
    // Older app builds omit these headers, so every field defaults to an empty string.
    carAutoType: headerValue(req, "x-car-auto-type", 8),
    carPowertrain: headerValue(req, "x-car-powertrain", 16),
    carProfile: headerValue(req, "x-car-profile", 128),
    carFingerprint: headerValue(req, "x-car-fingerprint", 240),
    carStrategies: headerValue(req, "x-car-strategies", 240),
    // ASCII preset key for the AutoType (CarPresetId.key); empty when the code is unmapped.
    carModel: headerValue(req, "x-car-model", 64),
    // Device identity, added in the same app release: older builds simply leave these empty.
    deviceBrand: headerValue(req, "x-device-brand", 64),
    deviceManufacturer: headerValue(req, "x-device-manufacturer", 64),
    deviceHardware: headerValue(req, "x-device-hardware", 64),
    androidVersion: headerValue(req, "x-android-version", 32),
    androidSdk: headerValue(req, "x-android-sdk", 8),
    // Inferred by the app from the SDK level, not reported by the firmware: keep it next to the raw
    // androidSdk above so a reader can always check the inference rather than trusting it.
    headUnit: headerValue(req, "x-head-unit", 32),
  };
  if (dedupeKey) meta.dedupeKey = dedupeKey;

  await writeAtomic(path.join(DATA_DIR, `${id}.log`), raw);
  await writeAtomic(path.join(DATA_DIR, `${id}.json`), JSON.stringify(meta, null, 2));
  if (dedupeKey) dedupeIndex.set(dedupeKey, id);
  await cleanupRetention().catch(() => {});

  log(`stored ${id} ${raw.length} bytes (${originalName})`);
  sendJson(res, 201, {
    ok: true,
    id,
    url: `${PUBLIC_BASE_URL}/?log=${encodeURIComponent(id)}`,
    size: raw.length,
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

/** Classifies a stored log by its upload filename prefix. */
function logTypeOf(originalName) {
  const name = String(originalName ?? "");
  if (name.startsWith("dika_logs_")) return "dika";
  if (name.startsWith("bootreport_")) return "boot";
  if (name.startsWith("wakereport_")) return "wake";
  if (name.startsWith("windowreport_")) return "window";
  return "other";
}

const LOG_TYPES = new Set(["dika", "boot", "wake", "window", "other"]);

/** GET /api/logs?limit=N&offset=M — newest-first page of stored logs.
 *  Optional filters: ?type=dika|boot|wake|window|other, ?device=CODE (matches the stored
 *  device code or the code embedded in a boot/wake filename), ?model=SUBSTR (device-model
 *  fragment, finds uploads stored before the device-code header existed), ?profile=SUBSTR
 *  (car-profile block id). Different filters combine with AND. `typeCounts` in the response
 *  counts the type breakdown within the device/model/profile scope. */
/** Reads every stored meta file into a newest-first list. No database is needed at the
 *  few-thousand-log scale; one readdir + JSON scan per request keeps deployment self-contained. */
async function readLogMetas() {
  const entries = await fs.readdir(DATA_DIR).catch(() => []);
  const items = [];
  for (const name of entries) {
    if (!name.endsWith(".json")) continue;
    const raw = await fs.readFile(path.join(DATA_DIR, name), "utf8").catch(() => null);
    if (!raw) continue;
    let meta;
    try {
      meta = JSON.parse(raw);
    } catch {
      continue;
    }
    const originalName = meta.originalName ?? "";
    const embedded = embeddedCodeFromName(originalName);
    items.push({
      id: meta.id,
      originalName,
      receivedAt: meta.receivedAt ?? "",
      size: meta.size,
      appVersion: meta.appVersion ?? "",
      deviceCode: canonicalCode(meta.deviceCode || embedded),
      deviceModel: meta.deviceModel ?? "",
      carProfile: meta.carProfile ?? "",
      carAutoType: meta.carAutoType ?? "",
      carPowertrain: meta.carPowertrain ?? "",
      carStrategies: meta.carStrategies ?? "",
      logType: logTypeOf(originalName),
    });
  }
  items.sort((a, b) => String(b.receivedAt).localeCompare(String(a.receivedAt)));
  return items;
}

function parsePaging(url) {
  const limit = Math.min(
    Math.max(Number.parseInt(url.searchParams.get("limit") ?? "50", 10) || 50, 1),
    500,
  );
  const offset = Math.max(Number.parseInt(url.searchParams.get("offset") ?? "0", 10) || 0, 0);
  return { limit, offset };
}

async function handleList(req, res, url) {
  const device = canonicalCode(String(url.searchParams.get("device") ?? "").slice(0, 16));
  const noDevice = url.searchParams.get("noDevice") === "1";
  const model = String(url.searchParams.get("model") ?? "").toLowerCase().slice(0, 64);
  const profile = String(url.searchParams.get("profile") ?? "").toLowerCase().slice(0, 64);
  const rawType = String(url.searchParams.get("type") ?? "").toLowerCase().slice(0, 16);
  const type = LOG_TYPES.has(rawType) ? rawType : "";
  const { limit, offset } = parsePaging(url);

  const all = await readLogMetas();
  const base = all.filter((item) => {
    if (noDevice && item.deviceCode) return false;
    if (device && item.deviceCode !== device) return false;
    if (model && !item.deviceModel.toLowerCase().includes(model)) return false;
    if (profile && !item.carProfile.toLowerCase().includes(profile)) return false;
    return true;
  });

  const typeCounts = { dika: 0, boot: 0, wake: 0, window: 0, other: 0 };
  for (const item of base) typeCounts[item.logType]++;

  const metas = type ? base.filter((item) => item.logType === type) : base;
  const page = metas.slice(offset, offset + limit);
  const nextOffset = offset + page.length;
  const hasMore = nextOffset < metas.length;
  sendJson(res, 200, {
    ok: true,
    deviceCode: device,
    total: metas.length,
    offset,
    limit,
    hasMore,
    nextOffset: hasMore ? nextOffset : null,
    typeCounts,
    logs: page,
  });
}

const VEHICLE_FIELDS = [
  "deviceModel",
  "carProfile",
  "carAutoType",
  "carPowertrain",
  "carStrategies",
  "carModel",
  "deviceBrand",
  "deviceManufacturer",
  "deviceHardware",
  "androidVersion",
  "androidSdk",
  "headUnit",
];

/** GET /api/vehicles?limit=N&offset=M — one row per device code, newest upload first. */
async function handleVehicles(req, res, url) {
  const { limit, offset } = parsePaging(url);
  const items = await readLogMetas();
  const globalTypeCounts = { dika: 0, boot: 0, wake: 0, window: 0, other: 0 };
  for (const item of items) globalTypeCounts[item.logType]++;
  const groups = new Map();
  for (const item of items) {
    const code = item.deviceCode || "";
    let group = groups.get(code);
    if (!group) {
      group = {
        deviceCode: code,
        deviceModel: "",
        carProfile: "",
        carAutoType: "",
        carPowertrain: "",
        carStrategies: "",
        appVersion: "",
        total: 0,
        typeCounts: { dika: 0, boot: 0, wake: 0, window: 0, other: 0 },
        lastSeen: item.receivedAt || null,
        firstSeen: item.receivedAt || null,
      };
      groups.set(code, group);
    }
    group.total++;
    group.typeCounts[item.logType]++;
    if (item.receivedAt && (!group.firstSeen || String(item.receivedAt) < String(group.firstSeen))) {
      group.firstSeen = item.receivedAt;
    }
    if (!group.appVersion && item.appVersion) group.appVersion = item.appVersion;
    for (const field of VEHICLE_FIELDS) {
      if (!group[field] && item[field]) group[field] = item[field];
    }
  }
  const vehicles = [...groups.values()].sort((a, b) =>
    String(b.lastSeen ?? "").localeCompare(String(a.lastSeen ?? "")),
  );
  const page = vehicles.slice(offset, offset + limit);
  const nextOffset = offset + page.length;
  const hasMore = nextOffset < vehicles.length;
  sendJson(res, 200, {
    ok: true,
    total: vehicles.length,
    logTotal: items.length,
    typeCounts: globalTypeCounts,
    offset,
    limit,
    hasMore,
    nextOffset: hasMore ? nextOffset : null,
    vehicles: page,
  });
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
  const filePath = path.join(DATA_DIR, `${id}.log`);
  let raw;
  try {
    raw = await fs.readFile(filePath);
  } catch {
    sendJson(res, 404, { ok: false, error: "not_found" });
    return;
  }
  // Uploads arrive gzip-compressed (Content-Encoding: gzip). The upload path gunzips before
  // storing, but slices stored before that path was deployed stayed gzipped on disk and were
  // served as binary text, so the page showed mojibake. Decompress stored gzip on read too.
  if (raw.length >= 2 && raw[0] === 0x1f && raw[1] === 0x8b) {
    try {
      raw = gunzipSync(raw, { maxOutputLength: MAX_LOG_BYTES });
    } catch {
      // Not valid gzip after all: serve the stored bytes as before.
    }
  }
  res.writeHead(200, {
    "Content-Type": "text/plain; charset=utf-8",
    "Content-Length": raw.length,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "Content-Disposition": `inline; filename="${originalName.replace(/"/g, "_")}"`,
    ...CORS_HEADERS,
  });
  if (req.method === "HEAD") {
    res.end();
    return;
  }
  res.end(raw);
}

const STATIC_TYPES = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".ico": "image/x-icon",
  ".woff2": "font/woff2",
};

async function handleStatic(req, res) {
  const url = new URL(req.url ?? "/", "http://localhost");
  let pathname;
  try {
    pathname = decodeURIComponent(url.pathname);
  } catch {
    sendJson(res, 400, { ok: false, error: "bad_path" });
    return;
  }
  const relative = pathname === "/" ? "index.html" : pathname.replace(/^\/+/, "");
  const target = path.resolve(DIST_DIR, relative);
  if (target !== DIST_DIR && !target.startsWith(`${DIST_DIR}${path.sep}`)) {
    sendJson(res, 404, { ok: false, error: "not_found" });
    return;
  }
  const stat = await fs.stat(target).catch(() => null);
  if (!stat || !stat.isFile()) {
    sendJson(res, 404, { ok: false, error: "not_found" });
    return;
  }
  const ext = path.extname(target).toLowerCase();
  const immutable = relative.startsWith("assets/");
  await streamFile(req, res, target, {
    "Content-Type": STATIC_TYPES[ext] ?? "application/octet-stream",
    "Cache-Control": immutable ? "public, max-age=31536000, immutable" : "no-cache",
  });
}

const server = createServer(async (req, res) => {
  try {
    const method = req.method ?? "GET";
    const url = new URL(req.url ?? "/", "http://localhost");
    const pathname = url.pathname;

    if (pathname === "/api/vehicles" && (method === "GET" || method === "HEAD")) {
      await handleVehicles(req, res, url);
      return;
    }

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
await housekeeping();
if (RETENTION_DAYS > 0 && CLEANUP_INTERVAL_MS > 0) {
  setInterval(() => housekeeping(), CLEANUP_INTERVAL_MS).unref();
}
server.listen(PORT, HOST, () => {
  log(`debug-page listening on http://${HOST}:${PORT} (data: ${DATA_DIR})`);
});
