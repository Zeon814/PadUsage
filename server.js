const http = require("node:http");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { execFile } = require("node:child_process");
const { CodexBridge } = require("./codex-bridge");
const { MediaBridge } = require("./media-bridge");
const { ScreenBridge } = require("./screen-bridge");

const PORT = Number(process.env.PADUSAGE_PORT || 8787);
const HOST = process.env.PADUSAGE_HOST || "127.0.0.1";
const codexBridge = new CodexBridge({ cwd: __dirname });
const mediaBridge = new MediaBridge();
const screenBridge = new ScreenBridge({ fps: 60, width: 2560, quality: 68 });
const screenClients = new Set();
const screenPullClients = new Set();
let screenStopTimer = null;

function scheduleScreenStop() {
  if (screenClients.size || screenPullClients.size || screenStopTimer) return;
  screenStopTimer = setTimeout(() => {
    screenStopTimer = null;
    if (!screenClients.size && !screenPullClients.size) screenBridge.stop();
  }, 2000);
}

screenBridge.on("frame", (frame) => {
  const header = Buffer.from(
    `--padusageframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.data.length}\r\n` +
    `X-Sequence: ${frame.sequence}\r\nX-Captured-At: ${frame.capturedAt}\r\n\r\n`
  );
  for (const client of screenClients) {
    if (client.blocked || client.response.destroyed || client.response.writableEnded) continue;
    try {
      client.response.write(header);
      const ready = client.response.write(frame.data);
      client.response.write("\r\n");
      if (!ready) {
        client.blocked = true;
        client.response.once("drain", () => { client.blocked = false; });
      }
    } catch {
      client.response.destroy();
    }
  }
});

function addScreenClient(request, response) {
  clearTimeout(screenStopTimer);
  screenStopTimer = null;
  request.socket.setTimeout(0);
  request.socket.setNoDelay(true);
  response.writeHead(200, {
    "Content-Type": "multipart/x-mixed-replace; boundary=padusageframe",
    "Cache-Control": "no-store, no-cache, must-revalidate",
    "Connection": "keep-alive",
    "Access-Control-Allow-Origin": "*",
  });
  response.flushHeaders();
  const client = { response, blocked: false };
  screenClients.add(client);
  screenBridge.start();
  const remove = () => {
    screenClients.delete(client);
    scheduleScreenStop();
  };
  request.on("close", remove);
  response.on("close", remove);
}

function sendLatestScreenFrame(request, response) {
  clearTimeout(screenStopTimer);
  screenStopTimer = null;
  request.socket.setNoDelay(true);
  const url = new URL(request.url, `http://${request.headers.host || "localhost"}`);
  const after = Number(url.searchParams.get("after") || 0);
  const client = { response };
  screenPullClients.add(client);
  screenBridge.start();

  let timer = null;
  const finish = (frame) => {
    if (!screenPullClients.delete(client)) return;
    clearTimeout(timer);
    screenBridge.off("frame", onFrame);
    if (!response.destroyed && !response.writableEnded && frame) {
      response.writeHead(200, {
        "Content-Type": "image/jpeg",
        "Content-Length": frame.data.length,
        "X-Sequence": frame.sequence,
        "X-Captured-At": frame.capturedAt,
        "X-Server-Sent-At": Date.now(),
        "Cache-Control": "no-store, no-cache, must-revalidate",
        "Access-Control-Allow-Origin": "*",
      });
      response.end(frame.data);
    }
    scheduleScreenStop();
  };
  const onFrame = (frame) => {
    if (frame.sequence > after) finish(frame);
  };
  screenBridge.on("frame", onFrame);
  const latest = screenBridge.latestFrame;
  if (latest && latest.sequence > after) {
    finish(latest);
    return;
  }
  timer = setTimeout(() => finish(screenBridge.latestFrame), 1000);
  response.on("close", () => {
    if (!response.writableEnded) finish(null);
  });
}

