const path = require("node:path");
const readline = require("node:readline");
const { spawn } = require("node:child_process");

class MediaBridge {
  constructor() {
    this.child = null;
    this.nextId = 1;
    this.pending = new Map();
    this.lastError = null;
  }

  executable() {
    const windowsApps = path.join(process.env.LOCALAPPDATA || "", "Microsoft", "WindowsApps");
    return path.join(windowsApps, "PadUsageMediaBridge.exe");
  }

  start() {
    if (this.child) return;
    const child = spawn(this.executable(), [], {
      stdio: ["pipe", "pipe", "pipe"],
      windowsHide: true,
    });
    this.child = child;
    this.lastError = null;
    const lines = readline.createInterface({ input: child.stdout });
    lines.on("line", (line) => this.onLine(line));
    child.stderr.on("data", () => {});
    child.on("error", (error) => {
      this.lastError = error;
      this.failAll(error);
      if (this.child === child) this.child = null;
    });
    child.on("exit", (code) => {
      const error = new Error(`PadUsage Media Bridge exited (${code ?? "unknown"})`);
      this.lastError = error;
      this.failAll(error);
      if (this.child === child) this.child = null;
    });
  }

  stop() {
    if (!this.child) return;
    this.child.kill();
    this.child = null;
  }

  request(action, timeoutMs = 8000) {
    this.start();
    if (!this.child) return Promise.reject(this.lastError || new Error("PadUsage Media Bridge is not installed"));
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error("PadUsage Media Bridge request timed out"));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      this.child.stdin.write(`${JSON.stringify({ id, action })}\n`, (error) => {
        if (!error) return;
        clearTimeout(timer);
        this.pending.delete(id);
        reject(error);
      });
    });
  }

  onLine(line) {
    let message;
    try { message = JSON.parse(line.replace(/^\uFEFF/, "")); }
    catch { return; }
    const pending = this.pending.get(Number(message.id));
    if (!pending) return;
    clearTimeout(pending.timer);
    this.pending.delete(Number(message.id));
    if (message.ok) pending.resolve(message.state);
    else pending.reject(new Error(message.error || "PadUsage Media Bridge failed"));
  }

  failAll(error) {
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timer);
      pending.reject(error);
    }
    this.pending.clear();
  }
}

module.exports = { MediaBridge };
