import http from 'node:http';
import dgram from 'node:dgram';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const APP_VERSION = '2.5.0';
const UPDATE_REPO = 'bendanxiaogou520/lite-drop';
const UI_HOST = '127.0.0.1';
const UI_PORT = 19876;
const DROP_PORT = 53318;
const UDP_INPUT_PORT = 53319;
const TRAY_BRIDGE_HOST = '127.0.0.1';
const TRAY_BRIDGE_PORT = 19877;
const LITEDROP_TOKEN = (process.env.LITEDROP_TOKEN || 'litedrop-lan-v1').trim() || 'litedrop-lan-v1';
const ENV_BEACON_GIST_ID = (process.env.LITEDROP_BEACON_GIST_ID || '').trim();

const PICTURES_DIR = path.join(os.homedir(), 'Pictures', 'phone');
const DOWNLOADS_DIR = path.join(os.homedir(), 'Downloads');
const VIDEOS_DIR = path.join(os.homedir(), 'Videos');
const SCRCPY_RECORD_DIR = path.join(fs.existsSync(VIDEOS_DIR) ? VIDEOS_DIR : DOWNLOADS_DIR, 'LiteDrop-Recordings');
const BACKUP_ROOT_DIR = path.join(DOWNLOADS_DIR, 'LiteDrop-Backup');
const GUEST_INBOX_DIR = path.join(DOWNLOADS_DIR, 'LiteDrop-Guest');
const CHUNKS_ROOT_DIR = path.join(os.tmpdir(), 'litedrop_chunks');

const LAST_PHONE_FILE = path.join(__dirname, 'last-litedrop-phone.json');
const ADB_STATE_FILE = path.join(__dirname, 'last-phone.json');
const BEACON_CFG_FILE = path.join(__dirname, 'beacon-config.json');
const HISTORY_FILE = path.join(__dirname, 'history.json');
const NOTIFY_CFG_FILE = path.join(__dirname, 'notify-config.json');
const SCRCPY_CFG_FILE = path.join(__dirname, 'scrcpy-config.json');
const FFMPEG_LOCAL_EXE = path.join(__dirname, 'bin', 'ffmpeg.exe');
const AUDIO_LOOPBACK_EXE = path.join(__dirname, 'AudioLoopbackHelper.exe');
function getGhPath() {
  const candidates = [
    'C:\\Program Files\\GitHub CLI\\gh.exe',
    'C:\\Program Files (x86)\\GitHub CLI\\gh.exe',
  ];
  for (const c of candidates) {
    if (fs.existsSync(c)) return c;
  }
  const pathEnv = process.env.PATH || '';
  for (const entry of pathEnv.split(path.delimiter)) {
    const trimmed = entry.trim().replace(/^"|"$/g, '');
    if (!trimmed) continue;
    const candidate = path.join(trimmed, process.platform === 'win32' ? 'gh.exe' : 'gh');
    try {
      if (fs.existsSync(candidate)) return candidate;
    } catch {}
  }
  return '';
}

const ALLOWED_LOCAL_HOSTS = new Set([`${UI_HOST}:${UI_PORT}`, `localhost:${UI_PORT}`]);
const ALLOWED_LOCAL_ORIGINS = new Set([`http://${UI_HOST}:${UI_PORT}`, `http://localhost:${UI_PORT}`]);
const BROWSER_IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.svg', '.ico']);
const MAX_THUMB_BYTES = 20 * 1024 * 1024;
const MAX_FULL_IMAGE_BYTES = 50 * 1024 * 1024;

const IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.heic', '.heif', '.bmp', '.dng', '.raw', '.svg']);
const VIDEO_EXTS = new Set(['.mp4', '.mov', '.mkv', '.avi', '.webm', '.3gp', '.m4v', '.ts']);
const AUDIO_EXTS = new Set(['.mp3', '.wav', '.flac', '.aac', '.m4a', '.ogg', '.opus']);

const MIME_MAP = {
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.png': 'image/png',
  '.webp': 'image/webp',
  '.gif': 'image/gif',
  '.bmp': 'image/bmp',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
  '.heic': 'image/heic',
  '.heif': 'image/heif',
  '.mp4': 'video/mp4',
  '.m4v': 'video/mp4',
  '.mov': 'video/quicktime',
  '.mkv': 'video/x-matroska',
  '.avi': 'video/x-msvideo',
  '.webm': 'video/webm',
  '.3gp': 'video/3gpp',
  '.mp3': 'audio/mpeg',
  '.wav': 'audio/wav',
  '.flac': 'audio/flac',
  '.aac': 'audio/aac',
  '.m4a': 'audio/mp4',
  '.ogg': 'audio/ogg',
  '.pdf': 'application/pdf',
  '.txt': 'text/plain; charset=utf-8',
  '.md': 'text/markdown; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.zip': 'application/zip',
  '.apk': 'application/vnd.android.package-archive',
  '.doc': 'application/msword',
  '.docx': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  '.xls': 'application/vnd.ms-excel',
  '.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  '.ppt': 'application/vnd.ms-powerpoint',
  '.pptx': 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
};

// Keep-alive HTTP agent for ultra-low-latency local Win32 tray bridge (127.0.0.1:19877)
const trayKeepAliveAgent = new http.Agent({
  keepAlive: true,
  keepAliveMsecs: 30_000,
  maxSockets: 8,
});

// Pre-allocated 1MB buffer for high-speed memory speedtest
const SPEEDTEST_CHUNK = Buffer.alloc(1024 * 1024, 0x5a);

// IEEE 802.3 CRC32 table for pure-Node zero-dependency streaming ZIP
const CRC32_TABLE = new Uint32Array(256);
for (let i = 0; i < 256; i++) {
  let c = i;
  for (let k = 0; k < 8; k++) {
    c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
  }
  CRC32_TABLE[i] = c >>> 0;
}

function crc32Update(crc, buf) {
  let c = crc ^ 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    c = CRC32_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

const sseClients = new Set();
let activePhone = null; // { ip, name, model, port, version, battery, charging, hasAllFilesPerm, lastSeen }
let history = loadHistory();

// Active transfer state for /api/state & SSE
let transferState = {
  active: false,
  dir: '',
  filename: '',
  percent: 0,
  speedBps: 0,
  transferredBytes: 0,
  totalBytes: 0,
  startedAt: 0,
};
let lastTransferBroadcastAt = 0;

// In-memory upload sessions (receiving on :53318 and outgoing proxy on :19876)
const incomingUploads = new Map();
const outgoingUploads = new Map();

// Guest quick-share ephemeral state
const guestState = {
  enabled: false,
  token: '',
  sharePaths: [],
  createdAt: 0,
};

function updateTransferState(patch, forceBroadcast = false) {
  transferState = { ...transferState, ...patch };
  const now = Date.now();
  if (forceBroadcast || !transferState.active || now - lastTransferBroadcastAt >= 200) {
    lastTransferBroadcastAt = now;
    broadcastSse('state', buildStatePayload());
  }
}

function clearTransferState() {
  transferState = {
    active: false,
    dir: '',
    filename: '',
    percent: 0,
    speedBps: 0,
    transferredBytes: 0,
    totalBytes: 0,
    startedAt: 0,
  };
  lastTransferBroadcastAt = Date.now();
  broadcastSse('state', buildStatePayload());
}

function loadHistory() {
  try {
    if (fs.existsSync(HISTORY_FILE)) {
      const list = JSON.parse(fs.readFileSync(HISTORY_FILE, 'utf8'));
      if (Array.isArray(list)) return list.slice(0, 50);
    }
  } catch {}
  return [];
}

function saveHistory() {
  try {
    writeJsonAtomic(HISTORY_FILE, history.slice(0, 50), 2);
  } catch {}
}

function addHistory(entry) {
  const item = { id: crypto.randomUUID(), ts: Date.now(), ...entry };
  history.unshift(item);
  if (history.length > 50) history = history.slice(0, 50);
  saveHistory();
  broadcastSse('state', buildStatePayload());
  return item;
}

function loadLastPhone() {
  try {
    if (fs.existsSync(LAST_PHONE_FILE)) {
      const data = JSON.parse(fs.readFileSync(LAST_PHONE_FILE, 'utf8'));
      if (data && !Array.isArray(data.history)) {
        data.history = data.ip ? [data.ip] : [];
      }
      return data;
    }
  } catch {}
  return null;
}

function saveLastPhone(info) {
  try {
    const prev = loadLastPhone();
    const list = Array.isArray(prev?.history) ? prev.history.slice() : (prev?.ip ? [prev.ip] : []);
    const merged = [info.ip, ...list.filter((x) => x && x !== info.ip)].slice(0, 10);
    if (
      prev &&
      prev.ip === info.ip &&
      prev.name === (info.name || '我的手机') &&
      JSON.stringify(prev.history || []) === JSON.stringify(merged)
    ) {
      return;
    }
    fs.writeFileSync(
      LAST_PHONE_FILE,
      JSON.stringify({
        ip: info.ip,
        name: info.name || '我的手机',
        port: info.port || DROP_PORT,
        history: merged,
        updatedAt: new Date().toISOString(),
      }),
      'utf8',
    );
  } catch {}
}

function saveAdbHistoryIp(ip) {
  try {
    if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(String(ip || ''))) return;
    const target = `${ip}:5555`;
    let prev = null;
    try {
      if (fs.existsSync(ADB_STATE_FILE)) {
        prev = JSON.parse(fs.readFileSync(ADB_STATE_FILE, 'utf8'));
      }
    } catch {}
    const list = Array.isArray(prev?.history) ? prev.history.slice() : (prev?.target ? [prev.target] : []);
    const merged = [target, ...list.filter((x) => x && x !== target)].slice(0, 10);
    if (prev && prev.target === target && JSON.stringify(prev.history || []) === JSON.stringify(merged)) {
      return;
    }
    fs.writeFileSync(
      ADB_STATE_FILE,
      JSON.stringify({
        ip,
        port: 5555,
        target,
        history: merged,
        updatedAt: new Date().toISOString(),
      }),
      'utf8',
    );
  } catch {}
}

let adbConnectingIp = '';
let lastAdbTryAt = 0;

async function ensureAdbConnected(phoneIp) {
  if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(String(phoneIp || ''))) return;
  saveAdbHistoryIp(phoneIp);
  const now = Date.now();
  if (adbConnectingIp === phoneIp && now - lastAdbTryAt < 15_000) return;
  adbConnectingIp = phoneIp;
  lastAdbTryAt = now;

  try {
    const adb = getAdbPath();
    const target = `${phoneIp}:5555`;
    const devRes = await execCmd(adb, ['devices'], 3_000);
    if (devRes.stdout.includes(`${target}\tdevice`) || devRes.stdout.includes(`${target} device`)) {
      return;
    }
    await execCmd(adb, ['connect', target], 5_000);
  } catch {}
}

async function getConnectedAdbSerial() {
  try {
    const adb = getAdbPath();
    const devRes = await execCmd(adb, ['devices'], 3_000);
    let targetSerial = '';
    for (const line of devRes.stdout.split(/\r?\n/)) {
      const m = line.trim().match(/^(\S+)\s+device$/);
      if (m) {
        targetSerial = m[1];
        if (targetSerial.includes(':')) break;
      }
    }
    return targetSerial;
  } catch {
    return '';
  }
}

let lastAdbWakeAt = 0;
let wakeInFlight = null;

async function wakePhoneAppViaAdb() {
  if (wakeInFlight) return wakeInFlight;
  const now = Date.now();
  if (now - lastAdbWakeAt < 6_000) return false;
  lastAdbWakeAt = now;

  wakeInFlight = (async () => {
    try {
      const adb = getAdbPath();
      let serial = await getConnectedAdbSerial();
      if (!serial) {
        const candidates = [];
        if (lastPhone?.ip) candidates.push(lastPhone.ip);
        if (Array.isArray(lastPhone?.history)) {
          for (const h of lastPhone.history) {
            if (h && !candidates.includes(h)) candidates.push(h);
          }
        }
        for (const ip of candidates.slice(0, 3)) {
          await execCmd(adb, ['connect', `${ip}:5555`], 3_000);
          serial = await getConnectedAdbSerial();
          if (serial) break;
        }
      }
      if (!serial) return false;

      // LiteDrop 2.5: Pure silent wake via explicit broadcast + NotificationListener allowlist.
      // Never launches MainActivity or forces a persistent foreground notification.
      await execCmd(
        adb,
        [
          '-s',
          serial,
          'shell',
          'am',
          'broadcast',
          '-n',
          'com.litedrop.app/.LiteDropBootReceiver',
          '-a',
          'com.litedrop.app.ACTION_WAKE_SILENT',
          '--receiver-include-background',
        ],
        4_000,
      );
      await execCmd(
        adb,
        [
          '-s',
          serial,
          'shell',
          'cmd',
          'notification',
          'allow_listener',
          LITEDROP_NOTIF_LISTENER_COMPONENT,
        ],
        3_000,
      );

      for (let i = 0; i < 6; i++) {
        await new Promise((r) => setTimeout(r, 400));
        await probeKnownPhones({ includeDeep: false });
        if (isPhoneOnline()) return true;
      }
      return isPhoneOnline();
    } catch {
      return false;
    } finally {
      wakeInFlight = null;
    }
  })();

  return wakeInFlight;
}

async function ensurePhoneOnlineOrWake() {
  if (isPhoneOnline()) return true;
  await probeKnownPhones({ includeDeep: true });
  if (isPhoneOnline()) return true;
  return await wakePhoneAppViaAdb();
}

let lastBeaconKey = '';
let beaconSyncing = false;

async function syncBeaconIfNeeded() {
  if (beaconSyncing) return;
  const ghExe = getGhPath();
  if (!ghExe) return;
  let gistId = ENV_BEACON_GIST_ID;
  if (!gistId && fs.existsSync(BEACON_CFG_FILE)) {
    try {
      const cfg = JSON.parse(fs.readFileSync(BEACON_CFG_FILE, 'utf8'));
      gistId = String(cfg?.gistId || '').trim();
    } catch {}
  }
  if (!gistId) return;

  const ips = getLocalLanIps().map((x) => x.ip).sort();
  const tailscaleIp = getTailscaleIp();
  const allIps = tailscaleIp ? [...ips, tailscaleIp] : ips;
  if (allIps.length === 0) return;
  const key = allIps.join(',');
  if (key === lastBeaconKey) return;

  beaconSyncing = true;
  const tmpFile = path.join(os.tmpdir(), `litedrop-beacon-${crypto.randomUUID()}.json`);
  try {
    const contentStr = JSON.stringify({
      app: 'litedrop',
      version: APP_VERSION,
      pcName: os.hostname(),
      ips,
      tailscaleIp: tailscaleIp || '',
      port: DROP_PORT,
      updatedAt: new Date().toISOString(),
    });
    const patchBody = JSON.stringify({
      files: {
        'litedrop-pc-beacon.json': { content: contentStr },
      },
    });
    fs.writeFileSync(tmpFile, patchBody, 'utf8');
    const res = await execCmd(ghExe, ['api', '-X', 'PATCH', `gists/${gistId}`, '--input', tmpFile], 15_000);
    if (res.code === 0) {
      lastBeaconKey = key;
    }
  } catch {} finally {
    beaconSyncing = false;
    try { if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile); } catch {}
  }
}

function findWinGetScrcpyTool(exeName) {
  const localAppData = process.env.LOCALAPPDATA || '';
  if (localAppData) {
    const linkCandidate = path.join(localAppData, 'Microsoft', 'WinGet', 'Links', exeName);
    if (fs.existsSync(linkCandidate)) return linkCandidate;

    const pkgRoot = path.join(localAppData, 'Microsoft', 'WinGet', 'Packages');
    try {
      if (fs.existsSync(pkgRoot)) {
        const dirs = fs.readdirSync(pkgRoot, { withFileTypes: true })
          .filter((d) => d.isDirectory() && /^Genymobile\.scrcpy_/i.test(d.name))
          .map((d) => d.name)
          .sort()
          .reverse();
        for (const dirName of dirs) {
          const pkgDir = path.join(pkgRoot, dirName);
          const direct = path.join(pkgDir, exeName);
          if (fs.existsSync(direct)) return direct;
          const subs = fs.readdirSync(pkgDir, { withFileTypes: true })
            .filter((d) => d.isDirectory())
            .map((d) => d.name)
            .sort()
            .reverse();
          for (const sub of subs) {
            const nested = path.join(pkgDir, sub, exeName);
            if (fs.existsSync(nested)) return nested;
          }
        }
      }
    } catch {}
  }

  const pathEnv = process.env.PATH || '';
  for (const entry of pathEnv.split(path.delimiter)) {
    const trimmed = entry.trim().replace(/^"|"$/g, '');
    if (!trimmed) continue;
    const candidate = path.join(trimmed, exeName);
    try {
      if (fs.existsSync(candidate)) return candidate;
    } catch {}
  }
  return '';
}

let cachedScrcpyExe = '';
function getScrcpyPath() {
  if (cachedScrcpyExe && fs.existsSync(cachedScrcpyExe)) return cachedScrcpyExe;
  cachedScrcpyExe = findWinGetScrcpyTool('scrcpy.exe');
  return cachedScrcpyExe;
}

function getAdbPath() {
  const fixed = 'C:\\android-toolchain\\sdk\\platform-tools\\adb.exe';
  if (fs.existsSync(fixed)) return fixed;
  const fromWinGet = findWinGetScrcpyTool('adb.exe');
  return fromWinGet || 'adb.exe';
}

function getFileKind(filename) {
  const ext = path.extname(filename).toLowerCase();
  if (IMAGE_EXTS.has(ext)) return 'image';
  if (VIDEO_EXTS.has(ext)) return 'video';
  if (AUDIO_EXTS.has(ext)) return 'audio';
  return 'file';
}

function isMediaFile(filename) {
  const kind = getFileKind(filename);
  return kind === 'image' || kind === 'video';
}

function getMimeType(filePath) {
  const ext = path.extname(String(filePath || '')).toLowerCase();
  return MIME_MAP[ext] || 'application/octet-stream';
}

function sanitizeFilename(rawName) {
  const base = path.basename(String(rawName || 'file')).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').trim();
  return base || `file_${Date.now()}`;
}

function sanitizeRelPath(rawRelPath) {
  if (!rawRelPath || typeof rawRelPath !== 'string') return '';
  const parts = rawRelPath
    .replace(/\\/g, '/')
    .split('/')
    .map((p) => p.trim())
    .filter((p) => p && p !== '.' && p !== '..')
    .map((p) => p.replace(/[<>:"/\\|?*\x00-\x1f]/g, '_'));
  return parts.join(path.sep);
}

function sanitizeUploadId(rawId) {
  const clean = String(rawId || '').replace(/[^a-zA-Z0-9_-]/g, '');
  return clean || crypto.randomUUID().replace(/-/g, '');
}

function getUniqueLocalPath(dir, filename) {
  fs.mkdirSync(dir, { recursive: true });
  const ext = path.extname(filename);
  const stem = path.basename(filename, ext);
  let candidate = path.join(dir, filename);
  let idx = 1;
  while (fs.existsSync(candidate)) {
    candidate = path.join(dir, `${stem} (${idx})${ext}`);
    idx += 1;
  }
  return candidate;
}

function getLocalLanIps() {
  const ips = [];
  const ifaces = os.networkInterfaces();
  for (const [name, addrs] of Object.entries(ifaces)) {
    if (!addrs || /Loopback|vEthernet|WSL|VMware|VirtualBox|Clash|Mihomo|Meta|SingBox|WireGuard|Tailscale|ZeroTier/i.test(name)) continue;
    for (const addr of addrs) {
      if (addr.family !== 'IPv4' || addr.internal) continue;
      if (/^(127\.|169\.254\.|198\.18\.)/.test(addr.address)) continue;
      ips.push({ iface: name, ip: addr.address, netmask: addr.netmask });
    }
  }
  return ips;
}

function isTailscaleCgnatIp(ip) {
  const parts = String(ip || '').split('.').map(Number);
  if (parts.length !== 4 || parts.some((n) => Number.isNaN(n) || n < 0 || n > 255)) return false;
  return parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127;
}

function getTailscaleIp() {
  const ifaces = os.networkInterfaces();
  let fallback = '';
  for (const [name, addrs] of Object.entries(ifaces)) {
    if (!addrs) continue;
    for (const addr of addrs) {
      if (addr.family !== 'IPv4' || addr.internal) continue;
      if (isTailscaleCgnatIp(addr.address)) {
        if (/tailscale/i.test(name)) return addr.address;
        if (!fallback) fallback = addr.address;
      }
    }
  }
  return fallback;
}

function getBroadcastTargets() {
  const targets = new Set(['255.255.255.255']);
  for (const item of getLocalLanIps()) {
    try {
      const ipParts = item.ip.split('.').map(Number);
      const maskParts = (item.netmask || '255.255.255.0').split('.').map(Number);
      const bcast = ipParts.map((v, i) => (v | (~maskParts[i] & 255))).join('.');
      targets.add(bcast);
    } catch {}
  }
  return Array.from(targets);
}

function execCmd(exe, args, timeoutMs = 15_000) {
  return new Promise((resolve) => {
    const child = spawn(exe, args, { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
    const out = [];
    const err = [];
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      try { child.kill('SIGTERM'); } catch {}
    }, timeoutMs);
    child.stdout.on('data', (c) => out.push(c));
    child.stderr.on('data', (c) => err.push(c));
    child.on('error', (e) => {
      clearTimeout(timer);
      resolve({ code: -1, stdout: Buffer.concat(out).toString('utf8'), stderr: e.message, timedOut });
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      resolve({ code: code ?? -1, stdout: Buffer.concat(out).toString('utf8'), stderr: Buffer.concat(err).toString('utf8'), timedOut });
    });
  });
}

async function setWindowsClipboard(text) {
  const b64Utf8 = Buffer.from(String(text), 'utf8').toString('base64');
  const psScript = `$t = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${b64Utf8}')); Set-Clipboard -Value $t`;
  const encodedCmd = Buffer.from(psScript, 'utf16le').toString('base64');
  await execCmd('powershell.exe', ['-NoProfile', '-STA', '-EncodedCommand', encodedCmd], 5_000);
}

function isHttpUrl(text) {
  const s = String(text || '').trim();
  if (!/^https?:\/\/\S+$/i.test(s)) return false;
  try {
    const u = new URL(s);
    return u.protocol === 'http:' || u.protocol === 'https:';
  } catch {
    return false;
  }
}

function writeJsonAtomic(filePath, data, spaces = 0) {
  const dir = path.dirname(filePath);
  if (!fs.existsSync(dir)) fs.mkdirSync(dir, { recursive: true });
  const tmpPath = `${filePath}.${process.pid}.${crypto.randomBytes(4).toString('hex')}.tmp`;
  try {
    const content = spaces ? JSON.stringify(data, null, spaces) : JSON.stringify(data);
    fs.writeFileSync(tmpPath, content, 'utf8');
    fs.renameSync(tmpPath, filePath);
  } catch (err) {
    try { if (fs.existsSync(tmpPath)) fs.unlinkSync(tmpPath); } catch {}
    throw err;
  }
}

function openUrlInWindowsBrowser(url) {
  const cleanUrl = String(url || '').trim();
  if (!isHttpUrl(cleanUrl)) return false;
  try {
    const child = spawn('rundll32.exe', ['url.dll,FileProtocolHandler', cleanUrl], {
      detached: true,
      stdio: 'ignore',
      windowsHide: true,
    });
    child.unref();
    return true;
  } catch {
    return false;
  }
}

async function getDefaultGateways() {
  const gws = [];
  const res = await execCmd('route.exe', ['print', '0.0.0.0'], 2_500);
  for (const line of res.stdout.split(/\r?\n/)) {
    const m = line.match(/^\s*0\.0\.0\.0\s+0\.0\.0\.0\s+(\d{1,3}(?:\.\d{1,3}){3})\s+/);
    if (m && m[1] !== '0.0.0.0' && !gws.includes(m[1])) {
      gws.push(m[1]);
    }
  }
  return gws;
}

function pingPhonePath(ip, port, reqPath, timeoutMs) {
  return new Promise((resolve) => {
    const req = http.get(
      { host: ip, port, path: reqPath, timeout: timeoutMs },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          if (res.statusCode !== 200) {
            resolve(null);
            return;
          }
          try {
            const data = JSON.parse(Buffer.concat(chunks).toString('utf8'));
            if (data && data.ok && data.app === 'litedrop' && data.role === 'phone') {
              resolve({
                ip,
                name: data.name || data.model || '我的手机',
                model: data.model || data.name || '我的手机',
                port: Number(data.port) || port,
                version: data.version || '1.1.0',
                battery: typeof data.battery === 'number' ? data.battery : null,
                charging: Boolean(data.charging),
                hasAllFilesPerm: Boolean(data.hasAllFilesPerm),
                notifAccessGranted: typeof data.notifAccessGranted === 'boolean' ? data.notifAccessGranted : undefined,
                notifMirrorEnabled: typeof data.notifMirrorEnabled === 'boolean' ? data.notifMirrorEnabled : undefined,
                notifListenerConnected: typeof data.notifListenerConnected === 'boolean' ? data.notifListenerConnected : undefined,
              });
              return;
            }
          } catch {}
          resolve(null);
        });
      },
    );
    req.on('timeout', () => {
      req.destroy();
      resolve(null);
    });
    req.on('error', () => resolve(null));
  });
}

async function pingPhone(ip, port = DROP_PORT, timeoutMs = 1200) {
  const v2 = await pingPhonePath(ip, port, '/api/ping', timeoutMs);
  if (v2) return v2;
  return pingPhonePath(ip, port, '/litedrop/ping', timeoutMs);
}

let isProbing = false;
let activeProbePromise = null;
let lastDeepProbeAt = 0;
let lastLanIpsKey = getLocalLanIps().map((x) => x.ip).sort().join(',');
let lastKnownOnline = false;

function isPhoneOnline() {
  return Boolean(activePhone && Date.now() - activePhone.lastSeen < 15_000);
}