const state = {
  gpu: null,
  disks: [],
  network: { downloadBps: 0, uploadBps: 0, adapters: [] },
  networkPrevious: new Map(),
  networkTimestamp: 0,
  cpuPrevious: null,
  cpuPercent: 0,
  appleMusic: { available: false, source: "Apple Music", playbackStatus: "Closed" },
  appleMusicUpdating: false,
  appleMusicFailures: 0,
  appleMusicKey: "",
  appleMusicArtwork: null,
  appleMusicArtworkType: "image/jpeg",
  appleMusicArtworkVersion: 0,
  appleMusicLyrics: { status: "idle", synced: false, source: "LRCLIB", lines: [] },
  codex: {
    status: "未检测到",
    weeklyRemaining: null,
    resetAt: null,
    contextRemaining: null,
    activeTasks: 0,
    sessionStartedAt: null,
    plan: null,
  },
};

function run(command, args, timeout = 4000) {
  return new Promise((resolve, reject) => {
    execFile(command, args, { timeout, windowsHide: true, encoding: "utf8" }, (error, stdout) => {
      if (error) return reject(error);
      resolve(stdout.trim());
    });
  });
}

function sendJson(response, statusCode, value) {
  response.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
  });
  response.end(JSON.stringify(value));
}

function readJsonBody(request, maximumBytes = 64 * 1024) {
  return new Promise((resolve, reject) => {
    let body = "";
    request.setEncoding("utf8");
    request.on("data", (chunk) => {
      body += chunk;
      if (body.length > maximumBytes) {
        reject(new Error("Request body is too large"));
        request.destroy();
      }
    });
    request.on("end", () => {
      try { resolve(JSON.parse(body || "{}")); }
      catch { reject(new Error("Invalid JSON body")); }
    });
    request.on("error", reject);
  });
}

function cpuTimes() {
  return os.cpus().reduce(
    (total, cpu) => {
      const times = cpu.times;
      total.idle += times.idle;
      total.all += times.user + times.nice + times.sys + times.idle + times.irq;
      return total;
    },
    { idle: 0, all: 0 }
  );
}

function updateCpu() {
  const current = cpuTimes();
  if (state.cpuPrevious) {
    const idleDelta = current.idle - state.cpuPrevious.idle;
    const allDelta = current.all - state.cpuPrevious.all;
    state.cpuPercent = allDelta > 0 ? Math.max(0, Math.min(100, (1 - idleDelta / allDelta) * 100)) : 0;
  }
  state.cpuPrevious = current;
}

async function updateGpu() {
  try {
    const output = await run("nvidia-smi", [
      "--query-gpu=name,utilization.gpu,temperature.gpu,memory.used,memory.total,power.draw",
      "--format=csv,noheader,nounits",
    ]);
    const [name, usage, temperature, memoryUsed, memoryTotal, power] = output.split(",").map((part) => part.trim());
    state.gpu = {
      name,
      usage: Number(usage),
      temperature: Number(temperature),
      memoryUsedMb: Number(memoryUsed),
      memoryTotalMb: Number(memoryTotal),
      powerW: Number(power),
    };
  } catch {
    state.gpu = null;
  }
}

async function updateNetwork() {
  const script = [
    "$items = Get-NetAdapter | Where-Object { $_.Status -eq 'Up' -and $_.HardwareInterface } | ForEach-Object {",
    "  $stats = Get-NetAdapterStatistics -Name $_.Name",
    "  [PSCustomObject]@{ Name=$_.Name; Received=[double]$stats.ReceivedBytes; Sent=[double]$stats.SentBytes }",
    "}",
    "$items | ConvertTo-Json -Compress",
  ].join("\n");

  try {
    const output = await run("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command", script], 6000);
    if (!output) return;
    let adapters = JSON.parse(output);
    if (!Array.isArray(adapters)) adapters = [adapters];

    const now = Date.now();
    const elapsed = state.networkTimestamp ? (now - state.networkTimestamp) / 1000 : 0;
    let downloadBps = 0;
    let uploadBps = 0;

    for (const adapter of adapters) {
      const previous = state.networkPrevious.get(adapter.Name);
      if (previous && elapsed > 0) {
        downloadBps += Math.max(0, (adapter.Received - previous.received) / elapsed);
        uploadBps += Math.max(0, (adapter.Sent - previous.sent) / elapsed);
      }
      state.networkPrevious.set(adapter.Name, { received: adapter.Received, sent: adapter.Sent });
    }

    state.networkTimestamp = now;
    state.network = {
      downloadBps,
      uploadBps,
      adapters: adapters.map((adapter) => adapter.Name),
    };
  } catch {
    // Keep the last valid sample when PowerShell is temporarily busy.
  }
}

