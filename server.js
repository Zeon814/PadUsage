const http = require("node:http");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { execFile } = require("node:child_process");

const PORT = Number(process.env.PADUSAGE_PORT || 8787);
const HOST = process.env.PADUSAGE_HOST || "127.0.0.1";
let terminalCwd = __dirname;

const state = {
  gpu: null,
  disks: [],
  network: { downloadBps: 0, uploadBps: 0, adapters: [] },
  networkPrevious: new Map(),
  networkTimestamp: 0,
  cpuPrevious: null,
  cpuPercent: 0,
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

function runTerminal(command) {
  return new Promise((resolve) => {
    const marker = `__PADUSAGE_CWD_${Date.now()}__`;
    const escapedCwd = terminalCwd.replaceAll("'", "''");
    const script = [
      "$ProgressPreference = 'SilentlyContinue'",
      `Set-Location -LiteralPath '${escapedCwd}'`,
      command,
      `Write-Output '${marker}'`,
      "(Get-Location).Path",
    ].join("\n");

    execFile(
      "powershell.exe",
      ["-NoLogo", "-NoProfile", "-NonInteractive", "-Command", script],
      { timeout: 30_000, windowsHide: true, encoding: "utf8", maxBuffer: 1024 * 1024 },
      (error, stdout = "", stderr = "") => {
        const markerIndex = stdout.lastIndexOf(marker);
        let output = stdout;
        if (markerIndex >= 0) {
          const cwdLine = stdout.slice(markerIndex + marker.length).trim().split(/\r?\n/)[0];
          if (cwdLine && path.isAbsolute(cwdLine)) terminalCwd = cwdLine;
          output = stdout.slice(0, markerIndex).trimEnd();
        }
        resolve({
          cwd: terminalCwd,
          output,
          error: stderr.trim() || (error ? error.message : ""),
          timedOut: Boolean(error?.killed),
        });
      }
    );
  });
}

function isLoopback(request) {
  const address = request.socket.remoteAddress || "";
  return address === "127.0.0.1" || address === "::1" || address === "::ffff:127.0.0.1";
}

function sendJson(response, statusCode, value) {
  response.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
  });
  response.end(JSON.stringify(value));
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
    codex: state.codex,
    uptimeSeconds: os.uptime(),
    loadAverage: os.loadavg(),
  };
}

const server = http.createServer((request, response) => {
  if (request.url === "/api/terminal/status") {
    sendJson(response, 200, { enabled: isLoopback(request), cwd: isLoopback(request) ? terminalCwd : null });
    return;
  }
  if (request.url === "/api/terminal" && request.method === "POST") {
    if (!isLoopback(request)) {
      sendJson(response, 403, { error: "终端仅允许从电脑本机的 localhost 使用。" });
      return;
    }

    let body = "";
    request.setEncoding("utf8");
    request.on("data", (chunk) => {
      body += chunk;
      if (body.length > 16_384) request.destroy();
    });
    request.on("end", async () => {
      try {
        const payload = JSON.parse(body || "{}");
        const command = String(payload.command || "").trim();
        if (!command) {
          sendJson(response, 400, { error: "命令不能为空。" });
          return;
        }
        sendJson(response, 200, await runTerminal(command));
      } catch (error) {
        sendJson(response, 400, { error: error.message || "无法执行命令。" });
      }
    });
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
  sendJson(response, 404, { error: "Not found" });
});

updateCpu();
updateGpu();
updateNetwork();
updateDisks();
updateCodex();
setInterval(updateCpu, 1000).unref();
setInterval(updateGpu, 2000).unref();
setInterval(updateNetwork, 1500).unref();
setInterval(updateDisks, 15000).unref();
setInterval(updateCodex, 1500).unref();

server.listen(PORT, HOST, () => {
  console.log(`PadUsage service: http://localhost:${PORT}`);
  console.log("Connect the Android app with: adb reverse tcp:8787 tcp:8787");
});