function setPhoneSeen(info) {
  const wasOnline = isPhoneOnline();
  const prev = activePhone;
  const next = {
    ip: info.ip,
    name: info.name || prev?.name || '我的手机',
    model: info.model || info.name || prev?.model || prev?.name || '我的手机',
    port: Number(info.port) || prev?.port || DROP_PORT,
    version: info.version || prev?.version || '2.0.0',
    battery: typeof info.battery === 'number' ? info.battery : (prev?.ip === info.ip ? (prev?.battery ?? null) : null),
    charging: typeof info.charging === 'boolean' ? info.charging : (prev?.ip === info.ip ? Boolean(prev?.charging) : false),
    hasAllFilesPerm: typeof info.hasAllFilesPerm === 'boolean'
      ? info.hasAllFilesPerm
      : (prev?.ip === info.ip ? Boolean(prev?.hasAllFilesPerm) : false),
    notifAccessGranted: typeof info.notifAccessGranted === 'boolean'
      ? info.notifAccessGranted
      : (prev?.ip === info.ip ? prev?.notifAccessGranted : undefined),
    notifMirrorEnabled: typeof info.notifMirrorEnabled === 'boolean'
      ? info.notifMirrorEnabled
      : (prev?.ip === info.ip ? prev?.notifMirrorEnabled : undefined),
    notifListenerConnected: typeof info.notifListenerConnected === 'boolean'
      ? info.notifListenerConnected
      : (prev?.ip === info.ip ? prev?.notifListenerConnected : undefined),
    lastSeen: Date.now(),
  };
  activePhone = next;
  lastKnownOnline = true;
  if (!prev || prev.ip !== next.ip || prev.name !== next.name) {
    saveLastPhone(next);
  }
  const changed = !wasOnline ||
    !prev ||
    prev.ip !== next.ip ||
    prev.name !== next.name ||
    prev.model !== next.model ||
    prev.battery !== next.battery ||
    prev.charging !== next.charging ||
    prev.hasAllFilesPerm !== next.hasAllFilesPerm ||
    prev.notifAccessGranted !== next.notifAccessGranted ||
    prev.notifMirrorEnabled !== next.notifMirrorEnabled ||
    prev.notifListenerConnected !== next.notifListenerConnected;
  if (changed) {
    broadcastSse('state', buildStatePayload());
  }
  maybeAutoHealNotifListener(next);
}

const LITEDROP_NOTIF_LISTENER_COMPONENT = 'com.litedrop.app/com.litedrop.app.LiteDropNotifService';
let notifHealInFlight = false;
let lastNotifHealAt = 0;
let notifDisconnectedSince = 0;

async function rebindPhoneNotifListenerViaAdb({ force = false } = {}) {
  if (notifHealInFlight) {
    return { ok: false, skipped: 'in_flight' };
  }
  const now = Date.now();
  if (!force && now - lastNotifHealAt < 60_000) {
    return { ok: false, skipped: 'cooldown' };
  }
  notifHealInFlight = true;
  lastNotifHealAt = now;
  try {
    const adbConn = await ensureAdbSerial();
    if (!adbConn.ok || !adbConn.serial) {
      return { ok: false, error: adbConn.error || 'adb_unavailable' };
    }
    const adb = getAdbPath();
    await execCmd(adb, ['-s', adbConn.serial, 'shell', 'cmd', 'notification', 'disallow_listener', LITEDROP_NOTIF_LISTENER_COMPONENT], 5_000);
    await new Promise((r) => setTimeout(r, 450));
    await execCmd(adb, ['-s', adbConn.serial, 'shell', 'cmd', 'notification', 'allow_listener', LITEDROP_NOTIF_LISTENER_COMPONENT], 5_000);
    await new Promise((r) => setTimeout(r, 1200));

    let connected = undefined;
    if (activePhone?.ip) {
      const hit = await pingPhone(activePhone.ip, activePhone.port || DROP_PORT, 2000).catch(() => null);
      if (hit && typeof hit.notifListenerConnected === 'boolean') {
        connected = hit.notifListenerConnected;
        setPhoneSeen(hit);
      }
    }
    return { ok: true, adbRebound: true, serial: adbConn.serial, notifListenerConnected: connected };
  } catch (err) {
    return { ok: false, error: err?.message || 'adb_rebind_failed' };
  } finally {
    notifHealInFlight = false;
  }
}

function maybeAutoHealNotifListener(phone) {
  if (!phone) return;
  if (phone.notifListenerConnected === true) {
    notifDisconnectedSince = 0;
    return;
  }
  if (phone.notifAccessGranted === true && phone.notifMirrorEnabled === true && phone.notifListenerConnected === false) {
    const now = Date.now();
    if (!notifDisconnectedSince) {
      notifDisconnectedSince = now;
      return;
    }
    if (!notifHealInFlight && (now - notifDisconnectedSince) >= 8_000 && (now - lastNotifHealAt) >= 60_000) {
      rebindPhoneNotifListenerViaAdb({ force: false }).catch(() => {});
    }
  } else {
    notifDisconnectedSince = 0;
  }
}

function checkLanIpChanges() {
  const key = getLocalLanIps().map((x) => x.ip).sort().join(',');
  if (key !== lastLanIpsKey) {
    lastLanIpsKey = key;
    lastDeepProbeAt = 0;
    broadcastSse('state', buildStatePayload());
    syncBeaconIfNeeded().catch(() => {});
    return true;
  }
  return false;
}

async function probeKnownPhones({ includeDeep = true } = {}) {
  if (isProbing) {
    return activeProbePromise || null;
  }
  isProbing = true;
  activeProbePromise = (async () => {
    try {
      const candidates = new Set();
      if (activePhone?.ip) candidates.add(activePhone.ip);
      const last = loadLastPhone();
      if (last?.ip) candidates.add(last.ip);
      if (Array.isArray(last?.history)) {
        for (const hip of last.history) {
          if (hip) candidates.add(hip);
        }
      }

      if (includeDeep) {
        lastDeepProbeAt = Date.now();
        const gws = await getDefaultGateways();
        for (const gw of gws) candidates.add(gw);

        const adb = getAdbPath();
        const devRes = await execCmd(adb, ['devices'], 3_000);
        for (const line of devRes.stdout.split(/\r?\n/)) {
          const m = line.match(/^(\d{1,3}(?:\.\d{1,3}){3}):\d+\s+device/);
          if (m) candidates.add(m[1]);
        }
      }

      if (candidates.size > 0) {
        const results = await Promise.all(Array.from(candidates).map((ip) => pingPhone(ip, DROP_PORT, 1100)));
        const hit = results.find(Boolean);
        if (hit) {
          setPhoneSeen(hit);
          return hit;
        }
      }

      if (lastKnownOnline && !isPhoneOnline()) {
        lastKnownOnline = false;
        broadcastSse('state', buildStatePayload());
      }
      return null;
    } finally {
      isProbing = false;
      activeProbePromise = null;
    }
  })();
  return activeProbePromise;
}

let lastAutoSilentWakeAt = 0;

async function heartbeatTick() {
  checkLanIpChanges();
  if (isProbing) return;

  if (isPhoneOnline() && activePhone?.ip) {
    isProbing = true;
    try {
      const hit = await pingPhone(activePhone.ip, activePhone.port || DROP_PORT, 1200);
      if (hit) {
        setPhoneSeen(hit);
      } else if (lastKnownOnline && !isPhoneOnline()) {
        lastKnownOnline = false;
        broadcastSse('state', buildStatePayload());
      }
    } finally {
      isProbing = false;
    }
    return;
  }

  if (lastKnownOnline && !isPhoneOnline()) {
    lastKnownOnline = false;
    broadcastSse('state', buildStatePayload());
  }

  if (Date.now() - lastDeepProbeAt >= 30_000) {
    await probeKnownPhones({ includeDeep: true });
    if (!isPhoneOnline() && Date.now() - lastAutoSilentWakeAt >= 90_000) {
      lastAutoSilentWakeAt = Date.now();
      wakePhoneAppViaAdb().catch(() => {});
    }
  }
}

function getGuestPublicUrl() {
  if (!guestState.enabled || !guestState.token) return '';
  const ips = getLocalLanIps().map((x) => x.ip);
  const host = ips[0] || getTailscaleIp() || '127.0.0.1';
  return `http://${host}:${DROP_PORT}/guest/${guestState.token}`;
}

function buildPairInfo() {
  const ips = getLocalLanIps().map((x) => x.ip);
  const tailscaleIp = getTailscaleIp() || '';
  const allIps = tailscaleIp ? [...ips, tailscaleIp] : ips;
  const params = new URLSearchParams();
  params.set('ips', allIps.join(','));
  params.set('port', String(DROP_PORT));
  params.set('token', LITEDROP_TOKEN);
  params.set('name', os.hostname());
  if (tailscaleIp) params.set('ts', tailscaleIp);
  return {
    ok: true,
    name: os.hostname(),
    ips,
    tailscaleIp,
    port: DROP_PORT,
    token: LITEDROP_TOKEN,
    qrPayload: `litedrop://pair?${params.toString()}`,
  };
}

function buildStatePayload() {
  const online = isPhoneOnline();
  const scrcpyPath = getScrcpyPath();
  const lanIps = getLocalLanIps().map((x) => x.ip);
  const tailscaleIp = getTailscaleIp() || '';
  const phoneObj = {
    online,
    ip: online ? activePhone.ip : '',
    name: online ? activePhone.name : '',
    model: online ? (activePhone.model || activePhone.name) : '',
    port: online ? (activePhone.port || DROP_PORT) : DROP_PORT,
    version: online ? (activePhone.version || '2.0.0') : '',
    battery: online ? activePhone.battery : null,
    charging: online ? Boolean(activePhone.charging) : false,
    hasAllFilesPerm: online ? Boolean(activePhone.hasAllFilesPerm) : false,
    notifAccessGranted: online ? activePhone.notifAccessGranted : undefined,
    notifMirrorEnabled: online ? activePhone.notifMirrorEnabled : undefined,
    notifListenerConnected: online ? activePhone.notifListenerConnected : undefined,
  };
  return {
    ok: true,
    version: APP_VERSION,
    phoneOnline: online,
    phone: phoneObj,
    pc: {
      name: os.hostname(),
      ips: lanIps,
      tailscaleIp,
      port: DROP_PORT,
      udpPort: UDP_INPUT_PORT,
      version: APP_VERSION,
    },
    transfer: {
      active: transferState.active,
      dir: transferState.dir,
      percent: transferState.percent,
      filename: transferState.filename,
      speedBps: transferState.speedBps,
      transferredBytes: transferState.transferredBytes,
      totalBytes: transferState.totalBytes,
    },
    guest: {
      enabled: guestState.enabled,
      url: getGuestPublicUrl(),
      token: guestState.enabled ? guestState.token : '',
      shareCount: guestState.sharePaths.length,
    },
    lastPhone: loadLastPhone(),
    pcName: os.hostname(),
    pcIps: lanIps,
    dropPort: DROP_PORT,
    picturesDir: PICTURES_DIR,
    downloadsDir: DOWNLOADS_DIR,
    scrcpyAvailable: Boolean(scrcpyPath && fs.existsSync(scrcpyPath)),
    scrcpy: getScrcpyStatusSnapshot(),
    artemisHint: {
      host: tailscaleIp || lanIps[0] || '',
      tailscaleIp,
      lanIp: lanIps[0] || '',
      tip: '配合 Apollo + Artemis 可体验 120Hz 满血桌面/游戏串流',
    },
    history,
  };
}

function broadcastSse(event, data) {
  const payload = `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
  for (const res of [...sseClients]) {
    if (res.destroyed || res.writableEnded || res.writableLength > 262144) {
      sseClients.delete(res);
      try { res.destroy(); } catch {}
      continue;
    }
    try {
      res.write(payload);
    } catch {
      sseClients.delete(res);
    }
  }
}

setInterval(() => {
  for (const res of [...sseClients]) {
    if (res.destroyed || res.writableEnded || res.writableLength > 262144) {
      sseClients.delete(res);
      try { res.destroy(); } catch {}
      continue;
    }
    try { res.write(': ping\n\n'); } catch { sseClients.delete(res); }
  }
}, 25000).unref();

function setCorsHeaders(res) {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, PUT, DELETE, HEAD, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-LiteDrop-Token, X-File-Name, X-File-Size, Range');
  res.setHeader(
    'Access-Control-Expose-Headers',
    'Content-Range, Content-Length, Accept-Ranges, Content-Disposition, X-LiteDrop-Codec, X-LiteDrop-Encoder, X-LiteDrop-Fps, X-LiteDrop-Audio',
  );
}

function sendJson(res, status, data, withCors = false) {
  if (withCors) setCorsHeaders(res);
  const buf = Buffer.from(JSON.stringify(data), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': buf.length,
  });
  res.end(buf);
}

async function readJsonBody(req, maxBytes = 4 * 1024 * 1024) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    if (total > maxBytes) throw new Error('请求体过大');
    chunks.push(chunk);
  }
  const raw = Buffer.concat(chunks).toString('utf8').trim();
  return raw ? JSON.parse(raw) : {};
}

function isTokenValid(req, reqUrl) {
  if (req.headers['x-litedrop-token'] === LITEDROP_TOKEN) return true;
  if (reqUrl && reqUrl.searchParams.get('token') === LITEDROP_TOKEN) return true;
  return false;
}

// ============================================================
// Helper: scrcpy 5.0.1 Full-Featured Wireless Mirroring Engine (v2.3)
// ============================================================
const DEFAULT_SCRCPY_OPTIONS = {
  audio: true,
  turnScreenOff: false,
  alwaysOnTop: false,
  preset: 'hd', // 'smooth' | 'hd' | 'ultra'
  record: false,
};

function normalizeScrcpyOptions(raw, fallback = DEFAULT_SCRCPY_OPTIONS) {
  const base = fallback && typeof fallback === 'object' ? fallback : DEFAULT_SCRCPY_OPTIONS;
  const src = raw && typeof raw === 'object' ? raw : {};
  const presetRaw = typeof src.preset === 'string' ? src.preset.trim().toLowerCase() : base.preset;
  const preset = ['smooth', 'hd', 'ultra'].includes(presetRaw) ? presetRaw : 'hd';
  return {
    audio: typeof src.audio === 'boolean' ? src.audio : Boolean(base.audio),
    turnScreenOff: typeof src.turnScreenOff === 'boolean' ? src.turnScreenOff : Boolean(base.turnScreenOff),
    alwaysOnTop: typeof src.alwaysOnTop === 'boolean' ? src.alwaysOnTop : Boolean(base.alwaysOnTop),
    preset,
    record: typeof src.record === 'boolean' ? src.record : Boolean(base.record),
  };
}

function loadScrcpyConfig() {
  try {
    if (fs.existsSync(SCRCPY_CFG_FILE)) {
      const parsed = JSON.parse(fs.readFileSync(SCRCPY_CFG_FILE, 'utf8'));
      return normalizeScrcpyOptions(parsed, DEFAULT_SCRCPY_OPTIONS);
    }
  } catch {}
  return { ...DEFAULT_SCRCPY_OPTIONS };
}

function saveScrcpyConfig(opts) {
  try {
    const clean = normalizeScrcpyOptions(opts, DEFAULT_SCRCPY_OPTIONS);
    writeJsonAtomic(SCRCPY_CFG_FILE, clean, 2);
    return clean;
  } catch {
    return normalizeScrcpyOptions(opts, DEFAULT_SCRCPY_OPTIONS);
  }
}

const scrcpyState = {
  child: null,
  pid: null,
  running: false,
  options: loadScrcpyConfig(),
  recordPath: '',
  lastRecordPath: '',
  startedAt: 0,
  serial: '',
};

function formatScrcpyTimestamp(d = new Date()) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}_${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}`;
}

function getScrcpyStatusSnapshot() {
  const scrcpyPath = getScrcpyPath();
  return {
    running: Boolean(scrcpyState.running && scrcpyState.pid),
    pid: scrcpyState.running ? scrcpyState.pid : null,
    options: { ...scrcpyState.options },
    recordPath: scrcpyState.running ? (scrcpyState.recordPath || '') : (scrcpyState.lastRecordPath || ''),
    recordDir: SCRCPY_RECORD_DIR,
    startedAt: scrcpyState.running ? scrcpyState.startedAt : 0,
    scrcpyAvailable: Boolean(scrcpyPath && fs.existsSync(scrcpyPath)),
  };
}

async function findRunningScrcpyPid() {
  try {
    const res = await execCmd('tasklist', ['/FI', 'IMAGENAME eq scrcpy.exe', '/FO', 'CSV', '/NH'], 3_500);
    for (const line of res.stdout.split(/\r?\n/)) {
      const m = line.trim().match(/^"scrcpy\.exe","(\d+)"/i);
      if (m) return Number(m[1]);
    }
  } catch {}
  return null;
}

async function getScrcpyStatus() {
  const externalPid = await findRunningScrcpyPid();
  if (externalPid) {
    if (!scrcpyState.running || scrcpyState.pid !== externalPid) {
      scrcpyState.running = true;
      scrcpyState.pid = externalPid;
    }
  } else if (scrcpyState.running) {
    scrcpyState.running = false;
    scrcpyState.pid = null;
    scrcpyState.child = null;
    if (scrcpyState.recordPath) {
      scrcpyState.lastRecordPath = scrcpyState.recordPath;
      scrcpyState.recordPath = '';
    }
    broadcastSse('state', buildStatePayload());
  }
  return { ok: true, ...getScrcpyStatusSnapshot() };
}

function buildScrcpyArgs(serial, opts, recordPath) {
  const args = ['-s', serial];
  if (opts.audio) {
    args.push('--audio-codec=opus');
  } else {
    args.push('--no-audio');
  }
  if (opts.turnScreenOff) {
    args.push('--turn-screen-off', '--stay-awake');
  }
  if (opts.alwaysOnTop) {
    args.push('--always-on-top');
  }
  if (opts.preset === 'smooth') {
    args.push('-m', '1024', '--max-fps', '60', '-b', '4M');
  } else if (opts.preset === 'ultra') {
    args.push('-m', '0', '--max-fps', '120', '-b', '16M');
  } else {
    args.push('-m', '1600', '--max-fps', '60', '-b', '8M');
  }
  if (opts.record && recordPath) {
    args.push('--record', recordPath);
  }
  return args;
}

async function launchScrcpy(rawOptions = null) {
  const hasIncomingOpts = rawOptions && typeof rawOptions === 'object' && Object.keys(rawOptions).length > 0;
  const opts = hasIncomingOpts
    ? saveScrcpyConfig(normalizeScrcpyOptions(rawOptions, scrcpyState.options))
    : loadScrcpyConfig();
  scrcpyState.options = opts;

  const existingPid = await findRunningScrcpyPid();
  if (existingPid) {
    scrcpyState.running = true;
    scrcpyState.pid = existingPid;
    broadcastSse('state', buildStatePayload());
    return {
      ok: true,
      alreadyRunning: true,
      ...getScrcpyStatusSnapshot(),
      message: '手机投屏窗口已经在运行了',
    };
  }

  const scrcpyExe = getScrcpyPath();
  if (!scrcpyExe || !fs.existsSync(scrcpyExe)) {
    return {
      ok: false,
      scrcpyAvailable: false,
      error: '未找到投屏程序 scrcpy.exe（请确认已通过 WinGet 安装或已加入 PATH）',
    };
  }

  const adb = getAdbPath();
  const serialRes = await ensureAdbSerial();
  const targetSerial = serialRes?.ok ? serialRes.serial : await getConnectedAdbSerial();
  if (!targetSerial) {
    return {
      ok: false,
      ...getScrcpyStatusSnapshot(),
      error: '当前没有连上无线调试（投屏依赖无线调试），可以先点右上角小胶囊重连。',
    };
  }

  let recordPath = '';
  if (opts.record) {
    try {
      fs.mkdirSync(SCRCPY_RECORD_DIR, { recursive: true });
      recordPath = path.join(SCRCPY_RECORD_DIR, `scrcpy_${formatScrcpyTimestamp()}.mp4`);
    } catch {
      fs.mkdirSync(DOWNLOADS_DIR, { recursive: true });
      recordPath = path.join(DOWNLOADS_DIR, `scrcpy_${formatScrcpyTimestamp()}.mp4`);
    }
  }

  const args = buildScrcpyArgs(targetSerial, opts, recordPath);
  const child = spawn(scrcpyExe, args, {
    cwd: path.dirname(scrcpyExe),
    env: { ...process.env, ADB: adb },
    detached: false,
    stdio: ['ignore', 'ignore', 'pipe'],
    windowsHide: true,
  });

  let stderrBuf = '';
  let earlyExited = false;
  let earlyCode = null;
  let earlyErr = '';

  if (child.stderr) {
    child.stderr.on('data', (chunk) => {
      stderrBuf = (stderrBuf + chunk.toString('utf8')).slice(-2048);
    });
  }

  scrcpyState.child = child;
  scrcpyState.pid = child.pid || null;
  scrcpyState.running = true;
  scrcpyState.recordPath = recordPath;
  scrcpyState.startedAt = Date.now();
  scrcpyState.serial = targetSerial;

  child.on('error', (err) => {
    earlyExited = true;
    earlyErr = err?.message || String(err);
    if (scrcpyState.child === child) {
      scrcpyState.child = null;
      scrcpyState.pid = null;
      scrcpyState.running = false;
      scrcpyState.recordPath = '';
      broadcastSse('state', buildStatePayload());
    }
  });

  child.on('exit', (code) => {
    earlyExited = true;
    earlyCode = code;
    if (scrcpyState.child === child) {
      scrcpyState.child = null;
      scrcpyState.pid = null;
      scrcpyState.running = false;
      if (scrcpyState.recordPath) {
        scrcpyState.lastRecordPath = scrcpyState.recordPath;
        scrcpyState.recordPath = '';
      }
      broadcastSse('state', buildStatePayload());
    }
  });

  // Brief wait to surface immediate launch failures (e.g. bad ADB auth or audio flag error)
  await new Promise((r) => setTimeout(r, 400));

  if (earlyExited && earlyCode !== 0) {
    const detail = (earlyErr || stderrBuf.trim().split(/\r?\n/).slice(-2).join(' | ')).trim();
    return {
      ok: false,
      ...getScrcpyStatusSnapshot(),
      error: detail ? `投屏启动失败：${detail}` : '投屏启动失败，请确认手机已解锁并保持无线调试在线',
    };
  }

  broadcastSse('state', buildStatePayload());
  return {
    ok: true,
    alreadyRunning: false,
    ...getScrcpyStatusSnapshot(),
    message: recordPath ? '已开启无线投屏并同步录屏' : '正在打开手机无线投屏窗口...',
  };
}

async function stopScrcpy() {
  const savedRecordPath = scrcpyState.recordPath || scrcpyState.lastRecordPath || '';
  const pid = scrcpyState.pid || await findRunningScrcpyPid();

  if (!pid) {
    scrcpyState.running = false;
    scrcpyState.pid = null;
    scrcpyState.child = null;
    if (scrcpyState.recordPath) {
      scrcpyState.lastRecordPath = scrcpyState.recordPath;
      scrcpyState.recordPath = '';
    }
    broadcastSse('state', buildStatePayload());
    return {
      ok: true,
      running: false,
      recordPath: savedRecordPath,
      recordExists: Boolean(savedRecordPath && fs.existsSync(savedRecordPath)),
      message: '投屏当前未运行',
    };
  }

  // Step 1: Gentle WM_CLOSE (taskkill without /F) so scrcpy flushes MP4 moov trailer cleanly
  await execCmd('taskkill', ['/PID', String(pid)], 3_000).catch(() => {});

  // Wait up to 4.2s for clean exit (especially important when recording MP4)
  const deadline = Date.now() + 4_200;
  let stillAlive = true;
  while (Date.now() < deadline) {
    const checkPid = await findRunningScrcpyPid();
    if (!checkPid) {
      stillAlive = false;
      break;
    }
    await new Promise((r) => setTimeout(r, 200));
  }

  // Step 2: Fallback forceful termination only if gentle close timed out
  if (stillAlive) {
    await execCmd('taskkill', ['/PID', String(pid), '/T', '/F'], 3_000).catch(() => {});
    await new Promise((r) => setTimeout(r, 250));
  }

  scrcpyState.child = null;
  scrcpyState.pid = null;
  scrcpyState.running = false;
  if (scrcpyState.recordPath) {
    scrcpyState.lastRecordPath = scrcpyState.recordPath;
    scrcpyState.recordPath = '';
  }
  broadcastSse('state', buildStatePayload());

  const finalPath = savedRecordPath || scrcpyState.lastRecordPath || '';
  const recordExists = Boolean(finalPath && fs.existsSync(finalPath));
  return {
    ok: true,
    running: false,
    pid: null,
    options: { ...scrcpyState.options },
    recordPath: finalPath,
    recordExists,
    message: recordExists ? '已停止投屏，录屏文件已完整保存' : '已停止无线投屏',
  };
}

async function handleScrcpyRoutes(req, res, reqUrl, withCors) {
  const pathname = reqUrl.pathname;

  if (req.method === 'GET' && pathname === '/api/scrcpy/status') {
    const result = await getScrcpyStatus();
    sendJson(res, 200, result, withCors);
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/scrcpy') {
    const body = await readJsonBody(req).catch(() => ({}));
    const result = await launchScrcpy(body);
    sendJson(res, 200, result, withCors);
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/scrcpy/config') {
    const body = await readJsonBody(req).catch(() => ({}));
    scrcpyState.options = saveScrcpyConfig(normalizeScrcpyOptions(body, scrcpyState.options));
    broadcastSse('state', buildStatePayload());
    sendJson(res, 200, { ok: true, ...getScrcpyStatusSnapshot() }, withCors);
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/scrcpy/stop') {
    const result = await stopScrcpy();
    sendJson(res, 200, result, withCors);
    return true;
  }

  return false;
}