async function updateDisks() {
  const script = [
    "Get-CimInstance Win32_LogicalDisk -Filter \"DriveType=3\" | ForEach-Object {",
    "  [PSCustomObject]@{ Name=$_.DeviceID; Size=[double]$_.Size; Free=[double]$_.FreeSpace; Label=$_.VolumeName }",
    "} | ConvertTo-Json -Compress",
  ].join("\n");

  try {
    const output = await run("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command", script], 6000);
    if (!output) return;
    let disks = JSON.parse(output);
    if (!Array.isArray(disks)) disks = [disks];
    state.disks = disks.map((disk) => ({
      name: disk.Name,
      label: disk.Label || "Local Disk",
      size: disk.Size,
      free: disk.Free,
      usedPercent: disk.Size ? ((disk.Size - disk.Free) / disk.Size) * 100 : 0,
    }));
  } catch {
    state.disks = [];
  }
}

async function updateAppleMusic(action = "status") {
  if (state.appleMusicUpdating && action === "status") return state.appleMusic;
  state.appleMusicUpdating = true;
  try {
    const music = await mediaBridge.request(action, action === "status" ? 8000 : 12000);
    const previousMusic = state.appleMusic;
    if (
      music.available && music.playbackStatus === "Playing" &&
      previousMusic.available && previousMusic.playbackStatus === "Playing" &&
      previousMusic.title === music.title &&
      Math.abs(Number(previousMusic.durationMs || 0) - Number(music.durationMs || 0)) <= 2000
    ) {
      const previousAnchor = Number(previousMusic.observedAtMs || previousMusic.sampledAt || Date.now());
      const currentAnchor = Number(music.observedAtMs || Date.now());
      const expectedPosition = Number(previousMusic.positionMs || 0) + Math.max(0, currentAnchor - previousAnchor);
      const reportedPosition = Number(music.positionMs || 0);
      if (Math.abs(expectedPosition - reportedPosition) <= 4000) {
        music.positionMs = Math.min(Number(music.durationMs || Infinity), expectedPosition);
        music.positionSeconds = Math.floor(music.positionMs / 1000);
      }
    }
    music.sampledAt = Date.now();
    delete music.artworkBase64;
    delete music.artworkContentType;
    state.appleMusic = music;
    state.appleMusicFailures = 0;
    const key = music.available ? [music.title, music.artist, music.durationSeconds].join("\u0000") : "";
    if (key !== state.appleMusicKey) {
      state.appleMusicKey = key;
      state.appleMusicArtwork = null;
      state.appleMusicArtworkVersion += 1;
      state.appleMusicLyrics = key
        ? { status: "loading", synced: false, source: "LRCLIB", lines: [] }
        : { status: "idle", synced: false, source: "LRCLIB", lines: [] };
      if (key) refreshAppleMusicAssets({ ...music }, key);
    }
  } catch (error) {
    state.appleMusicFailures += 1;
    if (!state.appleMusic.available || state.appleMusicFailures >= 3) {
      state.appleMusic = {
        available: false,
        source: "Apple Music",
        playbackStatus: "Unavailable",
        error: error.message,
      };
    } else {
      state.appleMusic = { ...state.appleMusic, transientError: error.message };
    }
  } finally {
    state.appleMusicUpdating = false;
  }
  return state.appleMusic;
}

function parseSyncedLyrics(value) {
  const lines = [];
  for (const raw of String(value || "").split(/\r?\n/)) {
    const match = raw.match(/^\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?\]\s*(.*)$/);
    if (!match) continue;
    const fraction = Number((match[3] || "0").padEnd(3, "0").slice(0, 3));
    lines.push({ timeMs: (Number(match[1]) * 60 + Number(match[2])) * 1000 + fraction, text: match[4] || "♪" });
  }
  return lines.sort((a, b) => a.timeMs - b.timeMs);
}

async function fetchLyrics(music) {
  const title = String(music.title || "").trim();
  const artist = String(music.artist || "").split(/\s+[—–]\s+/)[0].trim();
  if (!title) return { status: "not_found", synced: false, source: "LRCLIB", lines: [] };
  const query = new URLSearchParams({ track_name: title });
  if (artist) query.set("artist_name", artist);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 9000);
  try {
    const response = await fetch(`https://lrclib.net/api/search?${query}`, {
      headers: { "User-Agent": "PadUsage/1.3.0 (https://github.com/Zeon814/PadUsage)" },
      signal: controller.signal,
    });
    if (!response.ok) throw new Error(`LRCLIB HTTP ${response.status}`);
    const candidates = await response.json();
    if (!Array.isArray(candidates) || !candidates.length) {
      return { status: "not_found", synced: false, source: "LRCLIB", lines: [] };
    }
    const normalize = (value) => String(value || "")
      .normalize("NFKC")
      .toLocaleLowerCase()
      .replace(/[\s\p{P}\p{S}]+/gu, "");
    const normalizedTitle = normalize(title);
    const normalizedArtist = normalize(artist);
    const duration = Number(music.durationSeconds || 0);
    const reliable = candidates.filter((candidate) => {
      const candidateTitle = normalize(candidate.trackName);
      const candidateArtist = normalize(candidate.artistName);
      const durationDifference = Math.abs(Number(candidate.duration || 0) - duration);
      const titleMatches = candidateTitle === normalizedTitle;
      const artistMatches = candidateArtist === normalizedArtist ||
        candidateArtist.includes(normalizedArtist) || normalizedArtist.includes(candidateArtist);
      return titleMatches && artistMatches && (!duration || durationDifference <= 4);
    });
    reliable.sort((a, b) => {
      const syncDifference = Number(Boolean(b.syncedLyrics)) - Number(Boolean(a.syncedLyrics));
      if (syncDifference) return syncDifference;
      return Math.abs(Number(a.duration || 0) - duration) - Math.abs(Number(b.duration || 0) - duration);
    });
    const match = reliable[0];
    if (!match) return { status: "not_found", synced: false, source: "LRCLIB", lines: [] };
    const synced = parseSyncedLyrics(match.syncedLyrics);
    const matchInfo = { trackName: match.trackName, artistName: match.artistName, duration: match.duration };
    if (synced.length) return { status: "found", synced: true, source: "LRCLIB", match: matchInfo, lines: synced };
    const plain = String(match.plainLyrics || "").split(/\r?\n/).filter(Boolean).map((text) => ({ timeMs: -1, text }));
    return { status: plain.length ? "found" : "not_found", synced: false, source: "LRCLIB", match: matchInfo, lines: plain };
  } finally {
    clearTimeout(timer);
  }
}

async function refreshAppleMusicAssets(music, key) {
  const artwork = mediaBridge.request("artwork", 12_000).catch(() => null);
  const lyrics = fetchLyrics(music).catch((error) => ({
    status: "error", synced: false, source: "LRCLIB", lines: [], error: error.message,
  }));
  const [directArtwork, lyricsResult] = await Promise.all([artwork, lyrics]);
  if (state.appleMusicKey !== key) return;
  if (directArtwork?.artworkBase64) {
    state.appleMusicArtwork = Buffer.from(directArtwork.artworkBase64, "base64");
    state.appleMusicArtworkType = directArtwork.artworkContentType || "image/jpeg";
    state.appleMusicArtworkVersion += 1;
  }
  state.appleMusicLyrics = lyricsResult;
}

function appleMusicState(includeLyrics = true) {
  const now = Date.now();
  const music = { ...state.appleMusic };
  if (music.available && music.playbackStatus === "Playing" && Number.isFinite(Number(music.positionMs))) {
    const anchor = Number(music.observedAtMs || music.sampledAt || now);
    const elapsed = Math.max(0, Math.min(30_000, now - anchor));
    const duration = Number(music.durationMs || 0);
    music.positionMs = Math.max(0, Number(music.positionMs) + elapsed);
    if (duration > 0) music.positionMs = Math.min(duration, music.positionMs);
    music.positionSeconds = Math.floor(music.positionMs / 1000);
  }
  music.sampledAt = now;
  const result = {
    ...music,
    artworkVersion: state.appleMusicArtworkVersion,
    hasArtwork: Boolean(state.appleMusicArtwork),
  };
  if (includeLyrics) result.lyrics = state.appleMusicLyrics;
  return result;
}