// ============================================================
// Helper: Range File Streaming (206 Partial Content)
// ============================================================
function streamLocalFile(req, res, filePath, { download = false, cacheControl = '' } = {}) {
  let stat = null;
  try {
    stat = fs.statSync(filePath);
    if (!stat.isFile()) {
      res.writeHead(404);
      res.end('Not a file');
      return;
    }
  } catch {
    res.writeHead(404);
    res.end('File not found');
    return;
  }

  const total = stat.size;
  const mime = getMimeType(filePath);
  const fileName = path.basename(filePath);
  const baseHeaders = {
    'Content-Type': mime,
    'Accept-Ranges': 'bytes',
  };
  if (cacheControl) baseHeaders['Cache-Control'] = cacheControl;
  if (download) {
    baseHeaders['Content-Disposition'] = `attachment; filename*=UTF-8''${encodeURIComponent(fileName)}`;
  }

  const rangeHeader = req.headers.range;
  if (rangeHeader && typeof rangeHeader === 'string' && rangeHeader.startsWith('bytes=')) {
    const parts = rangeHeader.replace(/^bytes=/, '').split('-');
    let start = parts[0] ? parseInt(parts[0], 10) : 0;
    let end = parts[1] ? parseInt(parts[1], 10) : total - 1;
    if (Number.isNaN(start)) {
      const suffix = parseInt(parts[1], 10);
      start = Math.max(0, total - suffix);
      end = total - 1;
    }
    if (Number.isNaN(end) || end >= total) end = total - 1;
    if (start < 0 || start > end || start >= total) {
      res.writeHead(416, { 'Content-Range': `bytes */${total}` });
      res.end();
      return;
    }
    const chunkSize = end - start + 1;
    res.writeHead(206, {
      ...baseHeaders,
      'Content-Range': `bytes ${start}-${end}/${total}`,
      'Content-Length': chunkSize,
    });
    if (req.method === 'HEAD') {
      res.end();
      return;
    }
    const rs = fs.createReadStream(filePath, { start, end });
    rs.on('error', () => { try { res.destroy(); } catch {} });
    rs.pipe(res);
    return;
  }

  res.writeHead(200, {
    ...baseHeaders,
    'Content-Length': total,
  });
  if (req.method === 'HEAD') {
    res.end();
    return;
  }
  const rs = fs.createReadStream(filePath);
  rs.on('error', () => { try { res.destroy(); } catch {} });
  rs.pipe(res);
}

// ============================================================
// Helper: Pure-Node Zero-Dependency Streaming ZIP (STORE + CRC32)
// ============================================================
function toDosDateTime(date) {
  const d = date instanceof Date ? date : new Date();
  const year = Math.max(1980, d.getFullYear());
  const dosTime = ((d.getHours() & 0x1f) << 11) | ((d.getMinutes() & 0x3f) << 5) | ((d.getSeconds() >> 1) & 0x1f);
  const dosDate = (((year - 1980) & 0x7f) << 9) | (((d.getMonth() + 1) & 0x0f) << 5) | (d.getDate() & 0x1f);
  return { dosTime, dosDate };
}

function collectZipFiles(rawPaths) {
  const entries = [];
  const usedNames = new Set();

  const uniqueZipName = (rel) => {
    const clean = rel.replace(/\\/g, '/').replace(/^\/+/, '');
    if (!usedNames.has(clean)) {
      usedNames.add(clean);
      return clean;
    }
    const ext = path.posix.extname(clean);
    const stem = clean.slice(0, clean.length - ext.length);
    let idx = 1;
    let candidate = `${stem} (${idx})${ext}`;
    while (usedNames.has(candidate)) {
      idx += 1;
      candidate = `${stem} (${idx})${ext}`;
    }
    usedNames.add(candidate);
    return candidate;
  };

  const walkDir = (dirPath, prefix) => {
    let items = [];
    try {
      items = fs.readdirSync(dirPath, { withFileTypes: true });
    } catch {
      return;
    }
    for (const dirent of items) {
      if (dirent.isSymbolicLink()) continue;
      const full = path.join(dirPath, dirent.name);
      const rel = prefix ? `${prefix}/${dirent.name}` : dirent.name;
      if (dirent.isDirectory()) {
        walkDir(full, rel);
      } else if (dirent.isFile()) {
        try {
          const st = fs.statSync(full);
          entries.push({ fullPath: full, zipName: uniqueZipName(rel), mtime: st.mtime });
        } catch {}
      }
    }
  };

  for (const raw of rawPaths) {
    if (typeof raw !== 'string' || !raw.trim()) continue;
    const p = path.resolve(raw.trim());
    let st = null;
    try {
      st = fs.statSync(p);
    } catch {
      continue;
    }
    if (st.isFile()) {
      entries.push({ fullPath: p, zipName: uniqueZipName(path.basename(p)), mtime: st.mtime });
    } else if (st.isDirectory()) {
      walkDir(p, path.basename(p) || 'folder');
    }
  }
  return entries;
}

async function writeChunkSafe(res, buf) {
  if (res.destroyed || res.writableEnded) throw new Error('Client disconnected');
  if (!res.write(buf)) {
    await new Promise((resolve, reject) => {
      const onDrain = () => { cleanup(); resolve(); };
      const onClose = () => { cleanup(); reject(new Error('Client disconnected')); };
      const cleanup = () => {
        res.off('drain', onDrain);
        res.off('close', onClose);
        res.off('error', onClose);
      };
      res.on('drain', onDrain);
      res.on('close', onClose);
      res.on('error', onClose);
    });
  }
}

async function streamZipResponse(res, rawPaths, zipFilename = 'litedrop-files.zip') {
  const files = collectZipFiles(rawPaths);
  if (files.length === 0) {
    sendJson(res, 404, { ok: false, error: '没有可打包的有效文件' }, true);
    return;
  }

  setCorsHeaders(res);
  res.writeHead(200, {
    'Content-Type': 'application/zip',
    'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(zipFilename)}`,
    'Cache-Control': 'no-store',
  });

  const centralRecords = [];
  let offset = 0;

  for (const item of files) {
    const nameBuf = Buffer.from(item.zipName, 'utf8');
    const { dosTime, dosDate } = toDosDateTime(item.mtime);
    const localHeaderOffset = offset;

    // Local file header (30 bytes + name) with Data Descriptor flag (0x0808 = bit 3 + UTF-8 bit 11)
    const lfh = Buffer.alloc(30);
    lfh.writeUInt32LE(0x04034b50, 0);
    lfh.writeUInt16LE(20, 4);
    lfh.writeUInt16LE(0x0808, 6);
    lfh.writeUInt16LE(0, 8); // STORE
    lfh.writeUInt16LE(dosTime, 10);
    lfh.writeUInt16LE(dosDate, 12);
    lfh.writeUInt32LE(0, 14); // crc32 in descriptor
    lfh.writeUInt32LE(0, 18); // comp size in descriptor
    lfh.writeUInt32LE(0, 22); // uncomp size in descriptor
    lfh.writeUInt16LE(nameBuf.length, 26);
    lfh.writeUInt16LE(0, 28);

    await writeChunkSafe(res, lfh);
    await writeChunkSafe(res, nameBuf);
    offset += 30 + nameBuf.length;

    let crc = 0;
    let fileSize = 0;
    const rs = fs.createReadStream(item.fullPath, { highWaterMark: 256 * 1024 });
    for await (const chunk of rs) {
      crc = crc32Update(crc, chunk);
      fileSize += chunk.length;
      await writeChunkSafe(res, chunk);
      offset += chunk.length;
    }

    // Data descriptor (16 bytes)
    const dd = Buffer.alloc(16);
    dd.writeUInt32LE(0x08074b50, 0);
    dd.writeUInt32LE(crc >>> 0, 4);
    dd.writeUInt32LE(fileSize >>> 0, 8);
    dd.writeUInt32LE(fileSize >>> 0, 12);
    await writeChunkSafe(res, dd);
    offset += 16;

    centralRecords.push({
      nameBuf,
      dosTime,
      dosDate,
      crc: crc >>> 0,
      size: fileSize >>> 0,
      localHeaderOffset: localHeaderOffset >>> 0,
    });
  }

  const cdStartOffset = offset >>> 0;
  let cdSize = 0;
  for (const rec of centralRecords) {
    const cdh = Buffer.alloc(46);
    cdh.writeUInt32LE(0x02014b50, 0);
    cdh.writeUInt16LE(20, 4); // version made by
    cdh.writeUInt16LE(20, 6); // version needed
    cdh.writeUInt16LE(0x0808, 8); // flags
    cdh.writeUInt16LE(0, 10); // STORE
    cdh.writeUInt16LE(rec.dosTime, 12);
    cdh.writeUInt16LE(rec.dosDate, 14);
    cdh.writeUInt32LE(rec.crc, 16);
    cdh.writeUInt32LE(rec.size, 20);
    cdh.writeUInt32LE(rec.size, 24);
    cdh.writeUInt16LE(rec.nameBuf.length, 28);
    cdh.writeUInt16LE(0, 30);
    cdh.writeUInt16LE(0, 32);
    cdh.writeUInt16LE(0, 34);
    cdh.writeUInt16LE(0, 36);
    cdh.writeUInt32LE(0, 38);
    cdh.writeUInt32LE(rec.localHeaderOffset, 42);

    await writeChunkSafe(res, cdh);
    await writeChunkSafe(res, rec.nameBuf);
    cdSize += 46 + rec.nameBuf.length;
  }

  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(centralRecords.length & 0xffff, 8);
  eocd.writeUInt16LE(centralRecords.length & 0xffff, 10);
  eocd.writeUInt32LE(cdSize >>> 0, 12);
  eocd.writeUInt32LE(cdStartOffset >>> 0, 16);
  eocd.writeUInt16LE(0, 20);
  await writeChunkSafe(res, eocd);
  res.end();
}

// ============================================================
// Helper: PC Full-Disk File Manager
// ============================================================
function getPcFsRoots() {
  const home = os.homedir();
  const shortcutDefs = [
    { name: '桌面', path: path.join(home, 'Desktop'), kind: 'shortcut', icon: 'desktop' },
    { name: '下载', path: DOWNLOADS_DIR, kind: 'shortcut', icon: 'downloads' },
    { name: '图片', path: PICTURES_DIR, kind: 'shortcut', icon: 'pictures' },
    { name: '文档', path: path.join(home, 'Documents'), kind: 'shortcut', icon: 'documents' },
  ];
  const shortcuts = shortcutDefs.filter((s) => {
    try { return fs.existsSync(s.path); } catch { return false; }
  });

  const drives = [];
  for (let code = 65; code <= 90; code++) {
    const letter = String.fromCharCode(code);
    const root = `${letter}:\\`;
    try {
      if (fs.existsSync(root)) {
        drives.push({ name: `${letter} 盘`, letter, path: root, kind: 'drive' });
      }
    } catch {}
  }

  return { ok: true, shortcuts, drives };
}

function normalizeWinPath(rawPath) {
  let p = String(rawPath || '').trim();
  if (!p) return os.homedir();
  if (/^[a-zA-Z]:$/.test(p)) p += '\\';
  return path.resolve(p);
}

function getParentWinPath(resolvedPath) {
  const parsed = path.parse(resolvedPath);
  if (resolvedPath === parsed.root) return '';
  return path.dirname(resolvedPath);
}

function listPcDirectory(targetPath, query = '') {
  const dirPath = normalizeWinPath(targetPath);
  const q = String(query || '').trim().toLowerCase();
  const items = [];

  if (!q) {
    let dirents = [];
    try {
      dirents = fs.readdirSync(dirPath, { withFileTypes: true });
    } catch (err) {
      return { ok: false, error: `无法访问目录：${err.message}`, path: dirPath, parent: getParentWinPath(dirPath), items: [] };
    }

    for (const d of dirents) {
      const full = path.join(dirPath, d.name);
      let st = null;
      try {
        st = fs.statSync(full);
      } catch {
        continue;
      }
      const isDir = st.isDirectory();
      items.push({
        name: d.name,
        path: full,
        isDir,
        size: isDir ? 0 : st.size,
        mtimeMs: Math.round(st.mtimeMs),
        kind: isDir ? 'folder' : getFileKind(d.name),
        ext: isDir ? '' : path.extname(d.name).toLowerCase(),
      });
    }

    items.sort((a, b) => {
      if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
      return a.name.localeCompare(b.name, 'zh-Hans-CN', { numeric: true, sensitivity: 'base' });
    });

    return { ok: true, path: dirPath, parent: getParentWinPath(dirPath), items };
  }

  // Bounded recursive search
  const SKIP_DIRS = new Set(['$recycle.bin', 'system volume information', 'node_modules', '.git']);
  const MAX_RESULTS = 200;
  const MAX_DEPTH = 4;

  const walk = (curr, depth) => {
    if (items.length >= MAX_RESULTS || depth > MAX_DEPTH) return;
    let dirents = [];
    try {
      dirents = fs.readdirSync(curr, { withFileTypes: true });
    } catch {
      return;
    }
    for (const d of dirents) {
      if (items.length >= MAX_RESULTS) return;
      const lower = d.name.toLowerCase();
      const full = path.join(curr, d.name);
      let isDir = false;
      try {
        isDir = d.isDirectory();
      } catch {
        continue;
      }
      if (lower.includes(q)) {
        try {
          const st = fs.statSync(full);
          items.push({
            name: d.name,
            path: full,
            relPath: path.relative(dirPath, full),
            isDir: st.isDirectory(),
            size: st.isDirectory() ? 0 : st.size,
            mtimeMs: Math.round(st.mtimeMs),
            kind: st.isDirectory() ? 'folder' : getFileKind(d.name),
            ext: st.isDirectory() ? '' : path.extname(d.name).toLowerCase(),
          });
        } catch {}
      }
      if (isDir && depth < MAX_DEPTH && !SKIP_DIRS.has(lower)) {
        walk(full, depth + 1);
      }
    }
  };

  walk(dirPath, 0);
  return { ok: true, path: dirPath, parent: getParentWinPath(dirPath), query, items };
}

// ============================================================
// Helper: Resumable Chunked Upload (Receiving on :53318)
// ============================================================
function getChunkSessionDir(uploadId) {
  return path.join(CHUNKS_ROOT_DIR, sanitizeUploadId(uploadId));
}

function handleIncomingUploadInit(body) {
  const uploadId = sanitizeUploadId(body.uploadId || crypto.randomUUID().replace(/-/g, ''));
  const name = sanitizeFilename(body.name || 'file.bin');
  const size = Math.max(0, Number(body.size) || 0);
  const relPath = sanitizeRelPath(body.relPath || '');
  const targetDir = typeof body.targetDir === 'string' ? body.targetDir.trim() : '';
  const chunkSize = Math.max(256 * 1024, Math.min(32 * 1024 * 1024, Number(body.chunkSize) || 4 * 1024 * 1024));

  const sessionDir = getChunkSessionDir(uploadId);
  fs.mkdirSync(sessionDir, { recursive: true });

  // Detect already-uploaded chunks for resume
  const receivedChunks = [];
  let receivedBytes = 0;
  try {
    for (const f of fs.readdirSync(sessionDir)) {
      const m = f.match(/^chunk_(\d+)$/);
      if (m) {
        const idx = Number(m[1]);
        const st = fs.statSync(path.join(sessionDir, f));
        receivedChunks.push(idx);
        receivedBytes += st.size;
      }
    }
  } catch {}
  receivedChunks.sort((a, b) => a - b);

  const meta = {
    uploadId,
    name,
    size,
    relPath,
    targetDir,
    chunkSize,
    sessionDir,
    receivedBytes,
    startedAt: Date.now(),
    updatedAt: Date.now(),
  };
  incomingUploads.set(uploadId, meta);
  try {
    writeJsonAtomic(path.join(sessionDir, 'meta.json'), meta);
  } catch {}

  updateTransferState({
    active: true,
    dir: 'in',
    filename: name,
    totalBytes: size,
    transferredBytes: receivedBytes,
    percent: size > 0 ? Math.min(99, Math.round((receivedBytes / size) * 100)) : 0,
    speedBps: 0,
    startedAt: Date.now(),
  }, true);

  return { ok: true, uploadId, chunkSize, receivedChunks, receivedBytes };
}

function getIncomingSession(uploadId) {
  const cleanId = sanitizeUploadId(uploadId);
  if (incomingUploads.has(cleanId)) return incomingUploads.get(cleanId);
  const metaPath = path.join(getChunkSessionDir(cleanId), 'meta.json');
  try {
    if (fs.existsSync(metaPath)) {
      const meta = JSON.parse(fs.readFileSync(metaPath, 'utf8'));
      incomingUploads.set(cleanId, meta);
      return meta;
    }
  } catch {}
  return null;
}

async function handleIncomingUploadChunk(req, reqUrl) {
  const uploadId = sanitizeUploadId(reqUrl.searchParams.get('uploadId') || '');
  const indexRaw = reqUrl.searchParams.get('index');
  const offsetRaw = reqUrl.searchParams.get('offset');
  const session = getIncomingSession(uploadId);
  if (!session) {
    return { status: 404, body: { ok: false, error: '上传会话不存在或已过期' } };
  }
  const index = indexRaw !== null ? parseInt(indexRaw, 10) : Math.floor((parseInt(offsetRaw || '0', 10) || 0) / (session.chunkSize || 4 * 1024 * 1024));
  if (Number.isNaN(index) || index < 0) {
    return { status: 400, body: { ok: false, error: '无效的分片索引' } };
  }

  fs.mkdirSync(session.sessionDir, { recursive: true });
  const chunkFile = path.join(session.sessionDir, `chunk_${index}`);
  const tmpFile = `${chunkFile}.tmp`;
  let prevChunkSize = 0;
  try {
    if (fs.existsSync(chunkFile)) prevChunkSize = fs.statSync(chunkFile).size;
  } catch {}

  let chunkBytes = 0;
  await new Promise((resolve, reject) => {
    const ws = fs.createWriteStream(tmpFile);
    req.on('data', (c) => {
      chunkBytes += c.length;
      const estTotal = Math.max(0, session.receivedBytes - prevChunkSize + chunkBytes);
      const elapsedSec = Math.max(0.05, (Date.now() - session.startedAt) / 1000);
      updateTransferState({
        active: true,
        dir: 'in',
        filename: session.name,
        totalBytes: session.size,
        transferredBytes: estTotal,
        percent: session.size > 0 ? Math.min(99, Math.round((estTotal / session.size) * 100)) : 0,
        speedBps: Math.round(estTotal / elapsedSec),
      });
    });
    req.on('aborted', () => { ws.destroy(); reject(new Error('分片上传中断')); });
    req.on('error', reject);
    ws.on('error', reject);
    ws.on('finish', resolve);
    req.pipe(ws);
  }).catch((err) => {
    try { if (fs.existsSync(tmpFile)) fs.unlinkSync(tmpFile); } catch {}
    throw err;
  });

  fs.renameSync(tmpFile, chunkFile);
  session.receivedBytes = Math.max(0, session.receivedBytes - prevChunkSize + chunkBytes);
  session.updatedAt = Date.now();

  return {
    status: 200,
    body: {
      ok: true,
      uploadId: session.uploadId,
      index,
      chunkBytes,
      receivedBytes: session.receivedBytes,
    },
  };
}

async function handleIncomingUploadComplete(body, remoteIp) {
  const uploadId = sanitizeUploadId(body.uploadId || '');
  const session = getIncomingSession(uploadId);
  if (!session) {
    return { status: 404, body: { ok: false, error: '上传会话不存在' } };
  }

  let chunkFiles = [];
  try {
    chunkFiles = fs.readdirSync(session.sessionDir)
      .map((f) => {
        const m = f.match(/^chunk_(\d+)$/);
        return m ? { idx: Number(m[1]), file: path.join(session.sessionDir, f) } : null;
      })
      .filter(Boolean)
      .sort((a, b) => a.idx - b.idx);
  } catch (err) {
    return { status: 500, body: { ok: false, error: `读取分片失败：${err.message}` } };
  }

  const media = isMediaFile(session.name);
  let baseDir = path.resolve(media ? PICTURES_DIR : DOWNLOADS_DIR);
  const allowedRoots = [DOWNLOADS_DIR, PICTURES_DIR, path.join(os.homedir(), 'Desktop'), path.join(os.homedir(), 'Videos')]
    .filter(Boolean)
    .map((d) => path.resolve(d));
  const isSubPath = (child, parent) => {
    const rel = path.relative(parent, child);
    return rel === '' || (!rel.startsWith('..') && !path.isAbsolute(rel));
  };
  if (session.targetDir && fs.existsSync(session.targetDir)) {
    try {
      const resolvedTarget = path.resolve(session.targetDir);
      if (fs.statSync(resolvedTarget).isDirectory() && allowedRoots.some((r) => isSubPath(resolvedTarget, r))) {
        baseDir = resolvedTarget;
      }
    } catch {}
  }

  let destDir = baseDir;
  let finalFileName = session.name;
  if (session.relPath) {
    const cleanedRel = String(session.relPath).replace(/^[a-zA-Z]:/, '').replace(/^[\\/]+/, '');
    const safeSegments = cleanedRel.split(/[\\/]+/).filter((seg) => seg && seg !== '.' && seg !== '..');
    if (safeSegments.length > 1) {
      const candidateDir = path.resolve(baseDir, ...safeSegments.slice(0, -1));
      if (isSubPath(candidateDir, baseDir)) destDir = candidateDir;
    }
    if (safeSegments.length > 0) {
      const relBase = sanitizeFilename(safeSegments[safeSegments.length - 1]);
      if (relBase) finalFileName = relBase;
    }
  }

  const localPath = getUniqueLocalPath(destDir, finalFileName);
  let totalWritten = 0;

  try {
    await new Promise((resolve, reject) => {
      const ws = fs.createWriteStream(localPath);
      ws.on('error', reject);
      ws.on('finish', resolve);
      (async () => {
        try {
          for (const item of chunkFiles) {
            const rs = fs.createReadStream(item.file);
            for await (const buf of rs) {
              totalWritten += buf.length;
              if (!ws.write(buf)) {
                await new Promise((r) => ws.once('drain', r));
              }
            }
          }
          ws.end();
        } catch (err) {
          ws.destroy(err);
          reject(err);
        }
      })();
    });
  } catch (err) {
    try { if (fs.existsSync(localPath)) fs.unlinkSync(localPath); } catch {}
    clearTransferState();
    return { status: 500, body: { ok: false, error: `合并文件失败：${err.message}` } };
  } finally {
    incomingUploads.delete(uploadId);
    try { fs.rmSync(session.sessionDir, { recursive: true, force: true }); } catch {}
  }

  if (remoteIp && remoteIp !== '127.0.0.1') {
    setPhoneSeen({ ip: remoteIp, name: activePhone?.name || '我的手机', port: DROP_PORT });
  }

  const finalName = path.basename(localPath);
  const kind = getFileKind(finalName);
  const locationLabel = session.relPath
    ? `${media ? '图片 / phone' : '电脑下载目录'} / ${path.dirname(session.relPath).replace(/\\/g, '/')}`
    : (media ? '图片 / phone' : '电脑下载目录');

  clearTransferState();
  addHistory({
    dir: 'in',
    kind,
    name: finalName,
    size: totalWritten,
    localPath,
    locationLabel,
  });

  return {
    status: 200,
    body: {
      ok: true,
      name: finalName,
      size: totalWritten,
      localPath,
      relPath: session.relPath || '',
      locationLabel,
    },
  };
}

// ============================================================
// Helper: Win32 Bridge & Remote Desktop Proxy (127.0.0.1:19877)
// ============================================================
function requestTrayBridge(reqPath, { method = 'GET', bodyBuf = null, timeoutMs = 5000 } = {}) {
  return new Promise((resolve, reject) => {
    const headers = {};
    if (bodyBuf) {
      headers['Content-Type'] = 'application/json; charset=utf-8';
      headers['Content-Length'] = bodyBuf.length;
    }
    const outReq = http.request(
      {
        host: TRAY_BRIDGE_HOST,
        port: TRAY_BRIDGE_PORT,
        path: reqPath,
        method,
        headers,
        agent: trayKeepAliveAgent,
        timeout: timeoutMs,
      },
      (outRes) => {
        const chunks = [];
        outRes.on('data', (c) => chunks.push(c));
        outRes.on('end', () => {
          resolve({
            status: outRes.statusCode || 500,
            contentType: outRes.headers['content-type'] || 'application/octet-stream',
            body: Buffer.concat(chunks),
          });
        });
      },
    );
    outReq.on('timeout', () => {
      outReq.destroy();
      reject(new Error('桌面服务响应超时'));
    });
    outReq.on('error', (err) => reject(err));
    if (bodyBuf) outReq.write(bodyBuf);
    outReq.end();
  });
}

// ============================================================
// Helper: Remote Desktop Low-Latency fMP4 Video + WASAPI Audio Engine (v2.3)
// ============================================================
const REMOTE_STREAM_PRESETS = {
  hd: { name: 'hd', fps: 60, maxWidth: 1920, bitrate: '5M', maxrate: '6M', bufsize: '2M' },
  smooth: { name: 'smooth', fps: 30, maxWidth: 1440, bitrate: '2.2M', maxrate: '2.8M', bufsize: '1M' },
  eco: { name: 'eco', fps: 20, maxWidth: 960, bitrate: '900k', maxrate: '1200k', bufsize: '500k' },
};

let remoteCapsCache = null;
let remoteCapsCheckedAt = 0;
let remoteCapsPromise = null;
let activeStreamSession = null;

function findExecutableInPath(exeNames) {
  const pathEnv = process.env.PATH || '';
  for (const entry of pathEnv.split(path.delimiter)) {
    const trimmed = entry.trim().replace(/^"|"$/g, '');
    if (!trimmed) continue;
    for (const exeName of exeNames) {
      const candidate = path.join(trimmed, exeName);
      try {
        if (fs.existsSync(candidate)) return candidate;
      } catch {}
    }
  }
  return '';
}

function findFfmpegPath() {
  if (fs.existsSync(FFMPEG_LOCAL_EXE)) return FFMPEG_LOCAL_EXE;
  const sibling = path.join(__dirname, 'ffmpeg.exe');
  if (fs.existsSync(sibling)) return sibling;
  return findExecutableInPath(['ffmpeg.exe', 'ffmpeg']);
}

function findAudioLoopbackPath() {
  if (fs.existsSync(AUDIO_LOOPBACK_EXE)) return AUDIO_LOOPBACK_EXE;
  const inBin = path.join(__dirname, 'bin', 'AudioLoopbackHelper.exe');
  if (fs.existsSync(inBin)) return inBin;
  return '';
}