function readTail(filePath, maximumBytes = 768 * 1024) {
  const descriptor = fs.openSync(filePath, "r");
  try {
    const size = fs.fstatSync(descriptor).size;
    const start = Math.max(0, size - maximumBytes);
    const buffer = Buffer.alloc(size - start);
    fs.readSync(descriptor, buffer, 0, buffer.length, start);
    return buffer.toString("utf8");
  } finally {
    fs.closeSync(descriptor);
  }
}

function recentCodexSessionFiles() {
  const root = path.join(os.homedir(), ".codex", "sessions");
  const now = new Date();
  const directories = [];
  for (let offset = 0; offset < 2; offset += 1) {
    const day = new Date(now);
    day.setDate(now.getDate() - offset);
    directories.push(path.join(
      root,
      String(day.getFullYear()),
      String(day.getMonth() + 1).padStart(2, "0"),
      String(day.getDate()).padStart(2, "0")
    ));
  }

  const files = [];
  for (const directory of directories) {
    try {
      for (const name of fs.readdirSync(directory)) {
        if (!name.endsWith(".jsonl")) continue;
        const filePath = path.join(directory, name);
        const stats = fs.statSync(filePath);
        files.push({ filePath, mtimeMs: stats.mtimeMs, birthtimeMs: stats.birthtimeMs });
      }
    } catch {
      // A date folder may not exist when Codex has not been used that day.
    }
  }
  return files.sort((a, b) => b.mtimeMs - a.mtimeMs);
}

function updateCodex() {
  try {
    const files = recentCodexSessionFiles();
    const now = Date.now();
    const activeTasks = files.filter((file) => now - file.mtimeMs < 90_000).length;
    let latest = null;

    for (const file of files.slice(0, 12)) {
      const lines = readTail(file.filePath).split(/\r?\n/).reverse();
      for (const line of lines) {
        if (!line.includes('"type":"token_count"')) continue;
        try {
          const event = JSON.parse(line);
          if (event?.payload?.type !== "token_count") continue;
          latest = { event, file };
          break;
        } catch {
          // Ignore a line that was being appended while it was read.
        }
      }
      if (latest) break;
    }

    if (!latest) {
      state.codex = { ...state.codex, status: files.length ? "待机" : "未检测到", activeTasks };
      return;
    }

    const info = latest.event.payload.info || {};
    const limits = latest.event.payload.rate_limits || {};
    const primary = limits.primary || null;
    const lastUsage = info.last_token_usage || null;
    const contextWindow = Number(info.model_context_window || 0);
    const contextUsed = lastUsage && contextWindow ? (Number(lastUsage.total_tokens || 0) / contextWindow) * 100 : null;

    state.codex = {
      status: activeTasks > 0 ? "工作中" : "待机",
      weeklyRemaining: primary ? Math.max(0, 100 - Number(primary.used_percent || 0)) : null,
      resetAt: primary?.resets_at ? Number(primary.resets_at) * 1000 : null,
      contextRemaining: contextUsed === null ? null : Math.max(0, 100 - contextUsed),
      activeTasks,
      sessionStartedAt: latest.file.birthtimeMs || null,
      plan: limits.plan_type || null,
    };
  } catch {
    state.codex = { ...state.codex, status: "读取失败" };
  }
}

function localAddresses() {
  const addresses = [];
  for (const entries of Object.values(os.networkInterfaces())) {
    for (const address of entries || []) {
      if (address.family === "IPv4" && !address.internal) addresses.push(address.address);
    }
  }
  const priority = (address) => {
    if (/^192\.168\./.test(address)) return 0;
    if (/^10\./.test(address)) return 1;
    const match = address.match(/^172\.(\d+)\./);
    if (match && Number(match[1]) >= 16 && Number(match[1]) <= 31) return 2;
    if (/^198\.18\./.test(address)) return 9;
    return 5;
  };
  return addresses.sort((a, b) => priority(a) - priority(b));
}

function metrics() {
  const totalMemory = os.totalmem();
  const freeMemory = os.freemem();
  const cpus = os.cpus();
  const averageClock = cpus.length ? cpus.reduce((sum, cpu) => sum + cpu.speed, 0) / cpus.length : 0;
  return {
    timestamp: Date.now(),
    host: os.hostname(),
    platform: `${os.type()} ${os.release()}`,
    addresses: localAddresses(),
    cpu: {
      model: cpus[0]?.model || "CPU",
      cores: cpus.length,
      usage: state.cpuPercent,
      clockMhz: averageClock,
    },
    memory: {
      total: totalMemory,
      used: totalMemory - freeMemory,
      usage: totalMemory ? ((totalMemory - freeMemory) / totalMemory) * 100 : 0,
    },
    gpu: state.gpu,
    network: state.network,
    disks: state.disks,
    appleMusic: appleMusicState(false),
    codex: state.codex,
    uptimeSeconds: os.uptime(),
    loadAverage: os.loadavg(),
  };
}

const server = http.createServer(async (request, response) => {
  if (request.url.startsWith("/api/screen/frame") && request.method === "GET") {
    sendLatestScreenFrame(request, response);
    return;
  }

  if (request.url === "/api/screen/stream" && request.method === "GET") {
    addScreenClient(request, response);
    return;
  }

  if (request.url === "/api/screen/status" && request.method === "GET") {
    sendJson(response, 200, screenBridge.status(screenClients.size + screenPullClients.size));
    return;
  }

  if (request.url === "/api/metrics") {
    response.writeHead(200, {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "Access-Control-Allow-Origin": "*",
    });
    response.end(JSON.stringify(metrics()));
    return;
  }

  if (request.url === "/api/codex/control/state" && request.method === "GET") {
    sendJson(response, 200, codexBridge.getState());
    return;
  }

  if (request.url === "/api/apple-music/state" && request.method === "GET") {
    sendJson(response, 200, appleMusicState());
    return;
  }

  if (request.url === "/api/apple-music/artwork" && request.method === "GET") {
    if (!state.appleMusicArtwork) {
      sendJson(response, 404, { error: "Artwork not available" });
      return;
    }
    response.writeHead(200, {
      "Content-Type": state.appleMusicArtworkType,
      "Content-Length": state.appleMusicArtwork.length,
      "Cache-Control": "no-store",
    });
    response.end(state.appleMusicArtwork);
    return;
  }

  if (request.url === "/api/apple-music/control" && request.method === "POST") {
    try {
      const body = await readJsonBody(request);
      const action = String(body.action || "");
      if (!["toggle", "next", "previous"].includes(action)) throw new Error("Unsupported Apple Music action");
      await updateAppleMusic(action);
      sendJson(response, 200, appleMusicState());
    } catch (error) {
      sendJson(response, 400, { error: error.message || "Apple Music control failed" });
    }
    return;
  }

  const controlRoutes = {
    "/api/codex/control/thread": (body) => codexBridge.selectThread(String(body.threadId || "")),
    "/api/codex/control/new": () => codexBridge.newThread(),
    "/api/codex/control/model": (body) => codexBridge.setModel(String(body.model || "")),
    "/api/codex/control/prompt": (body) => codexBridge.sendPrompt(String(body.text || "")),
    "/api/codex/control/approval": (body) => codexBridge.answerApproval(String(body.requestId || ""), String(body.decision || "decline")),
    "/api/codex/control/interrupt": () => codexBridge.interrupt(),
    "/api/codex/control/refresh": async () => { await codexBridge.refresh(); return codexBridge.getState(); },
  };
  if (request.method === "POST" && controlRoutes[request.url]) {
    try {
      const body = await readJsonBody(request);
      sendJson(response, 200, await controlRoutes[request.url](body));
    } catch (error) {
      sendJson(response, 400, { error: error.message || "Codex control request failed" });
    }
    return;
  }
  sendJson(response, 404, { error: "Not found" });
});

updateCpu();
updateGpu();
updateNetwork();
updateDisks();
updateAppleMusic();
updateCodex();
codexBridge.start();
mediaBridge.start();
setInterval(updateCpu, 1000).unref();
setInterval(updateGpu, 2000).unref();
setInterval(updateNetwork, 1500).unref();
setInterval(updateDisks, 15000).unref();
setInterval(updateAppleMusic, 2500).unref();
setInterval(updateCodex, 1500).unref();

server.listen(PORT, HOST, () => {
  console.log(`PadUsage service: http://localhost:${PORT}`);
  console.log("Connect the Android app with: adb reverse tcp:8787 tcp:8787");
});

process.on("SIGINT", () => {
  codexBridge.stop();
  mediaBridge.stop();
  screenBridge.stop();
  server.close(() => process.exit(0));
});