async function probeRemoteCapabilities(force = false) {
  const now = Date.now();
  if (!force && remoteCapsCache) {
    // Re-probe if tools were missing earlier and >30s elapsed
    if (remoteCapsCache.ffmpeg || now - remoteCapsCheckedAt < 30_000) {
      return remoteCapsCache;
    }
  }
  if (remoteCapsPromise) return remoteCapsPromise;

  remoteCapsPromise = (async () => {
    try {
      const ffmpegPath = findFfmpegPath();
      const audioPath = findAudioLoopbackPath();
      let hasNvenc = false;
      let hasLibx264 = false;
      let hasDdagrab = false;
      let hasAac = false;
      let audioOk = false;

      if (ffmpegPath) {
        const [encRes, fltRes] = await Promise.all([
          execCmd(ffmpegPath, ['-hide_banner', '-encoders'], 5_000),
          execCmd(ffmpegPath, ['-hide_banner', '-filters'], 5_000),
        ]);
        const encText = `${encRes.stdout}\n${encRes.stderr}`;
        const fltText = `${fltRes.stdout}\n${fltRes.stderr}`;
        const listedNvenc = /\bh264_nvenc\b/.test(encText);
        hasLibx264 = /\blibx264\b/.test(encText);
        hasAac = /\baac\b/.test(encText);
        hasDdagrab = /\bddagrab\b/.test(fltText);

        if (listedNvenc) {
          // Verify GPU hardware encoder actually initializes (avoids false positives on non-NVIDIA PCs)
          const testRes = await execCmd(
            ffmpegPath,
            [
              '-hide_banner', '-loglevel', 'error',
              '-f', 'lavfi', '-i', 'color=c=black:s=256x256:r=30:d=0.1',
              '-frames:v', '1',
              '-c:v', 'h264_nvenc', '-preset', 'p1', '-tune', 'ull',
              '-f', 'null', '-',
            ],
            4_500,
          );
          hasNvenc = testRes.code === 0;
        }
      }

      if (audioPath) {
        const probeRes = await execCmd(audioPath, ['--probe'], 4_000);
        if (probeRes.code === 0) {
          try {
            const parsed = JSON.parse(probeRes.stdout.trim());
            audioOk = parsed?.ok !== false && parsed?.deviceReady !== false;
          } catch {
            audioOk = true;
          }
        }
      }

      const codecs = [];
      if (hasNvenc) codecs.push('h264_nvenc');
      if (hasLibx264) codecs.push('libx264');
      if (audioOk && hasAac) codecs.push('aac');

      remoteCapsCache = {
        ok: true,
        ffmpeg: Boolean(ffmpegPath),
        nvenc: hasNvenc,
        ddagrab: hasDdagrab,
        libx264: hasLibx264,
        audioLoopback: Boolean(audioOk && hasAac),
        codecs,
      };
      remoteCapsCheckedAt = Date.now();
      return remoteCapsCache;
    } finally {
      remoteCapsPromise = null;
    }
  })();

  return remoteCapsPromise;
}

function forceKillProcessTree(proc) {
  if (!proc) return;
  const pid = proc.pid;
  try {
    if (proc.stdin && !proc.stdin.destroyed) proc.stdin.end();
  } catch {}
  try { proc.kill('SIGTERM'); } catch {}
  if (pid) {
    setTimeout(() => {
      try {
        process.kill(pid, 0); // throws if already exited
        const killer = spawn('taskkill', ['/PID', String(pid), '/T', '/F'], {
          stdio: 'ignore',
          windowsHide: true,
        });
        killer.unref();
      } catch {}
    }, 280).unref();
  }
}

function destroyStreamSession(session) {
  if (!session || session.destroyed) return;
  session.destroyed = true;
  if (session.idleTimer) {
    clearTimeout(session.idleTimer);
    session.idleTimer = null;
  }
  if (activeStreamSession === session) {
    activeStreamSession = null;
  }
  try {
    if (session.audioProc && session.audioProc.stdout) {
      session.audioProc.stdout.unpipe();
    }
  } catch {}
  if (session.audioProc) {
    forceKillProcessTree(session.audioProc);
    session.audioProc = null;
  }
  if (session.ffmpegProc) {
    try {
      if (!session.hasAudio && session.ffmpegProc.stdin && !session.ffmpegProc.stdin.destroyed) {
        session.ffmpegProc.stdin.write('q');
      }
    } catch {}
    forceKillProcessTree(session.ffmpegProc);
    session.ffmpegProc = null;
  }
  if (session.res && !session.res.writableEnded && !session.res.destroyed) {
    try { session.res.end(); } catch {}
  }
}

let activeStreamGen = 0;
let activeMjpegGen = 0;

function preemptActiveStreamSession() {
  if (activeStreamSession) {
    destroyStreamSession(activeStreamSession);
  }
}

async function fetchDisplayGeometry(displayIndex) {
  try {
    const res = await requestTrayBridge('/displays', { timeoutMs: 2_000 });
    if (res.status === 200) {
      const parsed = JSON.parse(res.body.toString('utf8'));
      const list = Array.isArray(parsed?.displays) ? parsed.displays : [];
      if (list.length > 0) {
        const hit = list.find((d) => Number(d.index) === displayIndex) || list[displayIndex] || list[0];
        if (hit && Number(hit.width) > 0 && Number(hit.height) > 0) {
          return {
            index: Number(hit.index) || 0,
            x: Number(hit.x) || 0,
            y: Number(hit.y) || 0,
            width: Math.max(2, Math.floor(Number(hit.width) / 2) * 2),
            height: Math.max(2, Math.floor(Number(hit.height) / 2) * 2),
          };
        }
      }
    }
  } catch {}
  return null;
}

function buildFfmpegStreamArgs({ mode, preset, displayIndex, displayGeom, withAudio }) {
  const fps = preset.fps;
  const maxW = preset.maxWidth;
  const gop = preset.name === 'hd' ? 30 : Math.max(15, fps);
  const scaleExpr = `scale='trunc(min(${maxW},iw)/2)*2':-2:flags=fast_bilinear`;

  const args = [
    '-hide_banner',
    '-loglevel', 'warning',
  ];

  if (mode === 'nvenc_dda') {
    const ddaChain = `ddagrab=output_idx=${displayIndex}:framerate=${fps}:draw_mouse=1,hwdownload,format=bgra,${scaleExpr},format=nv12`;
    if (withAudio) {
      // Input 0: WASAPI loopback raw PCM on stdin (pipe:0), no -thread_queue_size per hardware verification
      args.push(
        '-f', 's16le',
        '-ar', '48000',
        '-ac', '2',
        '-i', 'pipe:0',
        '-filter_complex', `${ddaChain}[v]`,
        '-map', '[v]',
        '-map', '0:a',
      );
    } else {
      args.push(
        '-filter_complex', ddaChain,
      );
    }

    args.push(
      '-c:v', 'h264_nvenc',
      '-preset', 'p1',
      '-tune', 'ull',
      '-rc', 'cbr',
      '-b:v', preset.bitrate,
      '-maxrate', preset.maxrate,
      '-bufsize', preset.bufsize,
      '-g', String(gop),
      '-bf', '0',
      '-profile:v', 'main',
      '-level:v', '5.0',
    );
  } else {
    // Fallback: gdigrab + libx264
    args.push(
      '-f', 'gdigrab',
      '-framerate', String(fps),
      '-draw_mouse', '1',
    );
    if (displayGeom) {
      args.push(
        '-offset_x', String(displayGeom.x),
        '-offset_y', String(displayGeom.y),
        '-video_size', `${displayGeom.width}x${displayGeom.height}`,
      );
    }
    args.push('-i', 'desktop');

    if (withAudio) {
      args.push(
        '-f', 's16le',
        '-ar', '48000',
        '-ac', '2',
        '-i', 'pipe:0',
        '-map', '0:v',
        '-map', '1:a',
      );
    }

    args.push(
      '-vf', `${scaleExpr},format=yuv420p`,
      '-c:v', 'libx264',
      '-preset', 'ultrafast',
      '-tune', 'zerolatency',
      '-b:v', preset.bitrate,
      '-maxrate', preset.maxrate,
      '-bufsize', preset.bufsize,
      '-g', String(gop),
      '-bf', '0',
      '-profile:v', 'main',
      '-level:v', '5.0',
    );
  }

  if (withAudio) {
    args.push(
      '-c:a', 'aac',
      '-b:a', '128k',
      '-ar', '48000',
      '-ac', '2',
    );
  }

  // Low-latency fragmented MP4 to stdout (50ms fragments, -flush_packets 1 as separate option)
  args.push(
    '-movflags', 'empty_moov+default_base_moof',
    '-frag_duration', '50000',
    '-flush_packets', '1',
    '-f', 'mp4',
    'pipe:1',
  );

  return args;
}

function startFfmpegPipeline({ ffmpegPath, audioPath, mode, preset, displayIndex, displayGeom, withAudio, startupTimeoutMs = 4_000, isCancelled = null }) {
  return new Promise((resolve, reject) => {
    const args = buildFfmpegStreamArgs({ mode, preset, displayIndex, displayGeom, withAudio });
    const ffmpegProc = spawn(ffmpegPath, args, {
      stdio: ['pipe', 'pipe', 'pipe'],
      windowsHide: true,
    });

    let audioProc = null;
    if (withAudio && audioPath) {
      audioProc = spawn(audioPath, [], {
        stdio: ['ignore', 'pipe', 'ignore'],
        windowsHide: true,
      });
      audioProc.on('error', () => {});
      if (ffmpegProc.stdin) {
        ffmpegProc.stdin.on('error', () => {});
        audioProc.stdout.pipe(ffmpegProc.stdin);
      }
    }

    let settled = false;
    let stderrTail = '';
    const cleanupTimers = () => {
      clearTimeout(timer);
      if (cancelPoll) clearInterval(cancelPoll);
    };
    const cancelPoll = typeof isCancelled === 'function'
      ? setInterval(() => {
          if (settled) return;
          if (isCancelled()) {
            settled = true;
            cleanupTimers();
            forceKillProcessTree(audioProc);
            forceKillProcessTree(ffmpegProc);
            reject(new Error('编码器启动已取消'));
          }
        }, 120)
      : null;

    const timer = setTimeout(() => {
      if (settled) return;
      settled = true;
      cleanupTimers();
      forceKillProcessTree(audioProc);
      forceKillProcessTree(ffmpegProc);
      reject(new Error(`编码器启动超时 (${mode}): ${stderrTail.trim().slice(-200)}`));
    }, startupTimeoutMs);

    ffmpegProc.stderr.on('data', (c) => {
      stderrTail = (stderrTail + c.toString('utf8')).slice(-2048);
    });

    const onFirstChunk = (firstChunk) => {
      if (settled) return;
      if (!firstChunk || firstChunk.length === 0) return;
      settled = true;
      cleanupTimers();
      ffmpegProc.stdout.removeListener('data', onFirstChunk);
      resolve({ ffmpegProc, audioProc, firstChunk, mode });
    };

    ffmpegProc.stdout.on('data', onFirstChunk);

    ffmpegProc.on('error', (err) => {
      if (settled) return;
      settled = true;
      cleanupTimers();
      forceKillProcessTree(audioProc);
      reject(err);
    });

    ffmpegProc.on('exit', (code) => {
      if (settled) return;
      settled = true;
      cleanupTimers();
      forceKillProcessTree(audioProc);
      reject(new Error(`编码器退出 (${mode}, code=${code}): ${stderrTail.trim().slice(-240)}`));
    });
  });
}

async function handleRemoteStream(req, res, reqUrl, withCors) {
  const ffmpegPath = findFfmpegPath();
  if (!ffmpegPath) {
    sendJson(res, 503, {
      ok: false,
      error: '未检测到 ffmpeg.exe，请改用极速抓屏兜底流',
      fallback: '/api/remote/screen',
    }, withCors);
    return;
  }

  const caps = await probeRemoteCapabilities(false);
  const qualityRaw = String(reqUrl.searchParams.get('quality') || 'smooth').trim().toLowerCase();
  const preset = REMOTE_STREAM_PRESETS[qualityRaw] || REMOTE_STREAM_PRESETS.smooth;
  const displayIndex = Math.max(0, Math.min(8, parseInt(reqUrl.searchParams.get('display') || '0', 10) || 0));
  const wantAudio = reqUrl.searchParams.get('audio') === '1' || reqUrl.searchParams.get('audio') === 'true';
  const audioPath = wantAudio && caps.audioLoopback ? findAudioLoopbackPath() : '';
  const withAudio = Boolean(wantAudio && audioPath);

  // Preempt any previous stream immediately and bump generation lock so concurrent requests never leak orphan encoders
  const myGen = ++activeStreamGen;
  preemptActiveStreamSession();

  let clientClosed = false;
  const onEarlyClose = () => { clientClosed = true; };
  req.on('close', onEarlyClose);

  const displayGeom = await fetchDisplayGeometry(displayIndex);
  if (clientClosed || res.destroyed || myGen !== activeStreamGen) return;

  const modesToTry = [];
  if (caps.nvenc && caps.ddagrab) modesToTry.push('nvenc_dda');
  if (caps.libx264 || modesToTry.length === 0) modesToTry.push('x264_gdi');

  let pipeline = null;
  let lastErr = null;
  for (const mode of modesToTry) {
    if (clientClosed || res.destroyed || myGen !== activeStreamGen) break;
    try {
      pipeline = await startFfmpegPipeline({
        ffmpegPath,
        audioPath,
        mode,
        preset,
        displayIndex,
        displayGeom,
        withAudio,
        startupTimeoutMs: mode === 'nvenc_dda' ? 3_500 : 4_500,
        isCancelled: () => clientClosed || res.destroyed || myGen !== activeStreamGen,
      });
      if (clientClosed || res.destroyed || myGen !== activeStreamGen) {
        forceKillProcessTree(pipeline.audioProc);
        forceKillProcessTree(pipeline.ffmpegProc);
        pipeline = null;
      }
      break;
    } catch (err) {
      lastErr = err;
    }
  }

  req.removeListener('close', onEarlyClose);

  if (clientClosed || res.destroyed || myGen !== activeStreamGen) {
    if (pipeline) {
      forceKillProcessTree(pipeline.audioProc);
      forceKillProcessTree(pipeline.ffmpegProc);
    }
    return;
  }

  if (!pipeline) {
    sendJson(res, 503, {
      ok: false,
      error: `视频流启动失败：${lastErr?.message || '未知错误'}`,
      fallback: '/api/remote/screen',
    }, withCors);
    return;
  }

  const encoderName = pipeline.mode === 'nvenc_dda' ? 'h264_nvenc' : 'libx264';
  const videoCodec = pipeline.mode === 'nvenc_dda' ? 'avc1.4D4032' : 'avc1.42C032';
  const codecHeader = withAudio
    ? `video/mp4; codecs="${videoCodec}, mp4a.40.2"`
    : `video/mp4; codecs="${videoCodec}"`;

  const session = {
    id: crypto.randomUUID(),
    gen: myGen,
    ffmpegProc: pipeline.ffmpegProc,
    audioProc: pipeline.audioProc,
    hasAudio: withAudio,
    res,
    destroyed: false,
    idleTimer: null,
    backpressureSince: 0,
  };
  activeStreamSession = session;

  if (withCors) setCorsHeaders(res);
  res.writeHead(200, {
    'Content-Type': 'video/mp4',
    'Cache-Control': 'no-store, no-cache, must-revalidate',
    'X-LiteDrop-Codec': codecHeader,
    'X-LiteDrop-Encoder': encoderName,
    'X-LiteDrop-Fps': String(preset.fps),
    'X-LiteDrop-Audio': withAudio ? '1' : '0',
    Connection: 'keep-alive',
  });

  if (res.socket && typeof res.socket.setNoDelay === 'function') {
    res.socket.setNoDelay(true);
  }

  // Flush the initial ftyp+moov chunk immediately
  try {
    res.write(pipeline.firstChunk);
  } catch {
    destroyStreamSession(session);
    return;
  }

  const MAX_SOCKET_BACKLOG_BYTES = 2 * 1024 * 1024;
  const HIGH_BACKLOG_BYTES = 512 * 1024;
  const LOW_BACKLOG_BYTES = 256 * 1024;

  const onStdoutData = (chunk) => {
    if (session.destroyed) return;
    if (res.destroyed || res.writableEnded) return;
    const backlog = (typeof res.writableLength === 'number' ? res.writableLength : 0)
      + (res.socket && typeof res.socket.writableLength === 'number' ? res.socket.writableLength : 0);
    if (backlog >= MAX_SOCKET_BACKLOG_BYTES) {
      destroyStreamSession(session);
      return;
    }
    const now = Date.now();
    if (backlog >= HIGH_BACKLOG_BYTES) {
      if (!session.backpressureSince) {
        session.backpressureSince = now;
      } else if (now - session.backpressureSince >= 3_000) {
        destroyStreamSession(session);
        return;
      }
    } else if (backlog <= LOW_BACKLOG_BYTES) {
      session.backpressureSince = 0;
    }
    try {
      res.write(chunk);
    } catch {
      scheduleSessionSleep();
    }
  };

  function scheduleSessionSleep() {
    if (session.destroyed || session.idleTimer) return;
    // Drain output silently during grace window and tear down completely within ~2s (0% idle overhead)
    session.idleTimer = setTimeout(() => {
      destroyStreamSession(session);
    }, 1_800);
  }

  pipeline.ffmpegProc.stdout.on('data', onStdoutData);
  pipeline.ffmpegProc.on('exit', () => {
    if (!session.destroyed) destroyStreamSession(session);
  });
  pipeline.ffmpegProc.on('error', () => {
    if (!session.destroyed) destroyStreamSession(session);
  });
  if (pipeline.audioProc) {
    pipeline.audioProc.on('exit', () => {
      if (!session.destroyed) destroyStreamSession(session);
    });
  }

  req.on('close', scheduleSessionSleep);
  res.on('close', scheduleSessionSleep);
  res.on('error', scheduleSessionSleep);
}

async function handleRemoteRoutes(req, res, reqUrl, withCors) {
  const pathname = reqUrl.pathname;

  if (req.method === 'GET' && pathname === '/api/remote/capabilities') {
    const force = reqUrl.searchParams.get('refresh') === '1';
    const caps = await probeRemoteCapabilities(force);
    sendJson(res, 200, caps, withCors);
    return true;
  }

  if (req.method === 'GET' && pathname === '/api/remote/displays') {
    try {
      const result = await requestTrayBridge('/displays', { timeoutMs: 3000 });
      if (withCors) setCorsHeaders(res);
      res.writeHead(result.status, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': result.body.length,
        'Cache-Control': 'no-store',
      });
      res.end(result.body);
    } catch (err) {
      sendJson(res, 502, { ok: false, displays: [], error: `显示器列表服务未就绪：${err.message}` }, withCors);
    }
    return true;
  }

  if (req.method === 'GET' && pathname === '/api/remote/stream') {
    await handleRemoteStream(req, res, reqUrl, withCors);
    return true;
  }

  if (req.method === 'GET' && pathname === '/api/remote/screen') {
    const q = Math.max(15, Math.min(95, Number(reqUrl.searchParams.get('q')) || 60));
    const scale = Math.max(0.2, Math.min(1.0, Number(reqUrl.searchParams.get('scale')) || 0.6));
    const display = Math.max(0, Math.min(8, parseInt(reqUrl.searchParams.get('display') || '0', 10) || 0));
    const cursor = reqUrl.searchParams.get('cursor') === '0' ? '0' : '1';
    try {
      const result = await requestTrayBridge(`/screen?q=${q}&scale=${scale}&display=${display}&cursor=${cursor}`, { timeoutMs: 4000 });
      if (withCors) setCorsHeaders(res);
      res.writeHead(result.status, {
        'Content-Type': result.contentType || 'image/jpeg',
        'Content-Length': result.body.length,
        'Cache-Control': 'no-store',
      });
      res.end(result.body);
    } catch (err) {
      sendJson(res, 502, { ok: false, error: `远程画面服务未就绪：${err.message}` }, withCors);
    }
    return true;
  }

  if (req.method === 'GET' && pathname === '/api/remote/mjpeg') {
    const fps = Math.max(1, Math.min(30, Number(reqUrl.searchParams.get('fps')) || 18));
    const q = Math.max(15, Math.min(95, Number(reqUrl.searchParams.get('q')) || 55));
    const scale = Math.max(0.2, Math.min(1.0, Number(reqUrl.searchParams.get('scale')) || 0.6));
    const display = Math.max(0, Math.min(8, parseInt(reqUrl.searchParams.get('display') || '0', 10) || 0));
    const cursor = reqUrl.searchParams.get('cursor') === '0' ? '0' : '1';
    const intervalMs = Math.max(25, Math.round(1000 / fps));
    const myMjpegGen = ++activeMjpegGen;

    if (withCors) setCorsHeaders(res);
    res.writeHead(200, {
      'Content-Type': 'multipart/x-mixed-replace; boundary=frame',
      'Cache-Control': 'no-cache, no-store, must-revalidate',
      Connection: 'keep-alive',
    });

    let stopped = false;
    const stop = () => { stopped = true; };
    req.on('close', stop);
    res.on('close', stop);
    res.on('error', stop);

    (async () => {
      while (!stopped && !res.destroyed && !res.writableEnded && myMjpegGen === activeMjpegGen) {
        if (res.writableLength > 2 * 1024 * 1024) {
          stopped = true;
          break;
        }
        const t0 = Date.now();
        try {
          const result = await requestTrayBridge(`/screen?q=${q}&scale=${scale}&display=${display}&cursor=${cursor}`, { timeoutMs: 2500 });
          if (stopped || res.destroyed || res.writableEnded || myMjpegGen !== activeMjpegGen) break;
          if (result.status === 200 && result.body.length > 0) {
            const header = `--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${result.body.length}\r\n\r\n`;
            res.write(header);
            res.write(result.body);
            res.write('\r\n');
          }
        } catch {
          if (stopped || myMjpegGen !== activeMjpegGen) break;
          await new Promise((r) => setTimeout(r, 300));
          continue;
        }
        const elapsed = Date.now() - t0;
        const wait = Math.max(5, intervalMs - elapsed);
        await new Promise((r) => setTimeout(r, wait));
      }
      if (!res.writableEnded) {
        try { res.end(); } catch {}
      }
    })();
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/remote/input') {
    const rawBody = await readJsonBody(req).catch(() => ({}));
    const body = normalizeRemoteInputPayload(rawBody);
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    try {
      const result = await requestTrayBridge('/input', { method: 'POST', bodyBuf: payload, timeoutMs: 4000 });
      if (withCors) setCorsHeaders(res);
      res.writeHead(result.status, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': result.body.length,
      });
      res.end(result.body);
    } catch (err) {
      sendJson(res, 502, { ok: false, error: `远程控制服务未就绪：${err.message}` }, withCors);
    }
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/remote/control') {
    const body = await readJsonBody(req).catch(() => ({}));
    const payload = Buffer.from(JSON.stringify(body), 'utf8');
    try {
      const result = await requestTrayBridge('/control', { method: 'POST', bodyBuf: payload, timeoutMs: 4000 });
      if (withCors) setCorsHeaders(res);
      res.writeHead(result.status, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': result.body.length,
      });
      res.end(result.body);
    } catch (err) {
      sendJson(res, 502, { ok: false, error: `电脑遥控服务未就绪：${err.message}` }, withCors);
    }
    return true;
  }

  if (req.method === 'GET' && pathname === '/api/remote/status') {
    try {
      const result = await requestTrayBridge('/status', { timeoutMs: 3000 });
      if (withCors) setCorsHeaders(res);
      res.writeHead(result.status, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': result.body.length,
      });
      res.end(result.body);
    } catch (err) {
      sendJson(res, 502, { ok: false, error: `状态桥未就绪：${err.message}` }, withCors);
    }
    return true;
  }

  return false;
}

// ============================================================
// Helper: Phone Notification Mirror Config & Forwarding (v2.1)
// ============================================================
function loadNotifyConfig() {
  try {
    if (fs.existsSync(NOTIFY_CFG_FILE)) {
      const parsed = JSON.parse(fs.readFileSync(NOTIFY_CFG_FILE, 'utf8'));
      return {
        muted: Boolean(parsed?.muted),
        blacklist: Array.isArray(parsed?.blacklist) ? parsed.blacklist.filter((x) => typeof x === 'string' && x.trim()) : [],
        recentApps: Array.isArray(parsed?.recentApps)
          ? parsed.recentApps
              .filter((x) => x && typeof x.pkg === 'string' && x.pkg.trim())
              .slice(0, 30)
          : [],
      };
    }
  } catch {}
  return { muted: false, blacklist: [], recentApps: [] };
}

let notifyConfig = loadNotifyConfig();

function saveNotifyConfig() {
  try {
    writeJsonAtomic(NOTIFY_CFG_FILE, notifyConfig, 2);
  } catch {}
}

function recordRecentNotifyApp(pkg, appName, ts) {
  const cleanPkg = String(pkg || '').trim();
  if (!cleanPkg) return;
  const cleanName = String(appName || '').trim() || cleanPkg;
  const stamp = Number(ts) || Date.now();
  const next = [{ pkg: cleanPkg, appName: cleanName, lastTs: stamp }];
  for (const item of notifyConfig.recentApps) {
    if (item.pkg !== cleanPkg && next.length < 30) {
      next.push(item);
    }
  }
  notifyConfig.recentApps = next;
  saveNotifyConfig();
}

async function handleNotifyRoutes(req, res, reqUrl, withCors) {
  const pathname = reqUrl.pathname;

  if (req.method === 'GET' && pathname === '/api/notify/config') {
    sendJson(res, 200, {
      ok: true,
      muted: notifyConfig.muted,
      blacklist: notifyConfig.blacklist,
      recentApps: notifyConfig.recentApps,
    }, withCors);
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/notify/config') {
    const body = await readJsonBody(req).catch(() => ({}));
    if (typeof body.muted === 'boolean') {
      notifyConfig.muted = body.muted;
    }
    if (Array.isArray(body.blacklist)) {
      notifyConfig.blacklist = Array.from(new Set(
        body.blacklist.filter((x) => typeof x === 'string' && x.trim()).map((x) => x.trim()),
      ));
    }
    if (typeof body.togglePkg === 'string' && body.togglePkg.trim()) {
      const targetPkg = body.togglePkg.trim();
      const idx = notifyConfig.blacklist.indexOf(targetPkg);
      if (idx >= 0) {
        notifyConfig.blacklist.splice(idx, 1);
      } else {
        notifyConfig.blacklist.push(targetPkg);
      }
      if (typeof body.appName === 'string' && body.appName.trim()) {
        recordRecentNotifyApp(targetPkg, body.appName.trim(), Date.now());
      }
    }
    saveNotifyConfig();
    sendJson(res, 200, {
      ok: true,
      muted: notifyConfig.muted,
      blacklist: notifyConfig.blacklist,
      recentApps: notifyConfig.recentApps,
    }, withCors);
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/notify/push') {
    const body = await readJsonBody(req).catch(() => ({}));
    const pkg = String(body.pkg || '').trim();
    const appName = String(body.appName || '').trim() || pkg || '手机通知';
    const title = String(body.title || '').trim();
    const text = String(body.text || '').trim();
    const code = String(body.code || '').trim();
    const ts = Number(body.ts) || Date.now();

    if (pkg) {
      recordRecentNotifyApp(pkg, appName, ts);
    }

    if (notifyConfig.muted) {
      sendJson(res, 200, { ok: true, forwarded: false, suppressed: true, reason: 'muted' }, withCors);
      return true;
    }
    if (pkg && notifyConfig.blacklist.includes(pkg)) {
      sendJson(res, 200, { ok: true, forwarded: false, suppressed: true, reason: 'blacklisted' }, withCors);
      return true;
    }

    const payload = Buffer.from(JSON.stringify({ pkg, appName, title, text, code, ts }), 'utf8');
    try {
      const bridgeRes = await requestTrayBridge('/notify', { method: 'POST', bodyBuf: payload, timeoutMs: 3000 });
      sendJson(res, 200, { ok: true, forwarded: bridgeRes.status === 200, trayStatus: bridgeRes.status }, withCors);
    } catch (err) {
      sendJson(res, 200, { ok: true, forwarded: false, error: `托盘服务未就绪：${err.message}` }, withCors);
    }
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/notify/rebind') {
    if (!isPhoneOnline()) {
      sendJson(res, 200, { ok: false, error: '手机当前离线' }, withCors);
      return true;
    }
    try {
      const fwd = await phoneJsonRequest('/litedrop/notify/rebind', { method: 'POST', bodyObj: {}, timeoutMs: 5000 });
      const data = (fwd && fwd.body && typeof fwd.body === 'object') ? fwd.body : fwd;
      if (data && data.ok) {
        setPhoneSeen({
          ip: activePhone.ip,
          notifAccessGranted: typeof data.notifAccessGranted === 'boolean' ? data.notifAccessGranted : undefined,
          notifMirrorEnabled: typeof data.notifMirrorEnabled === 'boolean' ? data.notifMirrorEnabled : undefined,
          notifListenerConnected: typeof data.notifListenerConnected === 'boolean' ? data.notifListenerConnected : undefined,
        });
      }
      if (!data?.notifListenerConnected && data?.notifAccessGranted !== false) {
        await new Promise((r) => setTimeout(r, 700));
        const adbRes = await rebindPhoneNotifListenerViaAdb({ force: true });
        if (adbRes && adbRes.ok) {
          const merged = {
            ...(data && typeof data === 'object' ? data : {}),
            ok: true,
            triggered: true,
            adbRebound: true,
            notifListenerConnected: typeof adbRes.notifListenerConnected === 'boolean'
              ? adbRes.notifListenerConnected
              : Boolean(activePhone?.notifListenerConnected),
          };
          sendJson(res, 200, merged, withCors);
          return true;
        }
      }
      sendJson(res, 200, data || { ok: false, error: '手机未返回结果' }, withCors);
    } catch (err) {
      const adbRes = await rebindPhoneNotifListenerViaAdb({ force: true }).catch(() => null);
      if (adbRes && adbRes.ok) {
        sendJson(res, 200, { ok: true, triggered: true, adbRebound: true, notifListenerConnected: Boolean(adbRes.notifListenerConnected) }, withCors);
        return true;
      }
      sendJson(res, 200, { ok: false, error: `重连请求失败：${err.message}` }, withCors);
    }
    return true;
  }

  if (req.method === 'POST' && pathname === '/api/notify/test') {
    if (!isPhoneOnline()) {
      sendJson(res, 200, { ok: false, error: '手机当前离线，无法从手机发起测试通知' }, withCors);
      return true;
    }
    try {
      const fwd = await phoneJsonRequest('/litedrop/notify/test', { method: 'POST', bodyObj: {}, timeoutMs: 6000 });
      const data = (fwd && fwd.body && typeof fwd.body === 'object') ? fwd.body : fwd;
      sendJson(res, 200, data || { ok: false, error: '手机未返回测试结果' }, withCors);
    } catch (err) {
      sendJson(res, 200, { ok: false, error: `测试请求失败：${err.message}` }, withCors);
    }
    return true;
  }

  return false;
}

// ============================================================
// Helper: Normalize Remote Trackpad / Keyboard Input Payload (v2.3)
// ============================================================
function normalizeRemoteInputPayload(raw) {
  if (!raw || typeof raw !== 'object') return {};
  const out = { ...raw };
  let cmd = typeof out.cmd === 'string' ? out.cmd.trim().toLowerCase() : '';
  if (!cmd && (typeof out.dx === 'number' || typeof out.dy === 'number')) {
    cmd = 'move';
  } else if (cmd === 'move_rel' || cmd === 'moverel' || cmd === 'rel_move') {
    cmd = 'move';
  } else if (cmd === 'move_abs' || cmd === 'moveabs' || cmd === 'abs_move') {
    cmd = 'moveAbs';
  } else if (cmd === 'text') {
    cmd = 'type';
  } else if (cmd === 'left_click' || cmd === 'lclick') {
    cmd = 'click';
  } else if (cmd === 'right_click') {
    cmd = 'rclick';
  } else if (cmd === 'mousedown' || cmd === 'mouse_down') {
    cmd = 'mouseDown';
  } else if (cmd === 'mouseup' || cmd === 'mouse_up') {
    cmd = 'mouseUp';
  } else if (cmd === 'hotkey' || cmd === 'shortcut' || cmd === 'combo') {
    cmd = 'hotkey';
  }
  if (cmd === 'scroll' && out.delta === undefined && typeof out.dy === 'number') {
    out.delta = out.dy;
  }
  if (out.display !== undefined && out.display !== null && out.display !== '') {
    const dispNum = parseInt(out.display, 10);
    if (!Number.isNaN(dispNum) && dispNum >= 0) {
      out.display = dispNum;
    }
  }
  if (typeof out.button === 'string') {
    const b = out.button.trim().toLowerCase();
    if (b === 'left' || b === 'right' || b === 'middle') out.button = b;
  }
  if (cmd === 'hotkey') {
    if (Array.isArray(out.keys)) {
      out.keys = out.keys.map((k) => String(k || '').trim().toLowerCase()).filter(Boolean);
    } else if (typeof out.keys === 'string' && out.keys.trim()) {
      out.keys = out.keys.split(/[+,\s]+/).map((k) => k.trim().toLowerCase()).filter(Boolean);
    } else if (typeof out.key === 'string' && out.key.trim()) {
      out.keys = out.key.split(/[+,\s]+/).map((k) => k.trim().toLowerCase()).filter(Boolean);
    }
  }
  if (cmd) out.cmd = cmd;
  return out;
}

// ============================================================
// Helper: Phone App Manager via Wireless ADB (v2.2)
// ============================================================
const PKG_NAME_RE = /^[a-zA-Z0-9._]+$/;
const MAX_APK_UPLOAD_BYTES = 600 * 1024 * 1024; // 600MB

function isValidPkgName(pkg) {
  const s = String(pkg || '').trim();
  if (!s || s.length > 200) return false;
  if (!PKG_NAME_RE.test(s)) return false;
  if (s.startsWith('.') || s.endsWith('.') || s.includes('..')) return false;
  return true;
}

async function ensureAdbSerial() {
  let serial = await getConnectedAdbSerial();
  if (serial) return { ok: true, serial };

  const candidates = [];
  const addCandidate = (rawIp) => {
    const ip = String(rawIp || '').replace(/:\d+$/, '').trim();
    if (/^(\d{1,3}\.){3}\d{1,3}$/.test(ip) && !candidates.includes(ip)) {
      candidates.push(ip);
    }
  };
  if (activePhone?.ip) addCandidate(activePhone.ip);
  const last = loadLastPhone();
  if (last?.ip) addCandidate(last.ip);
  if (Array.isArray(last?.history)) last.history.forEach(addCandidate);
  try {
    if (fs.existsSync(ADB_STATE_FILE)) {
      const adbState = JSON.parse(fs.readFileSync(ADB_STATE_FILE, 'utf8'));
      if (adbState?.ip) addCandidate(adbState.ip);
      if (adbState?.target) addCandidate(adbState.target);
      if (Array.isArray(adbState?.history)) adbState.history.forEach(addCandidate);
    }
  } catch {}

  const adb = getAdbPath();
  for (const ip of candidates.slice(0, 4)) {
    await ensureAdbConnected(ip);
    serial = await getConnectedAdbSerial();
    if (serial) return { ok: true, serial };
    await execCmd(adb, ['connect', `${ip}:5555`], 3_500);
    serial = await getConnectedAdbSerial();
    if (serial) return { ok: true, serial };
  }

  return {
    ok: false,
    error: '无线 ADB 未连接，无法访问手机应用。请确保手机与电脑在同一局域网且已开启无线调试（5555 端口）。',
  };
}

async function listThirdPartyApps(serial) {
  const adb = getAdbPath();
  const res = await execCmd(adb, ['-s', serial, 'shell', 'pm', 'list', 'packages', '-3', '-f'], 15_000);
  if (res.code !== 0 && !res.stdout.trim()) {
    return { ok: false, error: (res.stderr || '执行 pm list packages 失败').trim(), apps: [] };
  }
  const apps = [];
  for (const rawLine of res.stdout.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line.startsWith('package:')) continue;
    const body = line.slice('package:'.length);
    const eqIdx = body.lastIndexOf('=');
    if (eqIdx <= 0 || eqIdx >= body.length - 1) continue;
    const apkPath = body.slice(0, eqIdx).trim();
    const pkg = body.slice(eqIdx + 1).trim();
    if (!apkPath || !isValidPkgName(pkg)) continue;
    apps.push({ pkg, apkPath });
  }
  apps.sort((a, b) => a.pkg.localeCompare(b.pkg));
  return { ok: true, apps };
}

function saveRequestToTempFile(req, destPath, maxBytes = MAX_APK_UPLOAD_BYTES) {
  return new Promise((resolve, reject) => {
    let total = 0;
    let settled = false;
    const ws = fs.createWriteStream(destPath);
    const fail = (err) => {
      if (settled) return;
      settled = true;
      try { ws.destroy(); } catch {}
      try { if (fs.existsSync(destPath)) fs.unlinkSync(destPath); } catch {}
      reject(err);
    };
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > maxBytes) {
        req.destroy();
        fail(new Error('APK 文件超过 600MB 限制'));
        return;
      }
      if (!ws.write(chunk)) {
        req.pause();
        ws.once('drain', () => req.resume());
      }
    });
    req.on('error', fail);
    req.on('aborted', () => fail(new Error('上传已中断')));
    ws.on('error', fail);
    req.on('end', () => {
      ws.end(() => {
        if (!settled) {
          settled = true;
          resolve(total);
        }
      });
    });
  });
}

async function extractMultipartFile(rawPath, contentType, outPath) {
  const m = /boundary=(?:"([^"]+)"|([^\s;]+))/i.exec(String(contentType || ''));
  if (!m) throw new Error('无效的 multipart/form-data 请求头');
  const boundary = m[1] || m[2];
  const startBoundary = Buffer.from(`--${boundary}`);
  const headerSep = Buffer.from('\r\n\r\n');
  const endMarker = Buffer.from(`\r\n--${boundary}`);
  const MAX_HEADER_BYTES = 64 * 1024;

  const rs = fs.createReadStream(rawPath, { highWaterMark: 64 * 1024 });
  let state = 'SEARCH_START';
  let buf = Buffer.alloc(0);
  let ws = null;
  let foundFilename = '';
  let writtenBytes = 0;
  let done = false;

  const writeChunk = async (chunk) => {
    if (!chunk.length) return;
    writtenBytes += chunk.length;
    if (!ws.write(chunk)) {
      await new Promise((resolve, reject) => {
        ws.once('drain', resolve);
        ws.once('error', reject);
      });
    }
  };

  try {
    for await (const chunk of rs) {
      if (done) break;
      buf = buf.length ? Buffer.concat([buf, chunk]) : chunk;

      while (!done) {
        if (state === 'SEARCH_START') {
          const idx = buf.indexOf(startBoundary);
          if (idx === -1) {
            const keep = startBoundary.length - 1;
            if (buf.length > keep) buf = buf.subarray(buf.length - keep);
            break;
          }
          const afterStart = idx + startBoundary.length;
          if (buf.length < afterStart + 2) {
            buf = buf.subarray(idx);
            break;
          }
          if (buf[afterStart] === 0x2d && buf[afterStart + 1] === 0x2d) {
            done = true;
            break;
          }
          buf = buf.subarray(afterStart);
          state = 'READ_HEADERS';
        } else if (state === 'READ_HEADERS') {
          const sepIdx = buf.indexOf(headerSep);
          if (sepIdx === -1) {
            if (buf.length > MAX_HEADER_BYTES) {
              throw new Error('multipart 头部过大');
            }
            break;
          }
          const headerStr = buf.subarray(0, sepIdx).toString('utf8');
          buf = buf.subarray(sepIdx + headerSep.length);
          const fnMatch = /filename="([^"]*)"/i.exec(headerStr) || /filename\*=UTF-8''([^\r\n;]+)/i.exec(headerStr);
          if (fnMatch) {
            let filename = fnMatch[1] || '';
            try { filename = decodeURIComponent(filename); } catch {}
            foundFilename = sanitizeFilename(filename);
            ws = fs.createWriteStream(outPath);
            state = 'STREAM_BODY';
          } else {
            state = 'SKIP_BODY';
          }
        } else if (state === 'SKIP_BODY') {
          const endIdx = buf.indexOf(endMarker);
          if (endIdx === -1) {
            const keep = endMarker.length - 1;
            if (buf.length > keep) buf = buf.subarray(buf.length - keep);
            break;
          }
          buf = buf.subarray(endIdx + 2);
          state = 'SEARCH_START';
        } else if (state === 'STREAM_BODY') {
          const endIdx = buf.indexOf(endMarker);
          if (endIdx !== -1) {
            await writeChunk(buf.subarray(0, endIdx));
            done = true;
            break;
          }
          const safeLen = buf.length - (endMarker.length - 1);
          if (safeLen > 0) {
            await writeChunk(buf.subarray(0, safeLen));
            buf = buf.subarray(safeLen);
          }
          break;
        }
      }
    }

    if (ws) {
      await new Promise((resolve, reject) => {
        ws.on('error', reject);
        ws.on('finish', resolve);
        ws.end();
      });
      ws = null;
    }

    if (!done || !foundFilename) {
      try { if (fs.existsSync(outPath)) fs.unlinkSync(outPath); } catch {}
      throw new Error('未在表单中找到上传的 APK 文件');
    }
    return { filename: foundFilename, size: writtenBytes };
  } catch (err) {
    if (ws) {
      try { ws.destroy(); } catch {}
      ws = null;
    }
    try { if (fs.existsSync(outPath)) fs.unlinkSync(outPath); } catch {}
    throw err;
  } finally {
    try { rs.destroy(); } catch {}
  }
}

function hasZipMagic(filePath) {
  try {
    const fd = fs.openSync(filePath, 'r');
    try {
      const buf = Buffer.alloc(2);
      const n = fs.readSync(fd, buf, 0, 2, 0);
      return n === 2 && buf[0] === 0x50 && buf[1] === 0x4b; // 'PK'
    } finally {
      fs.closeSync(fd);
    }
  } catch {
    return false;
  }
}

async function handlePhoneAppsRoutes(req, res, reqUrl, withCors) {
  const pathname = reqUrl.pathname;

  // 1. GET /api/phone/apps?q=
  if (req.method === 'GET' && pathname === '/api/phone/apps') {
    const adbConn = await ensureAdbSerial();
    if (!adbConn.ok) {
      sendJson(res, 503, { ok: false, error: adbConn.error, count: 0, apps: [] }, withCors);
      return true;
    }
    const listRes = await listThirdPartyApps(adbConn.serial);
    if (!listRes.ok) {
      sendJson(res, 502, { ok: false, error: listRes.error, count: 0, apps: [] }, withCors);
      return true;
    }
    const q = (reqUrl.searchParams.get('q') || '').trim().toLowerCase();
    const apps = q
      ? listRes.apps.filter((a) => a.pkg.toLowerCase().includes(q) || a.apkPath.toLowerCase().includes(q))
      : listRes.apps;
    sendJson(res, 200, {
      ok: true,
      serial: adbConn.serial,
      count: apps.length,
      total: listRes.apps.length,
      apps,
    }, withCors);
    return true;
  }

  // 2. POST /api/phone/apps/install
  if (req.method === 'POST' && pathname === '/api/phone/apps/install') {
    const tmpId = crypto.randomUUID();
    const tmpRaw = path.join(os.tmpdir(), `litedrop-apk-raw-${tmpId}.tmp`);
    const tmpApk = path.join(os.tmpdir(), `litedrop-apk-install-${tmpId}.apk`);
    const cleanup = () => {
      try { if (fs.existsSync(tmpRaw)) fs.unlinkSync(tmpRaw); } catch {}
      try { if (fs.existsSync(tmpApk)) fs.unlinkSync(tmpApk); } catch {}
    };

    try {
      const contentType = String(req.headers['content-type'] || '');
      let filename = '';
      let fileSize = 0;

      if (/multipart\/form-data/i.test(contentType)) {
        await saveRequestToTempFile(req, tmpRaw);
        const extracted = await extractMultipartFile(tmpRaw, contentType, tmpApk);
        filename = extracted.filename;
        fileSize = extracted.size;
        try { if (fs.existsSync(tmpRaw)) fs.unlinkSync(tmpRaw); } catch {}
      } else {
        const rawName = req.headers['x-file-name'] || reqUrl.searchParams.get('name') || '';
        try { filename = sanitizeFilename(decodeURIComponent(String(rawName))); } catch { filename = sanitizeFilename(String(rawName)); }
        fileSize = await saveRequestToTempFile(req, tmpApk);
      }

      if (!filename || !/\.apk$/i.test(filename)) {
        sendJson(res, 400, { ok: false, message: '仅支持上传 .apk 安装包文件', output: '' }, withCors);
        return true;
      }
      if (fileSize <= 0 || !fs.existsSync(tmpApk)) {
        sendJson(res, 400, { ok: false, message: 'APK 文件为空，请重新选择', output: '' }, withCors);
        return true;
      }
      if (!hasZipMagic(tmpApk)) {
        sendJson(res, 400, { ok: false, message: '文件内容不是有效的 APK 安装包', output: '' }, withCors);
        return true;
      }

      const adbConn = await ensureAdbSerial();
      if (!adbConn.ok) {
        sendJson(res, 503, { ok: false, message: adbConn.error, output: '' }, withCors);
        return true;
      }

      const adb = getAdbPath();
      const installRes = await execCmd(adb, ['-s', adbConn.serial, 'install', '-r', tmpApk], 180_000);
      const output = `${installRes.stdout || ''}\n${installRes.stderr || ''}`.trim();
      const succeeded = installRes.code === 0 && /Success/i.test(output);
      if (succeeded) {
        sendJson(res, 200, {
          ok: true,
          message: `已成功安装 ${filename}`,
          output,
        }, withCors);
      } else {
        const reason = installRes.timedOut
          ? '安装超时（请在手机端确认是否弹出安装确认框）'
          : (output.split(/\r?\n/).filter(Boolean).pop() || '安装失败');
        sendJson(res, 400, {
          ok: false,
          message: `安装失败：${reason}`,
          output,
        }, withCors);
      }
      return true;
    } catch (err) {
      sendJson(res, 400, { ok: false, message: err?.message || '上传安装失败', output: '' }, withCors);
      return true;
    } finally {
      cleanup();
    }
  }

  // 3. GET /api/phone/apps/backup?pkg=<packageName>
  if (req.method === 'GET' && pathname === '/api/phone/apps/backup') {
    const pkg = (reqUrl.searchParams.get('pkg') || '').trim();
    if (!isValidPkgName(pkg)) {
      sendJson(res, 400, { ok: false, error: '无效的应用包名' }, withCors);
      return true;
    }

    const adbConn = await ensureAdbSerial();
    if (!adbConn.ok) {
      sendJson(res, 503, { ok: false, error: adbConn.error }, withCors);
      return true;
    }

    const listRes = await listThirdPartyApps(adbConn.serial);
    if (!listRes.ok) {
      sendJson(res, 502, { ok: false, error: listRes.error }, withCors);
      return true;
    }
    const target = listRes.apps.find((a) => a.pkg === pkg);
    if (!target) {
      sendJson(res, 404, { ok: false, error: `未找到第三方应用：${pkg}` }, withCors);
      return true;
    }

    const tmpApk = path.join(os.tmpdir(), `litedrop-backup-${crypto.randomUUID()}.apk`);
    let cleaned = false;
    const cleanup = () => {
      if (cleaned) return;
      cleaned = true;
      try { if (fs.existsSync(tmpApk)) fs.unlinkSync(tmpApk); } catch {}
    };

    try {
      const adb = getAdbPath();
      const pullRes = await execCmd(adb, ['-s', adbConn.serial, 'pull', target.apkPath, tmpApk], 120_000);
      if (pullRes.code !== 0 || !fs.existsSync(tmpApk)) {
        cleanup();
        sendJson(res, 502, {
          ok: false,
          error: `提取 APK 失败：${(pullRes.stderr || pullRes.stdout || 'adb pull 失败').trim()}`,
        }, withCors);
        return true;
      }
      const stat = fs.statSync(tmpApk);
      if (stat.size <= 0) {
        cleanup();
        sendJson(res, 502, { ok: false, error: '提取的 APK 文件为空' }, withCors);
        return true;
      }

      if (withCors) setCorsHeaders(res);
      res.writeHead(200, {
        'Content-Type': 'application/vnd.android.package-archive',
        'Content-Disposition': `attachment; filename="${pkg}.apk"`,
        'Content-Length': stat.size,
        'Cache-Control': 'no-store',
      });
      const rs = fs.createReadStream(tmpApk);
      rs.on('error', () => {
        cleanup();
        try { res.destroy(); } catch {}
      });
      res.on('finish', cleanup);
      res.on('close', cleanup);
      rs.pipe(res);
      return true;
    } catch (err) {
      cleanup();
      sendJson(res, 500, { ok: false, error: err?.message || '备份 APK 失败' }, withCors);
      return true;
    }
  }

  // 4. POST /api/phone/apps/uninstall
  if (req.method === 'POST' && pathname === '/api/phone/apps/uninstall') {
    const body = await readJsonBody(req).catch(() => ({}));
    const pkg = String(body.pkg || '').trim();
    if (!isValidPkgName(pkg)) {
      sendJson(res, 400, { ok: false, message: '无效的应用包名' }, withCors);
      return true;
    }

    const adbConn = await ensureAdbSerial();
    if (!adbConn.ok) {
      sendJson(res, 503, { ok: false, message: adbConn.error }, withCors);
      return true;
    }

    const listRes = await listThirdPartyApps(adbConn.serial);
    if (!listRes.ok) {
      sendJson(res, 502, { ok: false, message: listRes.error }, withCors);
      return true;
    }
    const target = listRes.apps.find((a) => a.pkg === pkg);
    if (!target) {
      sendJson(res, 403, { ok: false, message: '仅允许卸载已安装的第三方应用，禁止卸载系统应用' }, withCors);
      return true;
    }

    const adb = getAdbPath();
    const unRes = await execCmd(adb, ['-s', adbConn.serial, 'uninstall', pkg], 60_000);
    const output = `${unRes.stdout || ''}\n${unRes.stderr || ''}`.trim();
    const succeeded = unRes.code === 0 && /Success/i.test(output);
    if (succeeded) {
      sendJson(res, 200, { ok: true, message: `已成功卸载 ${pkg}`, output }, withCors);
    } else {
      sendJson(res, 400, {
        ok: false,
        message: `卸载失败：${output || '未知错误'}`,
        output,
      }, withCors);
    }
    return true;
  }

  return false;
}
// ============================================================
function formatYmFromTimestamp(ts) {
  const n = Number(ts) || 0;
  if (n <= 0) return '';
  const ms = n < 1e12 ? n * 1000 : n;
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return '';
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, '0');
  return `${y}-${m}`;
}

async function streamPhoneMonthPhotosZip(req, res, ym, filter = 'all') {
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(ym)) {
    sendJson(res, 400, { ok: false, error: '无效的月份格式，应为 YYYY-MM' });
    return;
  }
  await ensurePhoneOnlineOrWake();
  if (!isPhoneOnline()) {
    sendJson(res, 503, { ok: false, error: '手机未在线，请先在手机打开「轻传」App' });
    return;
  }

  const targetItems = [];
  const pageSize = 200;
  let offset = 0;
  let total = Infinity;
  let reachedOlderMonth = false;

  while (offset < total && !reachedOlderMonth && offset < 20_000) {
    const page = await phoneJsonRequest(
      `/api/gallery?filter=${encodeURIComponent(filter)}&offset=${offset}&limit=${pageSize}`,
      { method: 'GET', timeoutMs: 25_000 },
    );
    if (page.status !== 200 || !page.body?.ok) {
      sendJson(res, page.status || 502, { ok: false, error: page.body?.error || '读取手机相册失败' });
      return;
    }
    const items = Array.isArray(page.body.items) ? page.body.items : [];
    total = Number(page.body.total ?? items.length);
    if (items.length === 0) break;

    for (const it of items) {
      const itemYm = formatYmFromTimestamp(it.dateModified || it.mtime || 0);
      if (itemYm === ym && it.path) {
        targetItems.push(it);
      } else if (itemYm && itemYm < ym) {
        reachedOlderMonth = true;
        break;
      }
    }
    offset += items.length;
  }

  if (targetItems.length === 0) {
    sendJson(res, 404, { ok: false, error: `${ym} 月份暂无可打包的照片或视频` });
    return;
  }

  const zipFilename = `手机相册_${ym}.zip`;
  res.writeHead(200, {
    'Content-Type': 'application/zip',
    'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(zipFilename)}`,
    'Cache-Control': 'no-store',
  });

  const usedNames = new Set();
  const uniqueName = (rawName) => {
    const clean = sanitizeFilename(rawName || 'photo.jpg');
    if (!usedNames.has(clean)) {
      usedNames.add(clean);
      return clean;
    }
    const ext = path.extname(clean);
    const stem = clean.slice(0, clean.length - ext.length);
    let idx = 1;
    let cand = `${stem} (${idx})${ext}`;
    while (usedNames.has(cand)) {
      idx += 1;
      cand = `${stem} (${idx})${ext}`;
    }
    usedNames.add(cand);
    return cand;
  };

  const centralRecords = [];
  let offsetBytes = 0;

  for (const item of targetItems) {
    if (res.destroyed || res.writableEnded) break;
    const entryName = uniqueName(item.name || path.basename(item.path));
    const nameBuf = Buffer.from(entryName, 'utf8');
    const mtimeMs = Number(item.dateModified || item.mtime || 0);
    const mDate = mtimeMs > 0 ? new Date(mtimeMs < 1e12 ? mtimeMs * 1000 : mtimeMs) : new Date();
    const { dosTime, dosDate } = toDosDateTime(mDate);

    // Fetch photo stream from phone
    const phoneStreamRes = await new Promise((resolve) => {
      const outReq = http.request(
        {
          host: activePhone.ip,
          port: activePhone.port || DROP_PORT,
          path: `/api/file/stream?path=${encodeURIComponent(item.path)}`,
          method: 'GET',
          headers: { 'X-LiteDrop-Token': LITEDROP_TOKEN },
          timeout: 60_000,
        },
        (inRes) => resolve(inRes),
      );
      outReq.on('error', () => resolve(null));
      outReq.on('timeout', () => { try { outReq.destroy(); } catch {} resolve(null); });
      outReq.end();
    });

    if (!phoneStreamRes || phoneStreamRes.statusCode !== 200) {
      if (phoneStreamRes) {
        try { phoneStreamRes.resume(); } catch {}
      }
      continue;
    }

    const localHeaderOffset = offsetBytes;
    const lfh = Buffer.alloc(30);
    lfh.writeUInt32LE(0x04034b50, 0);
    lfh.writeUInt16LE(20, 4);
    lfh.writeUInt16LE(0x0808, 6);
    lfh.writeUInt16LE(0, 8);
    lfh.writeUInt16LE(dosTime, 10);
    lfh.writeUInt16LE(dosDate, 12);
    lfh.writeUInt32LE(0, 14);
    lfh.writeUInt32LE(0, 18);
    lfh.writeUInt32LE(0, 22);
    lfh.writeUInt16LE(nameBuf.length, 26);
    lfh.writeUInt16LE(0, 28);

    await writeChunkSafe(res, lfh);
    await writeChunkSafe(res, nameBuf);
    offsetBytes += 30 + nameBuf.length;

    let crc = 0;
    let fileSize = 0;
    for await (const chunk of phoneStreamRes) {
      crc = crc32Update(crc, chunk);
      fileSize += chunk.length;
      await writeChunkSafe(res, chunk);
      offsetBytes += chunk.length;
    }

    const dd = Buffer.alloc(16);
    dd.writeUInt32LE(0x08074b50, 0);
    dd.writeUInt32LE(crc >>> 0, 4);
    dd.writeUInt32LE(fileSize >>> 0, 8);
    dd.writeUInt32LE(fileSize >>> 0, 12);
    await writeChunkSafe(res, dd);
    offsetBytes += 16;

    centralRecords.push({
      nameBuf,
      dosTime,
      dosDate,
      crc: crc >>> 0,
      size: fileSize >>> 0,
      localHeaderOffset: localHeaderOffset >>> 0,
    });
  }

  const cdStartOffset = offsetBytes >>> 0;
  let cdSize = 0;
  for (const rec of centralRecords) {
    const cdh = Buffer.alloc(46);
    cdh.writeUInt32LE(0x02014b50, 0);
    cdh.writeUInt16LE(20, 4);
    cdh.writeUInt16LE(20, 6);
    cdh.writeUInt16LE(0x0808, 8);
    cdh.writeUInt16LE(0, 10);
    cdh.writeUInt16LE(rec.dosTime, 12);
    cdh.writeUInt16LE(rec.dosDate, 14);
    cdh.writeUInt32LE(rec.crc, 16);
    cdh.writeUInt32LE(rec.size, 20);
    cdh.writeUInt32LE(rec.size, 24);
    cdh.writeUInt16LE(rec.nameBuf.length, 28);
    cdh.writeUInt16LE(0, 30);
    cdh.writeUInt16LE(0, 32);
    cdh.writeUInt16LE(0, 34);
    cdh.writeUInt16LE(0, 36);
    cdh.writeUInt32LE(0, 38);
    cdh.writeUInt32LE(rec.localHeaderOffset, 42);

    await writeChunkSafe(res, cdh);
    await writeChunkSafe(res, rec.nameBuf);
    cdSize += 46 + rec.nameBuf.length;
  }

  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(centralRecords.length & 0xffff, 8);
  eocd.writeUInt16LE(centralRecords.length & 0xffff, 10);
  eocd.writeUInt32LE(cdSize >>> 0, 12);
  eocd.writeUInt32LE(cdStartOffset >>> 0, 16);
  eocd.writeUInt16LE(0, 20);
  await writeChunkSafe(res, eocd);
  res.end();
}

// ============================================================
// Helper: Offline OCR (Tray Bridge 19877/ocr -> PowerShell WinRT fallback)
// ============================================================
async function runPowerShellWinRtOcr(imagePath) {
  const b64Path = Buffer.from(String(imagePath), 'utf8').toString('base64');
  const psScript = `
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$imgPath = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${b64Path}'))
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation\`1' })[0]
Function Await($WinRtTask, $ResultType) {
  $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
  $netTask = $asTask.Invoke($null, @($WinRtTask))
  $netTask.Wait(-1) | Out-Null
  return $netTask.Result
}
[Windows.Storage.StorageFile,Windows.Storage,ContentType=WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics.Imaging,ContentType=WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.SoftwareBitmap,Windows.Graphics.Imaging,ContentType=WindowsRuntime] | Out-Null
[Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime] | Out-Null
$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($imgPath)) ([Windows.Storage.StorageFile])
$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
if ($null -eq $engine) {
  $lang = [Windows.Globalization.Language]::new('zh-Hans-CN')
  $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($lang)
}
$ocrRes = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
$lines = @()
foreach ($line in $ocrRes.Lines) { $lines += $line.Text }
Write-Output ($lines -join "\`n")
`;
  const encoded = Buffer.from(psScript, 'utf16le').toString('base64');
  const res = await execCmd('powershell.exe', ['-NoProfile', '-EncodedCommand', encoded], 25_000);
  if (res.code !== 0) {
    throw new Error(res.stderr.trim() || 'PowerShell WinRT OCR 执行失败');
  }
  return res.stdout.trim();
}

async function downloadPhoneFileToTemp(phonePath) {
  await ensurePhoneOnlineOrWake();
  if (!isPhoneOnline()) throw new Error('手机未在线');

  const ext = path.extname(String(phonePath || '')) || '.jpg';
  const safeExt = /^\.[a-zA-Z0-9]{1,8}$/.test(ext) ? ext : '.jpg';
  const tmpFile = path.join(os.tmpdir(), `litedrop-ocr-${crypto.randomUUID()}${safeExt}`);

  await new Promise((resolve, reject) => {
    const outReq = http.get(
      {
        host: activePhone.ip,
        port: activePhone.port || DROP_PORT,
        path: `/api/file/stream?path=${encodeURIComponent(phonePath)}`,
        headers: { 'X-LiteDrop-Token': LITEDROP_TOKEN },
        timeout: 30_000,
      },
      (outRes) => {
        if (outRes.statusCode !== 200 && outRes.statusCode !== 206) {
          outRes.resume();
          reject(new Error(`无法从手机下载图片 (HTTP ${outRes.statusCode})`));
          return;
        }
        const ws = fs.createWriteStream(tmpFile);
        ws.on('error', reject);
        ws.on('finish', resolve);
        outRes.on('error', reject);
        outRes.pipe(ws);
      },
    );
    outReq.on('timeout', () => { outReq.destroy(); reject(new Error('下载手机图片超时')); });
    outReq.on('error', reject);
  });

  return tmpFile;
}

async function handleOcrRequest(body) {
  let targetPath = typeof body.path === 'string' ? body.path.trim() : '';
  const phonePath = typeof body.phonePath === 'string' ? body.phonePath.trim() : '';
  let tempFile = '';

  try {
    if (phonePath) {
      tempFile = await downloadPhoneFileToTemp(phonePath);
      targetPath = tempFile;
    }
    if (!targetPath || !fs.existsSync(targetPath)) {
      return { status: 400, body: { ok: false, error: '未找到待识别的图片文件' } };
    }

    // Try fast local tray bridge (127.0.0.1:19877/ocr) first
    try {
      const payload = Buffer.from(JSON.stringify({ path: targetPath }), 'utf8');
      const bridgeRes = await requestTrayBridge('/ocr', { method: 'POST', bodyBuf: payload, timeoutMs: 20_000 });
      if (bridgeRes.status === 200) {
        const parsed = JSON.parse(bridgeRes.body.toString('utf8'));
        if (parsed && parsed.ok) {
          return { status: 200, body: { ok: true, text: parsed.text || '', engine: 'tray-winrt' } };
        }
      }
    } catch {}

    // Fallback: PowerShell WinRT Windows.Media.Ocr.OcrEngine
    const text = await runPowerShellWinRtOcr(targetPath);
    return { status: 200, body: { ok: true, text, engine: 'powershell-winrt' } };
  } catch (err) {
    return { status: 500, body: { ok: false, error: err?.message || String(err) } };
  } finally {
    if (tempFile) {
      try { if (fs.existsSync(tempFile)) fs.unlinkSync(tempFile); } catch {}
    }
  }
}

// ============================================================
// Helper: Speedtest Handlers
// ============================================================
async function handleSpeedtestDownload(req, res, reqUrl, withCors) {
  const mb = Math.max(1, Math.min(128, Number(reqUrl.searchParams.get('mb')) || 16));
  const totalBytes = mb * 1024 * 1024;
  if (withCors) setCorsHeaders(res);
  res.writeHead(200, {
    'Content-Type': 'application/octet-stream',
    'Content-Length': totalBytes,
    'Cache-Control': 'no-store',
  });
  if (req.method === 'HEAD') {
    res.end();
    return;
  }

  let remaining = totalBytes;
  try {
    while (remaining > 0 && !res.destroyed && !res.writableEnded) {
      const slice = remaining >= SPEEDTEST_CHUNK.length
        ? SPEEDTEST_CHUNK
        : SPEEDTEST_CHUNK.subarray(0, remaining);
      await writeChunkSafe(res, slice);
      remaining -= slice.length;
    }
    if (!res.writableEnded) res.end();
  } catch {
    try { res.destroy(); } catch {}
  }
}

async function handleSpeedtestUpload(req, res, withCors) {
  const startedAt = Date.now();
  let bytes = 0;
  try {
    for await (const chunk of req) {
      bytes += chunk.length;
    }
  } catch {
    return;
  }
  const elapsedMs = Math.max(1, Date.now() - startedAt);
  const mBps = Number(((bytes / (1024 * 1024)) / (elapsedMs / 1000)).toFixed(2));
  const mbps = Number(((bytes * 8 / 1_000_000) / (elapsedMs / 1000)).toFixed(2));
  sendJson(res, 200, { ok: true, bytes, elapsedMs, mBps, mbps }, withCors);
}

// ============================================================
// Helper: Phone HTTP Proxy (on :19876 -> activePhone :53318)
// ============================================================
async function proxyToPhone(req, res, phonePathAndQuery, { timeoutMs = 60_000, method = req.method } = {}) {
  await ensurePhoneOnlineOrWake();
  if (!isPhoneOnline()) {
    sendJson(res, 503, { ok: false, error: '手机上的「轻传」未在线，请先在手机打开「轻传」App。' });
    return;
  }

  const fwdHeaders = { 'X-LiteDrop-Token': LITEDROP_TOKEN };
  if (req.headers['content-type']) fwdHeaders['Content-Type'] = req.headers['content-type'];
  if (req.headers['content-length']) fwdHeaders['Content-Length'] = req.headers['content-length'];
  if (req.headers.range) fwdHeaders['Range'] = req.headers.range;
  if (req.headers['if-none-match']) fwdHeaders['If-None-Match'] = req.headers['if-none-match'];

  await new Promise((resolve) => {
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      resolve();
    };

    const outReq = http.request(
      {
        host: activePhone.ip,
        port: activePhone.port || DROP_PORT,
        path: phonePathAndQuery,
        method,
        headers: fwdHeaders,
        timeout: timeoutMs,
      },
      (outRes) => {
        const respHeaders = {};
        const passthrough = [
          'content-type',
          'content-length',
          'content-range',
          'accept-ranges',
          'content-disposition',
          'cache-control',
          'etag',
        ];
        for (const h of passthrough) {
          if (outRes.headers[h] !== undefined) respHeaders[h] = outRes.headers[h];
        }
        res.writeHead(outRes.statusCode || 500, respHeaders);
        outRes.pipe(res);
        outRes.on('end', finish);
        outRes.on('error', () => {
          try { res.destroy(); } catch {}
          finish();
        });
      },
    );

    const onClientAbort = () => {
      try { req.unpipe(outReq); } catch {}
      try { outReq.destroy(); } catch {}
      finish();
    };
    req.on('aborted', onClientAbort);
    res.on('close', () => { if (!res.writableEnded) onClientAbort(); });

    outReq.on('timeout', () => {
      try { outReq.destroy(); } catch {}
      if (!res.headersSent) sendJson(res, 504, { ok: false, error: '连接手机超时' });
      finish();
    });
    outReq.on('error', (err) => {
      if (!res.headersSent) sendJson(res, 502, { ok: false, error: `手机连接失败：${err.message}` });
      finish();
    });

    if (method === 'GET' || method === 'HEAD') {
      outReq.end();
    } else {
      req.pipe(outReq);
    }
  });
}

async function phoneJsonRequest(phonePath, { method = 'GET', bodyObj = null, timeoutMs = 15_000 } = {}) {
  const payload = bodyObj ? Buffer.from(JSON.stringify(bodyObj), 'utf8') : null;
  const headers = { 'X-LiteDrop-Token': LITEDROP_TOKEN };
  if (payload) {
    headers['Content-Type'] = 'application/json; charset=utf-8';
    headers['Content-Length'] = payload.length;
  }
  return new Promise((resolve) => {
    const outReq = http.request(
      {
        host: activePhone.ip,
        port: activePhone.port || DROP_PORT,
        path: phonePath,
        method,
        headers,
        timeout: timeoutMs,
      },
      (outRes) => {
        const chunks = [];
        outRes.on('data', (c) => chunks.push(c));
        outRes.on('end', () => {
          const raw = Buffer.concat(chunks).toString('utf8');
          try {
            resolve({ status: outRes.statusCode || 500, body: JSON.parse(raw) });
          } catch {
            resolve({ status: outRes.statusCode || 500, body: { ok: false, error: raw || '手机返回异常' } });
          }
        });
      },
    );
    outReq.on('timeout', () => { outReq.destroy(); resolve({ status: 504, body: { ok: false, error: '手机响应超时' } }); });
    outReq.on('error', (err) => resolve({ status: 502, body: { ok: false, error: err.message } }));
    if (payload) outReq.write(payload);
    outReq.end();
  });
}

// ============================================================
// Helper: Phone Backup (download selected phone paths to PC)
// ============================================================
async function handlePhoneBackup(body) {
  await ensurePhoneOnlineOrWake();
  if (!isPhoneOnline()) {
    return { status: 503, body: { ok: false, error: '手机未在线' } };
  }
  const paths = Array.isArray(body.paths) ? body.paths.filter((p) => typeof p === 'string' && p.trim()) : [];
  if (paths.length === 0) {
    return { status: 400, body: { ok: false, error: '请选择要备份的手机文件' } };
  }

  const now = new Date();
  const defaultSubdir = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
  const safeSubdir = sanitizeRelPath(body.targetSubdir || defaultSubdir) || defaultSubdir;
  const backupDir = path.join(BACKUP_ROOT_DIR, safeSubdir);
  fs.mkdirSync(backupDir, { recursive: true });

  const saved = [];
  const failed = [];
  const startedAt = Date.now();
  let totalBytesDownloaded = 0;

  for (let i = 0; i < paths.length; i++) {
    const phonePath = paths[i].trim();
    const safeName = sanitizeFilename(path.posix.basename(phonePath.replace(/\\/g, '/')));
    const localPath = getUniqueLocalPath(backupDir, safeName);

    updateTransferState({
      active: true,
      dir: 'in',
      filename: `备份 (${i + 1}/${paths.length}) ${safeName}`,
      percent: Math.round((i / paths.length) * 100),
      speedBps: 0,
      transferredBytes: totalBytesDownloaded,
      totalBytes: 0,
    }, true);

    try {
      const fileBytes = await new Promise((resolve, reject) => {
        let written = 0;
        const outReq = http.get(
          {
            host: activePhone.ip,
            port: activePhone.port || DROP_PORT,
            path: `/api/file/stream?path=${encodeURIComponent(phonePath)}`,
            headers: { 'X-LiteDrop-Token': LITEDROP_TOKEN },
            timeout: 180_000,
          },
          (outRes) => {
            if (outRes.statusCode !== 200 && outRes.statusCode !== 206) {
              outRes.resume();
              reject(new Error(`HTTP ${outRes.statusCode}`));
              return;
            }
            const ws = fs.createWriteStream(localPath);
            outRes.on('data', (c) => {
              written += c.length;
              totalBytesDownloaded += c.length;
              const elapsedSec = Math.max(0.05, (Date.now() - startedAt) / 1000);
              updateTransferState({
                active: true,
                dir: 'in',
                filename: `备份 (${i + 1}/${paths.length}) ${safeName}`,
                percent: Math.min(99, Math.round(((i + 0.5) / paths.length) * 100)),
                speedBps: Math.round(totalBytesDownloaded / elapsedSec),
                transferredBytes: totalBytesDownloaded,
              });
            });
            outRes.on('error', reject);
            ws.on('error', reject);
            ws.on('finish', () => resolve(written));
            outRes.pipe(ws);
          },
        );
        outReq.on('timeout', () => { outReq.destroy(); reject(new Error('下载超时')); });
        outReq.on('error', reject);
      });

      saved.push({ phonePath, localPath, name: path.basename(localPath), size: fileBytes });
      addHistory({
        dir: 'in',
        kind: getFileKind(localPath),
        name: path.basename(localPath),
        size: fileBytes,
        localPath,
        locationLabel: `手机备份 / ${safeSubdir}`,
      });
    } catch (err) {
      try { if (fs.existsSync(localPath)) fs.unlinkSync(localPath); } catch {}
      failed.push({ phonePath, error: err?.message || String(err) });
    }
  }

  clearTransferState();
  return {
    status: 200,
    body: {
      ok: true,
      backupDir,
      savedCount: saved.length,
      failedCount: failed.length,
      saved,
      failed,
    },
  };
}

// ============================================================
// Helper: Guest Quick Share Standalone Apple iOS HIG Page
// ============================================================
function renderGuestHtml(token) {
  const pcName = os.hostname().replace(/[<>&"']/g, '');
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover">
<title>轻传 · 访客快传</title>
<style>
  :root {
    --bg: #F2F2F7;
    --card: #FFFFFF;
    --text: #1C1C1E;
    --sub: #8E8E93;
    --accent: #007AFF;
    --accent-soft: rgba(0, 122, 255, 0.10);
    --sep: #E5E5EA;
    --green: #34C759;
    --red: #FF3B30;
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body {
    margin: 0;
    font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "PingFang SC", "Microsoft YaHei", sans-serif;
    background: var(--bg);
    color: var(--text);
    padding-bottom: calc(28px + env(safe-area-inset-bottom));
  }
  header {
    position: sticky;
    top: 0;
    z-index: 10;
    background: rgba(242, 242, 247, 0.86);
    backdrop-filter: saturate(180%) blur(20px);
    -webkit-backdrop-filter: saturate(180%) blur(20px);
    border-bottom: 0.5px solid var(--sep);
    padding: calc(14px + env(safe-area-inset-top)) 16px 12px;
  }
  .header-inner {
    max-width: 640px;
    margin: 0 auto;
    display: flex;
    align-items: center;
    justify-content: space-between;
  }
  .brand { display: flex; align-items: center; gap: 10px; }
  .brand-icon {
    width: 32px; height: 32px; border-radius: 9px;
    background: var(--accent); color: #fff;
    display: grid; place-items: center;
  }
  .brand h1 { margin: 0; font-size: 17px; font-weight: 600; letter-spacing: -0.2px; }
  .brand p { margin: 1px 0 0; font-size: 12px; color: var(--sub); }
  .badge {
    font-size: 12px; font-weight: 500; color: var(--accent);
    background: var(--accent-soft); padding: 4px 10px; border-radius: 999px;
  }
  main { max-width: 640px; margin: 16px auto 0; padding: 0 16px; display: flex; flex-direction: column; gap: 16px; }
  .card {
    background: var(--card);
    border-radius: 16px;
    padding: 16px;
  }
  .section-title {
    margin: 0 0 12px;
    font-size: 13px;
    font-weight: 600;
    color: var(--sub);
    letter-spacing: 0.2px;
  }
  .drop-area {
    border: 1.5px dashed #C7C7CC;
    border-radius: 14px;
    padding: 28px 16px;
    text-align: center;
    cursor: pointer;
    transition: background 0.15s, border-color 0.15s;
  }
  .drop-area.active { border-color: var(--accent); background: var(--accent-soft); }
  .drop-area svg { color: var(--accent); margin-bottom: 8px; }
  .drop-title { font-size: 15px; font-weight: 600; margin: 0 0 4px; }
  .drop-sub { font-size: 13px; color: var(--sub); margin: 0; }
  .btn-primary {
    margin-top: 14px;
    display: inline-flex; align-items: center; gap: 6px;
    background: var(--accent); color: #fff;
    border: none; border-radius: 11px;
    padding: 10px 18px; font-size: 14px; font-weight: 600;
    cursor: pointer;
  }
  .list { display: flex; flex-direction: column; }
  .row {
    display: flex; align-items: center; justify-content: space-between; gap: 12px;
    padding: 11px 0;
    border-bottom: 0.5px solid var(--sep);
  }
  .row:last-child { border-bottom: none; padding-bottom: 2px; }
  .row-info { min-width: 0; flex: 1; }
  .row-name { font-size: 14px; font-weight: 500; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
  .row-meta { font-size: 12px; color: var(--sub); margin-top: 2px; }
  .bar-wrap { height: 4px; background: #E5E5EA; border-radius: 999px; overflow: hidden; margin-top: 6px; }
  .bar { height: 100%; width: 0; background: var(--accent); transition: width 0.12s linear; }
  .btn-dl {
    flex-shrink: 0;
    text-decoration: none;
    color: var(--accent);
    background: var(--accent-soft);
    padding: 6px 12px;
    border-radius: 999px;
    font-size: 13px;
    font-weight: 600;
  }
  .status-ok { color: var(--green); font-weight: 500; }
  .status-err { color: var(--red); font-weight: 500; }
  .empty { font-size: 13px; color: var(--sub); text-align: center; padding: 12px 0; }
</style>
</head>
<body>
<header>
  <div class="header-inner">
    <div class="brand">
      <div class="brand-icon">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3v12"/><path d="m8 7 4-4 4 4"/><path d="M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4"/></svg>
      </div>
      <div>
        <h1>轻传 · 访客快传</h1>
        <p>已连接到 ${pcName}</p>
      </div>
    </div>
    <span class="badge">免安装</span>
  </div>
</header>
<main>
  <section class="card">
    <p class="section-title">发送文件到电脑</p>
    <div id="dropZone" class="drop-area">
      <svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="17 8 12 3 7 8"/><line x1="12" y1="3" x2="12" y2="15"/></svg>
      <p class="drop-title">点此选择照片、视频或文件</p>
      <p class="drop-sub">支持多选，原图原画质直传到电脑</p>
      <button type="button" class="btn-primary" id="pickBtn">选择文件</button>
      <input type="file" id="fileInput" multiple hidden>
    </div>
    <div id="uploadList" class="list" style="margin-top:10px;"></div>
  </section>

  <section class="card" id="shareCard" style="display:none;">
    <p class="section-title">电脑分享给你的文件</p>
    <div id="shareList" class="list"></div>
  </section>
</main>
<script>
const TOKEN = ${JSON.stringify(token)};
const fileInput = document.getElementById('fileInput');
const dropZone = document.getElementById('dropZone');
const uploadList = document.getElementById('uploadList');
const shareCard = document.getElementById('shareCard');
const shareList = document.getElementById('shareList');

function fmtSize(n) {
  if (!n || n < 1024) return (n || 0) + ' B';
  if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
  if (n < 1073741824) return (n / 1048576).toFixed(1) + ' MB';
  return (n / 1073741824).toFixed(2) + ' GB';
}

dropZone.addEventListener('click', () => fileInput.click());
dropZone.addEventListener('dragover', (e) => { e.preventDefault(); dropZone.classList.add('active'); });
dropZone.addEventListener('dragleave', () => dropZone.classList.remove('active'));
dropZone.addEventListener('drop', (e) => {
  e.preventDefault();
  dropZone.classList.remove('active');
  if (e.dataTransfer && e.dataTransfer.files) uploadFiles(Array.from(e.dataTransfer.files));
});
fileInput.addEventListener('change', () => {
  if (fileInput.files && fileInput.files.length) {
    uploadFiles(Array.from(fileInput.files));
    fileInput.value = '';
  }
});

function uploadOne(file) {
  return new Promise((resolve) => {
    const row = document.createElement('div');
    row.className = 'row';
    row.innerHTML = '<div class="row-info"><div class="row-name"></div><div class="row-meta">等待上传 · ' + fmtSize(file.size) + '</div><div class="bar-wrap"><div class="bar"></div></div></div>';
    row.querySelector('.row-name').textContent = file.name;
    uploadList.prepend(row);
    const meta = row.querySelector('.row-meta');
    const bar = row.querySelector('.bar');

    const xhr = new XMLHttpRequest();
    xhr.open('POST', '/guest/' + encodeURIComponent(TOKEN) + '/upload');
    xhr.setRequestHeader('X-File-Name', encodeURIComponent(file.name));
    xhr.setRequestHeader('Content-Type', file.type || 'application/octet-stream');
    xhr.upload.onprogress = (ev) => {
      if (ev.lengthComputable) {
        const pct = Math.round((ev.loaded / ev.total) * 100);
        bar.style.width = pct + '%';
        meta.textContent = '上传中 ' + pct + '% · ' + fmtSize(file.size);
      }
    };
    xhr.onload = () => {
      if (xhr.status === 200) {
        bar.style.width = '100%';
        bar.style.background = '#34C759';
        meta.innerHTML = '<span class="status-ok">已发送到电脑</span> · ' + fmtSize(file.size);
      } else {
        meta.innerHTML = '<span class="status-err">上传失败</span>';
      }
      resolve();
    };
    xhr.onerror = () => {
      meta.innerHTML = '<span class="status-err">网络中断</span>';
      resolve();
    };
    xhr.send(file);
  });
}

async function uploadFiles(files) {
  for (const f of files) {
    await uploadOne(f);
  }
}

async function loadSharedFiles() {
  try {
    const res = await fetch('/guest/' + encodeURIComponent(TOKEN) + '/files');
    const data = await res.json();
    if (!data.ok || !Array.isArray(data.files) || data.files.length === 0) return;
    shareCard.style.display = '';
    shareList.innerHTML = '';
    for (const item of data.files) {
      const row = document.createElement('div');
      row.className = 'row';
      row.innerHTML = '<div class="row-info"><div class="row-name"></div><div class="row-meta">' + fmtSize(item.size) + '</div></div><a class="btn-dl" href="/guest/' + encodeURIComponent(TOKEN) + '/download?index=' + item.index + '">下载</a>';
      row.querySelector('.row-name').textContent = item.name;
      shareList.appendChild(row);
    }
  } catch {}
}
loadSharedFiles();
</script>
</body>
</html>`;
}

// ============================================================
// 1. LAN / Hotspot Drop Server (0.0.0.0:53318)
// ============================================================
const dropServer = http.createServer(async (req, res) => {
  try {
    setCorsHeaders(res);
    if (req.method === 'OPTIONS') {
      res.writeHead(204);
      res.end();
      return;
    }

    const reqUrl = new URL(req.url || '/', `http://127.0.0.1:${DROP_PORT}`);
    const pathname = reqUrl.pathname;
    const remoteIp = req.socket?.remoteAddress?.replace(/^::ffff:/, '') || '';

    // Public ping (v1.1 + v2.0)
    if (req.method === 'GET' && (pathname === '/litedrop/ping' || pathname === '/api/ping')) {
      sendJson(res, 200, {
        ok: true,
        app: 'litedrop',
        role: 'pc',
        version: APP_VERSION,
        name: os.hostname(),
        port: DROP_PORT,
        udpPort: UDP_INPUT_PORT,
        ips: getLocalLanIps().map((x) => x.ip),
        tailscaleIp: getTailscaleIp() || '',
      }, true);
      return;
    }

    // Ephemeral Guest Quick Share routes (/guest/<token>...)
    if (pathname.startsWith('/guest/')) {
      const rest = pathname.slice('/guest/'.length);
      const slashIdx = rest.indexOf('/');
      const tokenPart = decodeURIComponent(slashIdx === -1 ? rest : rest.slice(0, slashIdx));
      const subPath = slashIdx === -1 ? '' : rest.slice(slashIdx);

      if (!guestState.enabled || !guestState.token || tokenPart !== guestState.token) {
        res.writeHead(403, { 'Content-Type': 'text/html; charset=utf-8' });
        res.end('<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><body style="font-family:-apple-system,sans-serif;background:#F2F2F7;color:#1C1C1E;display:grid;place-items:center;height:100vh;margin:0"><div style="background:#fff;padding:24px 28px;border-radius:16px;text-align:center"><h3 style="margin:0 0 8px">访客快传已关闭</h3><p style="margin:0;color:#8E8E93;font-size:14px">请让电脑端重新开启访客快传二维码</p></div></body>');
        return;
      }

      if (req.method === 'GET' && (subPath === '' || subPath === '/')) {
        const html = renderGuestHtml(guestState.token);
        const buf = Buffer.from(html, 'utf8');
        res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': buf.length });
        res.end(buf);
        return;
      }

      if (req.method === 'GET' && subPath === '/files') {
        const files = [];
        guestState.sharePaths.forEach((p, index) => {
          try {
            const st = fs.statSync(p);
            if (st.isFile()) {
              files.push({ index, name: path.basename(p), size: st.size, kind: getFileKind(p) });
            }
          } catch {}
        });
        sendJson(res, 200, { ok: true, files }, true);
        return;
      }

      if ((req.method === 'GET' || req.method === 'HEAD') && subPath === '/download') {
        const idx = parseInt(reqUrl.searchParams.get('index') || '-1', 10);
        const target = guestState.sharePaths[idx];
        if (!target || !fs.existsSync(target)) {
          sendJson(res, 404, { ok: false, error: '文件不存在' }, true);
          return;
        }
        streamLocalFile(req, res, target, { download: true });
        return;
      }

      if (req.method === 'POST' && subPath === '/upload') {
        const rawHeader = req.headers['x-file-name'];
        let decoded = 'guest-file.bin';
        if (typeof rawHeader === 'string' && rawHeader.trim()) {
          try { decoded = decodeURIComponent(rawHeader.trim()); } catch { decoded = rawHeader.trim(); }
        }
        const safeName = sanitizeFilename(decoded);
        const media = isMediaFile(safeName);
        const targetDir = media ? PICTURES_DIR : GUEST_INBOX_DIR;
        const localPath = getUniqueLocalPath(targetDir, safeName);

        let written = 0;
        await new Promise((resolve, reject) => {
          const ws = fs.createWriteStream(localPath);
          req.on('data', (c) => { written += c.length; });
          req.on('aborted', () => { ws.destroy(); reject(new Error('传输中断')); });
          req.on('error', reject);
          ws.on('error', reject);
          ws.on('finish', resolve);
          req.pipe(ws);
        }).catch((err) => {
          try { if (fs.existsSync(localPath)) fs.unlinkSync(localPath); } catch {}
          throw err;
        });

        const finalName = path.basename(localPath);
        addHistory({
          dir: 'in',
          kind: getFileKind(finalName),
          name: finalName,
          size: written,
          localPath,
          locationLabel: media ? '访客快传 · 图片 / phone' : '访客快传 · 下载 / LiteDrop-Guest',
        });
        sendJson(res, 200, { ok: true, name: finalName, size: written }, true);
        return;
      }

      sendJson(res, 404, { ok: false, error: 'Not Found' }, true);
      return;
    }

    // All remaining :53318 routes require LiteDrop token
    if (!isTokenValid(req, reqUrl)) {
      sendJson(res, 403, { ok: false, error: 'Forbidden' }, true);
      return;
    }

    // Announce (v1.1 + v2.0)
    if (req.method === 'POST' && (pathname === '/litedrop/announce' || pathname === '/api/announce')) {
      const body = await readJsonBody(req).catch(() => ({}));
      const validIps = Array.isArray(body.ips)
        ? body.ips.filter((x) => typeof x === 'string' && /^(\d{1,3}\.){3}\d{1,3}$/.test(x))
        : [];
      const phoneIp = (remoteIp && remoteIp !== '127.0.0.1') ? remoteIp : (validIps[0] || '');
      if (phoneIp) {
        setPhoneSeen({
          ip: phoneIp,
          name: typeof body.name === 'string' && body.name.trim() ? body.name.trim() : '我的手机',
          model: typeof body.model === 'string' && body.model.trim() ? body.model.trim() : undefined,
          port: Number(body.port) || DROP_PORT,
          version: typeof body.version === 'string' ? body.version : undefined,
          battery: typeof body.battery === 'number' ? body.battery : undefined,
          charging: typeof body.charging === 'boolean' ? body.charging : undefined,
          hasAllFilesPerm: typeof body.hasAllFilesPerm === 'boolean' ? body.hasAllFilesPerm : undefined,
        });
        ensureAdbConnected(phoneIp).catch(() => {});
      }
      sendJson(res, 200, { ok: true, phoneIp, pcName: os.hostname(), version: APP_VERSION }, true);
      return;
    }

    // v1.1 single-shot streaming upload (+ /api/upload alias)
    if (req.method === 'POST' && (pathname === '/litedrop/upload' || pathname === '/api/upload')) {
      const rawHeader = req.headers['x-file-name'];
      let decoded = 'file.bin';
      if (typeof rawHeader === 'string' && rawHeader.trim()) {
        try { decoded = decodeURIComponent(rawHeader.trim()); } catch { decoded = rawHeader.trim(); }
      }
      const safeName = sanitizeFilename(decoded);
      const totalExpected = Number(req.headers['content-length'] || req.headers['x-file-size'] || 0) || 0;
      const media = isMediaFile(safeName);
      const targetDir = media ? PICTURES_DIR : DOWNLOADS_DIR;
      const localPath = getUniqueLocalPath(targetDir, safeName);

      let written = 0;
      let aborted = false;
      const startedAt = Date.now();
      updateTransferState({
        active: true,
        dir: 'in',
        filename: safeName,
        totalBytes: totalExpected,
        transferredBytes: 0,
        percent: 0,
        speedBps: 0,
        startedAt,
      }, true);

      await new Promise((resolve, reject) => {
        const ws = fs.createWriteStream(localPath);
        req.on('data', (chunk) => {
          written += chunk.length;
          const elapsedSec = Math.max(0.05, (Date.now() - startedAt) / 1000);
          updateTransferState({
            active: true,
            dir: 'in',
            filename: safeName,
            totalBytes: totalExpected,
            transferredBytes: written,
            percent: totalExpected > 0 ? Math.min(99, Math.round((written / totalExpected) * 100)) : 0,
            speedBps: Math.round(written / elapsedSec),
          });
        });
        req.on('aborted', () => {
          aborted = true;
          ws.destroy();
          reject(new Error('传输中断'));
        });
        req.on('error', reject);
        ws.on('error', reject);
        ws.on('finish', resolve);
        req.pipe(ws);
      }).catch((err) => {
        clearTransferState();
        try { if (fs.existsSync(localPath)) fs.unlinkSync(localPath); } catch {}
        throw err;
      });

      if (aborted) return;

      if (remoteIp && remoteIp !== '127.0.0.1') {
        setPhoneSeen({ ip: remoteIp, name: activePhone?.name || '我的手机', port: DROP_PORT });
      }

      const finalName = path.basename(localPath);
      const kind = getFileKind(finalName);
      clearTransferState();
      addHistory({
        dir: 'in',
        kind,
        name: finalName,
        size: written,
        localPath,
        locationLabel: media ? '图片 / phone' : '电脑下载目录',
      });

      sendJson(res, 200, {
        ok: true,
        name: finalName,
        size: written,
        localPath,
        locationLabel: media ? '图片/phone' : '下载',
      }, true);
      return;
    }

    // Resumable chunked upload (receiving on :53318)
    if (req.method === 'POST' && pathname === '/api/upload/init') {
      const body = await readJsonBody(req);
      const result = handleIncomingUploadInit(body);
      sendJson(res, 200, result, true);
      return;
    }

    if ((req.method === 'PUT' || req.method === 'POST') && pathname === '/api/upload/chunk') {
      const result = await handleIncomingUploadChunk(req, reqUrl);
      sendJson(res, result.status, result.body, true);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/upload/complete') {
      const body = await readJsonBody(req);
      const result = await handleIncomingUploadComplete(body, remoteIp);
      sendJson(res, result.status, result.body, true);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/upload/abort') {
      const body = await readJsonBody(req).catch(() => ({}));
      const uploadId = sanitizeUploadId(body.uploadId || '');
      if (uploadId) {
        incomingUploads.delete(uploadId);
        try { fs.rmSync(getChunkSessionDir(uploadId), { recursive: true, force: true }); } catch {}
      }
      clearTransferState();
      sendJson(res, 200, { ok: true }, true);
      return;
    }

    // Text & Link Handoff (v1.1 /litedrop/text + v2.0 /api/text)
    if (req.method === 'POST' && (pathname === '/litedrop/text' || pathname === '/api/text')) {
      const body = await readJsonBody(req);
      const text = typeof body.text === 'string' ? body.text : '';
      const openUrl = Boolean(body.openUrl);
      if (!text.trim()) {
        sendJson(res, 400, { ok: false, error: '内容不能为空' }, true);
        return;
      }

      if (remoteIp && remoteIp !== '127.0.0.1') {
        setPhoneSeen({ ip: remoteIp, name: activePhone?.name || '我的手机', port: DROP_PORT });
      }

      await setWindowsClipboard(text);
      let opened = false;
      if (openUrl && isHttpUrl(text)) {
        opened = openUrlInWindowsBrowser(text.trim());
      }

      addHistory({
        dir: 'in',
        kind: 'text',
        name: opened ? '链接（已在电脑打开）' : '文字 / 剪贴板',
        text,
        size: Buffer.byteLength(text, 'utf8'),
        locationLabel: opened ? '已复制并打开默认浏览器' : '已自动复制到电脑剪贴板',
      });

      sendJson(res, 200, { ok: true, opened }, true);
      return;
    }

    // PC Full-Disk File Manager (on :53318 for phone)
    if (req.method === 'GET' && pathname === '/api/pc/fs/roots') {
      sendJson(res, 200, getPcFsRoots(), true);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/pc/fs/list') {
      const targetPath = reqUrl.searchParams.get('path') || '';
      const q = reqUrl.searchParams.get('q') || '';
      const result = listPcDirectory(targetPath, q);
      sendJson(res, result.ok ? 200 : 400, result, true);
      return;
    }

    if ((req.method === 'GET' || req.method === 'HEAD') && pathname === '/api/pc/fs/stream') {
      const rawPath = reqUrl.searchParams.get('path') || '';
      if (!rawPath.trim()) {
        sendJson(res, 400, { ok: false, error: '缺少 path 参数' }, true);
        return;
      }
      const resolved = normalizeWinPath(rawPath);
      const download = reqUrl.searchParams.get('download') === '1';
      streamLocalFile(req, res, resolved, { download });
      return;
    }

    if ((req.method === 'GET' || req.method === 'HEAD') && pathname === '/api/pc/fs/thumb') {
      const rawPath = reqUrl.searchParams.get('path') || '';
      if (!rawPath.trim()) {
        res.writeHead(400);
        res.end();
        return;
      }
      const resolved = normalizeWinPath(rawPath);
      const ext = path.extname(resolved).toLowerCase();
      if (!BROWSER_IMAGE_EXTS.has(ext)) {
        res.writeHead(415);
        res.end('Unsupported preview format');
        return;
      }
      let st = null;
      try {
        st = fs.statSync(resolved);
      } catch {
        res.writeHead(404);
        res.end();
        return;
      }
      if (st.size > MAX_THUMB_BYTES) {
        res.writeHead(413);
        res.end('Image too large');
        return;
      }
      streamLocalFile(req, res, resolved, { cacheControl: 'private, max-age=3600' });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/pc/fs/zip') {
      const body = await readJsonBody(req);
      const paths = Array.isArray(body.paths) ? body.paths : [];
      const zipName = sanitizeFilename(body.name || 'litedrop-pc-files.zip');
      await streamZipResponse(res, paths, zipName.endsWith('.zip') ? zipName : `${zipName}.zip`);
      return;
    }

    // Remote Desktop & Win32 Bridge Proxy (exposed on :53318 for phone)
    if (await handleRemoteRoutes(req, res, reqUrl, true)) return;
    if (await handleScrcpyRoutes(req, res, reqUrl, true)) return;

    // Phone Notification Mirror & Phone App Manager (exposed on :53318 for phone)
    if (await handleNotifyRoutes(req, res, reqUrl, true)) return;
    if (await handlePhoneAppsRoutes(req, res, reqUrl, true)) return;

    // Pair Info & Speedtest & OCR on :53318
    if (req.method === 'GET' && pathname === '/api/pair/info') {
      sendJson(res, 200, buildPairInfo(), true);
      return;
    }

    if ((req.method === 'GET' || req.method === 'HEAD') && pathname === '/api/speedtest/download') {
      await handleSpeedtestDownload(req, res, reqUrl, true);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/speedtest/upload') {
      await handleSpeedtestUpload(req, res, true);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/ocr') {
      const body = await readJsonBody(req);
      const result = await handleOcrRequest(body);
      sendJson(res, result.status, result.body, true);
      return;
    }

    sendJson(res, 404, { ok: false, error: 'Not Found' }, true);
  } catch (err) {
    if (!res.headersSent) {
      sendJson(res, 500, { ok: false, error: err?.message || String(err) }, true);
    } else {
      try { res.destroy(); } catch {}
    }
  }
});

// ============================================================
// 2. Local Web UI Server (127.0.0.1:19876)
// ============================================================
function isLocalPostAllowed(req) {
  const host = String(req.headers.host || '').trim().toLowerCase();
  if (!ALLOWED_LOCAL_HOSTS.has(host)) return false;

  const origin = req.headers.origin;
  if (origin !== undefined && String(origin).trim() !== '') {
    if (!ALLOWED_LOCAL_ORIGINS.has(String(origin).trim().toLowerCase())) {
      return false;
    }
  }

  const referer = req.headers.referer;
  if (referer !== undefined && String(referer).trim() !== '') {
    try {
      const refUrl = new URL(String(referer).trim());
      if (refUrl.protocol !== 'http:' || !ALLOWED_LOCAL_HOSTS.has(refUrl.host.toLowerCase())) {
        return false;
      }
    } catch {
      return false;
    }
  }
  return true;
}

const uiServer = http.createServer(async (req, res) => {
  try {
    const reqUrl = new URL(req.url || '/', `http://${UI_HOST}:${UI_PORT}`);
    const pathname = reqUrl.pathname;

    if ((req.method === 'POST' || req.method === 'PUT' || req.method === 'DELETE') && pathname.startsWith('/api/')) {
      if (!isLocalPostAllowed(req)) {
        sendJson(res, 403, { ok: false, error: 'Forbidden' });
        return;
      }
    }

    if (req.method === 'GET' && pathname === '/') {
      const html = fs.readFileSync(path.join(__dirname, 'index.html'), 'utf8');
      const buf = Buffer.from(html, 'utf8');
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Content-Length': buf.length });
      res.end(buf);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/state') {
      sendJson(res, 200, buildStatePayload());
      return;
    }

    if (req.method === 'GET' && pathname === '/api/events') {
      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache',
        Connection: 'keep-alive',
      });
      res.write(`event: state\ndata: ${JSON.stringify(buildStatePayload())}\n\n`);
      sseClients.add(res);
      const dropSse = () => sseClients.delete(res);
      req.on('close', dropSse);
      res.on('close', dropSse);
      res.on('error', dropSse);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/scan') {
      const hit = await probeKnownPhones({ includeDeep: true });
      sendJson(res, 200, { ok: Boolean(hit), phone: hit, state: buildStatePayload() });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/connect-ip') {
      const body = await readJsonBody(req);
      const rawIp = String(body.ip || '').trim().replace(/^https?:\/\//, '').split(':')[0];
      if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(rawIp)) {
        sendJson(res, 400, { ok: false, error: '请输入正确的手机 IP，例如 10.196.177.83' });
        return;
      }
      const hit = await pingPhone(rawIp, DROP_PORT, 2000);
      if (!hit) {
        sendJson(res, 200, { ok: false, error: `未能连上 ${rawIp}，请确认手机上已打开「轻传」且在同一 Wi-Fi / 热点下。` });
        return;
      }
      setPhoneSeen(hit);
      sendJson(res, 200, { ok: true, phone: hit, state: buildStatePayload() });
      return;
    }

    // v1.1 single-shot send file to phone (with transfer progress tracking)
    if (req.method === 'POST' && pathname === '/api/send-file') {
      await ensurePhoneOnlineOrWake();
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机上的「轻传」未在线，请先在手机打开「轻传」App。' });
        return;
      }

      const rawHeader = req.headers['x-file-name'];
      let decoded = 'file.bin';
      if (typeof rawHeader === 'string' && rawHeader.trim()) {
        try { decoded = decodeURIComponent(rawHeader.trim()); } catch { decoded = rawHeader.trim(); }
      }
      const safeName = sanitizeFilename(decoded);
      const rawLength = req.headers['content-length'] || req.headers['x-file-size'];
      const contentLength = (typeof rawLength === 'string' && /^\d+$/.test(rawLength.trim()))
        ? rawLength.trim()
        : '';
      const totalExpected = Number(contentLength || 0) || 0;

      const fwdHeaders = {
        'X-LiteDrop-Token': LITEDROP_TOKEN,
        'X-File-Name': encodeURIComponent(safeName),
        'Content-Type': req.headers['content-type'] || 'application/octet-stream',
      };
      if (contentLength) fwdHeaders['Content-Length'] = contentLength;

      let sentBytes = 0;
      const startedAt = Date.now();
      updateTransferState({
        active: true,
        dir: 'out',
        filename: safeName,
        totalBytes: totalExpected,
        transferredBytes: 0,
        percent: 0,
        speedBps: 0,
        startedAt,
      }, true);

      let clientAborted = false;
      const fwdResult = await new Promise((resolve) => {
        let settled = false;
        const finish = (result) => {
          if (settled) return;
          settled = true;
          req.off('aborted', onClientAbort);
          res.off('close', onResClose);
          resolve(result);
        };

        const outReq = http.request(
          {
            host: activePhone.ip,
            port: activePhone.port || DROP_PORT,
            path: '/litedrop/upload',
            method: 'POST',
            headers: fwdHeaders,
            timeout: 180_000,
          },
          (outRes) => {
            const chunks = [];
            outRes.on('data', (c) => chunks.push(c));
            outRes.on('end', () => {
              try {
                const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8'));
                finish({ status: outRes.statusCode || 500, body: parsed });
              } catch {
                finish({ status: 500, body: { ok: false, error: '手机返回异常' } });
              }
            });
            outRes.on('error', (err) => finish({ status: 502, body: { ok: false, error: `发送失败：${err.message}` } }));
          },
        );

        const onClientAbort = () => {
          clientAborted = true;
          try { req.unpipe(outReq); } catch {}
          try { outReq.destroy(); } catch {}
          finish({ status: 499, body: { ok: false, aborted: true, error: '已取消发送' } });
        };

        const onResClose = () => {
          if (!res.writableEnded && !settled) {
            onClientAbort();
          }
        };

        req.on('data', (chunk) => {
          sentBytes += chunk.length;
          const elapsedSec = Math.max(0.05, (Date.now() - startedAt) / 1000);
          updateTransferState({
            active: true,
            dir: 'out',
            filename: safeName,
            totalBytes: totalExpected,
            transferredBytes: sentBytes,
            percent: totalExpected > 0 ? Math.min(99, Math.round((sentBytes / totalExpected) * 100)) : 0,
            speedBps: Math.round(sentBytes / elapsedSec),
          });
        });

        req.on('aborted', onClientAbort);
        res.on('close', onResClose);

        outReq.on('error', (err) => {
          if (clientAborted) return;
          finish({ status: 502, body: { ok: false, error: `发送失败：${err.message}` } });
        });
        outReq.on('timeout', () => {
          try { outReq.destroy(); } catch {}
          finish({ status: 504, body: { ok: false, error: '发送超时' } });
        });
        req.pipe(outReq);
      });

      clearTransferState();
      if (clientAborted || res.destroyed || res.writableEnded) {
        return;
      }

      if (fwdResult.status === 200 && fwdResult.body?.ok) {
        const sizeNum = Number(contentLength || fwdResult.body.size || 0);
        const media = isMediaFile(safeName);
        addHistory({
          dir: 'out',
          kind: getFileKind(safeName),
          name: safeName,
          size: sizeNum,
          locationLabel: media ? '手机相册 / 轻传' : '手机下载 / 轻传',
        });
      }

      sendJson(res, fwdResult.status, fwdResult.body);
      return;
    }

    // Resumable chunked upload FROM :19876 TO phone
    if (req.method === 'POST' && pathname === '/api/upload/init') {
      await ensurePhoneOnlineOrWake();
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机上的「轻传」未在线' });
        return;
      }
      const body = await readJsonBody(req);
      const fwd = await phoneJsonRequest('/api/upload/init', { method: 'POST', bodyObj: body, timeoutMs: 15_000 });
      if (fwd.status === 200 && fwd.body?.ok) {
        const uid = sanitizeUploadId(fwd.body.uploadId || body.uploadId);
        outgoingUploads.set(uid, {
          uploadId: uid,
          name: sanitizeFilename(body.name || 'file.bin'),
          size: Number(body.size) || 0,
          relPath: body.relPath || '',
          targetDir: body.targetDir || '',
          sentBytes: Number(fwd.body.receivedBytes) || 0,
          startedAt: Date.now(),
        });
        updateTransferState({
          active: true,
          dir: 'out',
          filename: sanitizeFilename(body.name || 'file.bin'),
          totalBytes: Number(body.size) || 0,
          transferredBytes: Number(fwd.body.receivedBytes) || 0,
          percent: Number(body.size) > 0 ? Math.min(99, Math.round(((Number(fwd.body.receivedBytes) || 0) / Number(body.size)) * 100)) : 0,
          speedBps: 0,
          startedAt: Date.now(),
        }, true);
      }
      sendJson(res, fwd.status, fwd.body);
      return;
    }

    if ((req.method === 'PUT' || req.method === 'POST') && pathname === '/api/upload/chunk') {
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机未在线' });
        return;
      }
      const uid = sanitizeUploadId(reqUrl.searchParams.get('uploadId') || '');
      const meta = outgoingUploads.get(uid);
      if (meta) {
        req.on('data', (c) => {
          meta.sentBytes += c.length;
          const elapsedSec = Math.max(0.05, (Date.now() - meta.startedAt) / 1000);
          updateTransferState({
            active: true,
            dir: 'out',
            filename: meta.name,
            totalBytes: meta.size,
            transferredBytes: meta.sentBytes,
            percent: meta.size > 0 ? Math.min(99, Math.round((meta.sentBytes / meta.size) * 100)) : 0,
            speedBps: Math.round(meta.sentBytes / elapsedSec),
          });
        });
      }
      await proxyToPhone(req, res, `/api/upload/chunk${reqUrl.search}`, { timeoutMs: 120_000, method: 'PUT' });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/upload/complete') {
      if (!isPhoneOnline()) {
        clearTransferState();
        sendJson(res, 503, { ok: false, error: '手机未在线' });
        return;
      }
      const body = await readJsonBody(req);
      const uid = sanitizeUploadId(body.uploadId || '');
      const meta = outgoingUploads.get(uid);
      const fwd = await phoneJsonRequest('/api/upload/complete', { method: 'POST', bodyObj: body, timeoutMs: 120_000 });
      outgoingUploads.delete(uid);
      clearTransferState();
      if (fwd.status === 200 && fwd.body?.ok) {
        const name = meta?.name || fwd.body.name || 'file';
        const size = meta?.size || fwd.body.size || 0;
        const media = isMediaFile(name);
        addHistory({
          dir: 'out',
          kind: getFileKind(name),
          name,
          size,
          locationLabel: meta?.targetDir ? `手机目录 / ${meta.targetDir}` : (media ? '手机相册 / 轻传' : '手机下载 / 轻传'),
        });
      }
      sendJson(res, fwd.status, fwd.body);
      return;
    }

    // Text & Link Handoff to phone (/api/send-text + /api/text)
    if (req.method === 'POST' && (pathname === '/api/send-text' || pathname === '/api/text')) {
      await ensurePhoneOnlineOrWake();
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机上的「轻传」未在线，请先在手机打开「轻传」App。' });
        return;
      }
      const body = await readJsonBody(req);
      const text = typeof body.text === 'string' ? body.text : '';
      const openUrl = Boolean(body.openUrl);
      if (!text.trim()) {
        sendJson(res, 400, { ok: false, error: '请输入要发送的文字或链接' });
        return;
      }

      let fwdResult = await phoneJsonRequest('/api/text', { method: 'POST', bodyObj: { text, openUrl }, timeoutMs: 8_000 });
      if (fwdResult.status === 404) {
        fwdResult = await phoneJsonRequest('/litedrop/text', { method: 'POST', bodyObj: { text, openUrl }, timeoutMs: 8_000 });
      }

      if (fwdResult.status === 200 && fwdResult.body?.ok) {
        addHistory({
          dir: 'out',
          kind: 'text',
          name: openUrl ? '发往手机的链接（直接打开）' : '发往手机的文字',
          text,
          size: Buffer.byteLength(text, 'utf8'),
          locationLabel: openUrl ? '已发送到手机并自动打开链接' : '已自动复制到手机剪贴板',
        });
      }
      sendJson(res, fwdResult.status, fwdResult.body);
      return;
    }

    // Phone Gallery / File / Storage / Device Proxy on :19876
    if (req.method === 'GET' && pathname === '/api/phone/gallery') {
      await proxyToPhone(req, res, `/api/gallery${reqUrl.search}`, { timeoutMs: 30_000 });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/phone/photos/zip-month') {
      const ym = String(reqUrl.searchParams.get('ym') || '').trim();
      const filter = String(reqUrl.searchParams.get('filter') || 'all').trim();
      await streamPhoneMonthPhotosZip(req, res, ym, filter);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/phone/gallery/thumb') {
      await proxyToPhone(req, res, `/api/gallery/thumb${reqUrl.search}`, { timeoutMs: 20_000 });
      return;
    }

    if ((req.method === 'GET' || req.method === 'HEAD') && pathname === '/api/phone/file/stream') {
      await proxyToPhone(req, res, `/api/file/stream${reqUrl.search}`, { timeoutMs: 180_000 });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/phone/fs/list') {
      await proxyToPhone(req, res, `/api/fs/list${reqUrl.search}`, { timeoutMs: 30_000 });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/phone/fs/mkdir') {
      await proxyToPhone(req, res, '/api/fs/mkdir', { timeoutMs: 15_000 });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/phone/fs/delete') {
      await proxyToPhone(req, res, '/api/fs/delete', { timeoutMs: 30_000 });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/phone/fs/zip') {
      await proxyToPhone(req, res, '/api/fs/zip', { timeoutMs: 300_000 });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/phone/storage/audit') {
      await proxyToPhone(req, res, `/api/storage/audit${reqUrl.search}`, { timeoutMs: 90_000 });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/phone/device/ring') {
      await proxyToPhone(req, res, '/api/device/ring', { timeoutMs: 10_000 });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/phone/device/screen') {
      const body = await readJsonBody(req).catch(() => ({}));
      const action = String(body.action || 'toggle').toLowerCase();
      const serial = await getConnectedAdbSerial();
      if (serial) {
        const adb = getAdbPath();
        // 223 = KEYCODE_SLEEP, 224 = KEYCODE_WAKEUP, 26 = KEYCODE_POWER (toggle)
        const keyCode = action === 'off' ? '223' : (action === 'on' ? '224' : '26');
        const adbRes = await execCmd(adb, ['-s', serial, 'shell', 'input', 'keyevent', keyCode], 5_000);
        if (adbRes.code === 0) {
          sendJson(res, 200, { ok: true, via: 'adb', action, serial });
          return;
        }
      }
      await ensurePhoneOnlineOrWake();
      if (!isPhoneOnline()) {
        sendJson(res, 503, { ok: false, error: '手机未连接 ADB 且轻传未在线' });
        return;
      }
      const fwd = await phoneJsonRequest('/api/device/screen', { method: 'POST', bodyObj: body, timeoutMs: 8_000 });
      sendJson(res, fwd.status, fwd.body);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/phone/backup') {
      const body = await readJsonBody(req);
      const result = await handlePhoneBackup(body);
      sendJson(res, result.status, result.body);
      return;
    }

    // OCR endpoint on :19876
    if (req.method === 'POST' && pathname === '/api/ocr') {
      const body = await readJsonBody(req);
      const result = await handleOcrRequest(body);
      sendJson(res, result.status, result.body);
      return;
    }

    // Guest QR Quick Share toggle on :19876
    if (req.method === 'POST' && pathname === '/api/guest/toggle') {
      const body = await readJsonBody(req).catch(() => ({}));
      const enable = Boolean(body.enable);
      if (enable) {
        if (!guestState.enabled || !guestState.token || body.regenerate) {
          guestState.token = crypto.randomBytes(8).toString('base64url');
          guestState.createdAt = Date.now();
        }
        guestState.enabled = true;
        if (Array.isArray(body.sharePaths)) {
          guestState.sharePaths = body.sharePaths
            .filter((p) => typeof p === 'string' && p.trim())
            .map((p) => normalizeWinPath(p))
            .filter((p) => { try { return fs.statSync(p).isFile(); } catch { return false; } });
        }
      } else {
        guestState.enabled = false;
        guestState.token = '';
        guestState.sharePaths = [];
      }
      broadcastSse('state', buildStatePayload());
      sendJson(res, 200, {
        ok: true,
        guest: {
          enabled: guestState.enabled,
          url: getGuestPublicUrl(),
          token: guestState.token,
          shareCount: guestState.sharePaths.length,
        },
      });
      return;
    }

    // Pair QR Info & Speedtest on :19876
    if (req.method === 'GET' && pathname === '/api/pair/info') {
      sendJson(res, 200, buildPairInfo());
      return;
    }

    if ((req.method === 'GET' || req.method === 'HEAD') && pathname === '/api/speedtest/download') {
      await handleSpeedtestDownload(req, res, reqUrl, false);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/speedtest/upload') {
      await handleSpeedtestUpload(req, res, false);
      return;
    }

    // Remote Desktop & Win32 Bridge Proxy on :19876
    if (await handleRemoteRoutes(req, res, reqUrl, false)) return;
    if (await handleScrcpyRoutes(req, res, reqUrl, false)) return;

    // Phone Notification Mirror Config & Phone App Manager on :19876
    if (await handleNotifyRoutes(req, res, reqUrl, false)) return;
    if (await handlePhoneAppsRoutes(req, res, reqUrl, false)) return;

    // Local history thumbnail (v1.1)
    if (req.method === 'GET' && pathname === '/api/local-thumb') {
      const id = reqUrl.searchParams.get('id') || '';
      const isFull = reqUrl.searchParams.get('full') === '1';
      const hit = history.find((h) => h.id === id && h.kind === 'image' && h.localPath && fs.existsSync(h.localPath));
      if (!hit) {
        res.writeHead(404);
        res.end();
        return;
      }
      const ext = path.extname(hit.localPath).toLowerCase();
      if (!BROWSER_IMAGE_EXTS.has(ext)) {
        res.writeHead(415, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Unsupported preview format');
        return;
      }
      let stat = null;
      try {
        stat = fs.statSync(hit.localPath);
      } catch {
        res.writeHead(404);
        res.end();
        return;
      }
      const limit = isFull ? MAX_FULL_IMAGE_BYTES : MAX_THUMB_BYTES;
      if (stat.size > limit) {
        res.writeHead(413, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('Image too large for preview');
        return;
      }
      res.writeHead(200, {
        'Content-Type': MIME_MAP[ext] || 'application/octet-stream',
        'Content-Length': stat.size,
        'Cache-Control': 'private, max-age=3600',
      });
      const rs = fs.createReadStream(hit.localPath);
      rs.on('error', () => {
        try { res.destroy(); } catch {}
      });
      rs.pipe(res);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/open-folder') {
      const body = await readJsonBody(req).catch(() => ({}));
      let targetDir = PICTURES_DIR;
      if (body.target === 'downloads') targetDir = DOWNLOADS_DIR;
      else if (body.target === 'backup') targetDir = BACKUP_ROOT_DIR;
      else if (body.target === 'recordings') targetDir = SCRCPY_RECORD_DIR;
      else if (typeof body.path === 'string' && body.path.trim() && fs.existsSync(body.path.trim())) {
        const p = body.path.trim();
        try {
          if (fs.statSync(p).isFile()) {
            spawn('explorer.exe', [`/select,${p}`], { detached: true, stdio: 'ignore' }).unref();
            sendJson(res, 200, { ok: true, dir: path.dirname(p), file: p });
            return;
          }
        } catch {}
        targetDir = p;
      }
      fs.mkdirSync(targetDir, { recursive: true });
      spawn('explorer.exe', [targetDir], { detached: true, stdio: 'ignore' }).unref();
      sendJson(res, 200, { ok: true, dir: targetDir });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/clear-history') {
      history = [];
      saveHistory();
      broadcastSse('state', buildStatePayload());
      sendJson(res, 200, { ok: true });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/update/check') {
      const info = await checkLatestUpdate();
      sendJson(res, info.ok ? 200 : 502, info);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/update/apply') {
      const body = await readJsonBody(req).catch(() => ({}));
      const result = await applyPcUpdate(body || {});
      sendJson(res, result.ok ? 200 : 500, result);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/shutdown') {
      preemptActiveStreamSession();
      sendJson(res, 200, { ok: true });
      setTimeout(() => process.exit(0), 100);
      return;
    }

    sendJson(res, 404, { ok: false, error: 'Not Found' });
  } catch (err) {
    if (!res.headersSent) {
      sendJson(res, 500, { ok: false, error: err?.message || String(err) });
    } else {
      try { res.destroy(); } catch {}
    }
  }
});

// ============================================================
// 3. UDP Discovery (53318)
// ============================================================
const udp = dgram.createSocket({ type: 'udp4', reuseAddr: true });

udp.on('message', (buf, rinfo) => {
  try {
    const msg = JSON.parse(buf.toString('utf8'));
    if (msg && msg.app === 'litedrop' && msg.role === 'phone') {
      setPhoneSeen({
        ip: rinfo.address,
        name: msg.name || '我的手机',
        model: msg.model || msg.name || '我的手机',
        port: Number(msg.port) || DROP_PORT,
        version: msg.version || undefined,
        battery: typeof msg.battery === 'number' ? msg.battery : undefined,
        charging: typeof msg.charging === 'boolean' ? msg.charging : undefined,
        hasAllFilesPerm: typeof msg.hasAllFilesPerm === 'boolean' ? msg.hasAllFilesPerm : undefined,
      });
    }
  } catch {}
});

udp.on('error', () => {});

udp.bind(DROP_PORT, '0.0.0.0', () => {
  try { udp.setBroadcast(true); } catch {}
  const sendBeacon = () => {
    const pkt = Buffer.from(
      JSON.stringify({ app: 'litedrop', role: 'pc', version: APP_VERSION, name: os.hostname(), port: DROP_PORT }),
      'utf8',
    );
    for (const target of getBroadcastTargets()) {
      try { udp.send(pkt, DROP_PORT, target); } catch {}
    }
  };
  sendBeacon();
  setInterval(sendBeacon, 3000);
});

// ============================================================
// 4. UDP Sub-10ms Trackpad / Scroll Forwarder (53319 -> 127.0.0.1:19877/input)
// ============================================================
const udpInput = dgram.createSocket({ type: 'udp4', reuseAddr: true });

udpInput.on('message', (buf) => {
  try {
    const msg = JSON.parse(buf.toString('utf8'));
    if (!msg || msg.t !== LITEDROP_TOKEN) return;
    const { t: _ignored, ...rawForward } = msg;
    const forwardPayload = normalizeRemoteInputPayload(rawForward);
    if (!forwardPayload.cmd) return;
    const payloadBuf = Buffer.from(JSON.stringify(forwardPayload), 'utf8');
    const outReq = http.request({
      host: TRAY_BRIDGE_HOST,
      port: TRAY_BRIDGE_PORT,
      path: '/input',
      method: 'POST',
      agent: trayKeepAliveAgent,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': payloadBuf.length,
      },
      timeout: 500,
    }, (outRes) => {
      outRes.resume();
    });
    outReq.on('error', () => {});
    outReq.on('timeout', () => { try { outReq.destroy(); } catch {} });
    outReq.write(payloadBuf);
    outReq.end();
  } catch {}
});

udpInput.on('error', () => {});
udpInput.bind(UDP_INPUT_PORT, '0.0.0.0', () => {
  console.log(`LiteDrop UDP Input listening on 0.0.0.0:${UDP_INPUT_PORT}`);
});

// Periodic heartbeat & stale chunk cleanup
setInterval(() => {
  heartbeatTick().catch(() => {});
}, 4000);

setInterval(() => {
  syncBeaconIfNeeded().catch(() => {});
}, 20000);

setInterval(() => {
  // Clean up abandoned chunk upload sessions older than 6 hours
  const cutoff = Date.now() - 6 * 3600 * 1000;
  for (const [uid, meta] of incomingUploads.entries()) {
    if ((meta.updatedAt || meta.startedAt || 0) < cutoff) {
      incomingUploads.delete(uid);
      try { fs.rmSync(meta.sessionDir, { recursive: true, force: true }); } catch {}
    }
  }
}, 30 * 60 * 1000);

// Global crash-guard: never let transient socket/network errors kill the background daemon
process.on('uncaughtException', (err) => {
  console.error('[uncaughtException]', err && err.stack ? err.stack : err);
});
process.on('unhandledRejection', (reason) => {
  console.error('[unhandledRejection]', reason);
});
process.on('exit', () => {
  preemptActiveStreamSession();
});
process.on('SIGINT', () => {
  preemptActiveStreamSession();
  process.exit(0);
});
process.on('SIGTERM', () => {
  preemptActiveStreamSession();
  process.exit(0);
});

// ============================================================
// Auto-Update (GitHub Releases + China Mirror Fallback)
// ============================================================
let pcUpdateBusy = false;

function compareSemver(a, b) {
  const pa = String(a || '').replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const pb = String(b || '').replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const len = Math.max(pa.length, pb.length, 3);
  for (let i = 0; i < len; i++) {
    const da = pa[i] || 0;
    const db = pb[i] || 0;
    if (da !== db) return da > db ? 1 : -1;
  }
  return 0;
}

async function fetchJsonWithTimeout(url, timeoutMs = 6000) {
  const res = await fetch(url, {
    headers: { 'User-Agent': `LiteDrop-PC/${APP_VERSION}`, Accept: 'application/json' },
    signal: AbortSignal.timeout(timeoutMs),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return await res.json();
}

async function checkLatestUpdate() {
  const sources = [
    {
      name: 'jsdelivr',
      url: `https://cdn.jsdelivr.net/gh/${UPDATE_REPO}@main/latest.json?t=${Date.now()}`,
      kind: 'manifest',
      timeout: 5000,
    },
    {
      name: 'ghfast',
      url: `https://ghfast.top/https://raw.githubusercontent.com/${UPDATE_REPO}/main/latest.json?t=${Date.now()}`,
      kind: 'manifest',
      timeout: 6000,
    },
    {
      name: 'github-api',
      url: `https://api.github.com/repos/${UPDATE_REPO}/releases/latest`,
      kind: 'release',
      timeout: 7000,
    },
  ];

  let lastErr = '';
  for (const src of sources) {
    try {
      const data = await fetchJsonWithTimeout(src.url, src.timeout);
      let latestVersion = '';
      let notes = '';
      let pcZipUrl = '';
      let apkUrl = '';
      let releaseUrl = `https://github.com/${UPDATE_REPO}/releases/latest`;

      if (src.kind === 'manifest') {
        latestVersion = String(data.version || '').replace(/^v/i, '').trim();
        notes = String(data.notes || '').trim();
        pcZipUrl = String(data.pcZipUrl || '').trim();
        apkUrl = String(data.apkUrl || '').trim();
        if (data.releaseUrl) releaseUrl = String(data.releaseUrl).trim();
      } else {
        latestVersion = String(data.tag_name || '').replace(/^v/i, '').trim();
        notes = String(data.body || '').trim();
        if (data.html_url) releaseUrl = String(data.html_url).trim();
        const assets = Array.isArray(data.assets) ? data.assets : [];
        const zipAsset = assets.find((a) => /LiteDrop-PC-.*\.zip$/i.test(a.name || ''));
        const apkAsset = assets.find((a) => /LiteDrop-.*\.apk$/i.test(a.name || ''));
        if (zipAsset) pcZipUrl = zipAsset.browser_download_url || '';
        if (apkAsset) apkUrl = apkAsset.browser_download_url || '';
      }

      if (!latestVersion) continue;
      return {
        ok: true,
        source: src.name,
        currentVersion: APP_VERSION,
        latestVersion,
        hasUpdate: compareSemver(latestVersion, APP_VERSION) > 0,
        notes,
        pcZipUrl,
        apkUrl,
        releaseUrl,
      };
    } catch (e) {
      lastErr = `${src.name}: ${e?.message || e}`;
    }
  }
  return {
    ok: false,
    currentVersion: APP_VERSION,
    hasUpdate: false,
    error: lastErr || '无法连接更新服务器',
  };
}

function buildMirrorCandidates(rawUrl) {
  const u = String(rawUrl || '').trim();
  if (!u) return [];
  const list = [];
  if (u.startsWith('https://github.com/')) {
    list.push(`https://ghfast.top/${u}`);
    list.push(`https://gh-proxy.com/${u}`);
  }
  list.push(u);
  return list;
}

async function downloadZipWithFallback(rawUrl, destPath) {
  const candidates = buildMirrorCandidates(rawUrl);
  let lastErr = 'no download url';
  for (const url of candidates) {
    try {
      const res = await fetch(url, {
        headers: { 'User-Agent': `LiteDrop-PC/${APP_VERSION}` },
        redirect: 'follow',
        signal: AbortSignal.timeout(45000),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const ab = await res.arrayBuffer();
      const buf = Buffer.from(ab);
      if (buf.length < 4096 || buf[0] !== 0x50 || buf[1] !== 0x4b) {
        throw new Error('invalid zip payload');
      }
      fs.mkdirSync(path.dirname(destPath), { recursive: true });
      fs.writeFileSync(destPath, buf);
      return { ok: true, bytes: buf.length, url };
    } catch (e) {
      lastErr = `${url}: ${e?.message || e}`;
    }
  }
  return { ok: false, error: lastErr };
}

async function applyPcUpdate(body) {
  if (pcUpdateBusy) return { ok: false, error: '正在更新中，请稍候' };
  pcUpdateBusy = true;
  try {
    let pcZipUrl = String(body?.pcZipUrl || '').trim();
    let targetVersion = String(body?.version || '').trim();
    if (!pcZipUrl) {
      const info = await checkLatestUpdate();
      if (!info.ok || !info.pcZipUrl) {
        return { ok: false, error: info.error || '未找到电脑端更新包' };
      }
      pcZipUrl = info.pcZipUrl;
      targetVersion = info.latestVersion;
    }

    const workDir = path.join(os.tmpdir(), `litedrop-update-${Date.now()}`);
    const zipPath = path.join(workDir, 'LiteDrop-PC.zip');
    const dl = await downloadZipWithFallback(pcZipUrl, zipPath);
    if (!dl.ok) {
      return { ok: false, error: `下载更新包失败：${dl.error}` };
    }

    const psPath = path.join(workDir, 'apply-update.ps1');
    const escapePs = (s) => String(s).replace(/'/g, "''");
    const psScript = [
      "$ErrorActionPreference = 'SilentlyContinue'",
      `Start-Sleep -Milliseconds 800`,
      `$targetDir = '${escapePs(__dirname)}'`,
      `$zipPath = '${escapePs(zipPath)}'`,
      `$extractDir = '${escapePs(path.join(workDir, 'extracted'))}'`,
      `$nodeExe = '${escapePs(process.execPath)}'`,
      `$oldPid = ${process.pid}`,
      `$hadTray = $null -ne (Get-Process -Name PhoneStatusTray -ErrorAction SilentlyContinue)`,
      `Stop-Process -Id $oldPid -Force -ErrorAction SilentlyContinue`,
      `Stop-Process -Name PhoneStatusTray -Force -ErrorAction SilentlyContinue`,
      `Start-Sleep -Milliseconds 600`,
      `Expand-Archive -Path $zipPath -DestinationPath $extractDir -Force`,
      `$srcDir = if (Test-Path (Join-Path $extractDir 'pc\\server.mjs')) { Join-Path $extractDir 'pc' } else { $extractDir }`,
      `$allowFiles = @('server.mjs','index.html','PhoneStatusTray.cs','AudioLoopbackHelper.cs','PhoneStatusTray.exe','AudioLoopbackHelper.exe','launch.ps1','launch.vbs')`,
      `foreach ($f in $allowFiles) {`,
      `  $src = Join-Path $srcDir $f`,
      `  if (Test-Path $src) { Copy-Item -Path $src -Destination (Join-Path $targetDir $f) -Force }`,
      `}`,
      `$csc = 'C:\\Windows\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe'`,
      `if ((Test-Path $csc) -and -not (Test-Path (Join-Path $targetDir 'PhoneStatusTray.exe')) -and (Test-Path (Join-Path $targetDir 'PhoneStatusTray.cs'))) {`,
      `  & $csc /nologo /target:winexe /optimize+ /utf8output /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /out:(Join-Path $targetDir 'PhoneStatusTray.exe') (Join-Path $targetDir 'PhoneStatusTray.cs')`,
      `}`,
      `$serverJs = Join-Path $targetDir 'server.mjs'`,
      `Start-Process -FilePath $nodeExe -ArgumentList ('"' + $serverJs + '"') -WorkingDirectory $targetDir -WindowStyle Hidden`,
      `if ($hadTray -and (Test-Path (Join-Path $targetDir 'PhoneStatusTray.exe'))) {`,
      `  Start-Process -FilePath (Join-Path $targetDir 'PhoneStatusTray.exe') -WorkingDirectory $targetDir`,
      `}`,
      `Start-Sleep -Seconds 2`,
      `Remove-Item -Path '${escapePs(workDir)}' -Recurse -Force -ErrorAction SilentlyContinue`,
    ].join('\r\n');
    fs.writeFileSync(psPath, '\uFEFF' + psScript, 'utf8');

    preemptActiveStreamSession();
    const child = spawn(
      'powershell.exe',
      ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File', psPath],
      { detached: true, stdio: 'ignore', windowsHide: true },
    );
    child.unref();
    return { ok: true, updating: true, version: targetVersion || 'latest', bytes: dl.bytes };
  } catch (e) {
    pcUpdateBusy = false;
    return { ok: false, error: e?.message || String(e) };
  }
}

uiServer.on('error', (err) => {
  if (err && err.code === 'EADDRINUSE') process.exit(0);
  console.error(err);
  process.exit(1);
});

dropServer.on('error', (err) => {
  console.error('DropServer error:', err.message);
});

uiServer.listen(UI_PORT, UI_HOST, () => {
  console.log(`LiteDrop ${APP_VERSION} UI listening on http://${UI_HOST}:${UI_PORT}`);
});

dropServer.listen(DROP_PORT, '0.0.0.0', () => {
  console.log(`LiteDrop ${APP_VERSION} Receiver listening on 0.0.0.0:${DROP_PORT}`);
  probeKnownPhones({ includeDeep: true }).catch(() => {});
  syncBeaconIfNeeded().catch(() => {});
  setTimeout(() => {
    probeRemoteCapabilities(true).catch(() => {});
  }, 1500);
});
