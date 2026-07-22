const { EventEmitter } = require("node:events");
const fs = require("node:fs");
const path = require("node:path");
const { spawn } = require("node:child_process");

function findNamedFile(root, name, depth = 4) {
  if (!root || depth < 0 || !fs.existsSync(root)) return null;
  try {
    for (const entry of fs.readdirSync(root, { withFileTypes: true })) {
      const fullPath = path.join(root, entry.name);
      if (entry.isFile() && entry.name.toLowerCase() === name) return fullPath;
      if (entry.isDirectory()) {
        const found = findNamedFile(fullPath, name, depth - 1);
        if (found) return found;
      }
    }
  } catch {}
  return null;
}

class ScreenBridge extends EventEmitter {
  constructor(options = {}) {
    super();
    this.fps = options.fps || 60;
    this.width = options.width || 2560;
    this.quality = options.quality || 68;
    this.child = null;
    this.buffer = Buffer.alloc(0);
    this.frameLength = null;
    this.sequence = 0;
    this.latestFrameAt = 0;
    this.latestFrame = null;
    this.lastError = null;
    this.wanted = false;
    this.restartTimer = null;
    this.backend = null;
    this.forceLegacy = false;
    this.stderrText = "";
  }

  executable() {
    return path.join(process.env.LOCALAPPDATA || "", "Microsoft", "WindowsApps", "PadUsageMediaBridge.exe");
  }

  ffmpegExecutable() {
    const candidates = [
      process.env.PADUSAGE_FFMPEG,
      path.join(process.env.LOCALAPPDATA || "", "Microsoft", "WinGet", "Links", "ffmpeg.exe"),
    ].filter(Boolean);
    for (const candidate of candidates) if (fs.existsSync(candidate)) return candidate;
    return findNamedFile(path.join(process.env.LOCALAPPDATA || "", "Microsoft", "WinGet", "Packages"), "ffmpeg.exe");
  }

  start() {
    this.wanted = true;
    if (this.child) return;
    clearTimeout(this.restartTimer);
    this.restartTimer = null;
    const ffmpeg = this.forceLegacy ? null : this.ffmpegExecutable();
    this.backend = ffmpeg ? "ffmpeg-ddagrab" : "windows-gdi";
    const executable = ffmpeg || this.executable();
    const args = ffmpeg ? [
      "-hide_banner", "-loglevel", "warning",
      "-fflags", "nobuffer", "-flags", "low_delay",
      "-f", "lavfi", "-i", `ddagrab=framerate=${this.fps}:output_idx=0`,
      "-vf", "hwdownload,format=bgra",
      "-an", "-c:v", "mjpeg", "-pix_fmt", "yuvj420p", "-q:v", "8", "-threads", "4",
      "-flush_packets", "1", "-f", "image2pipe", "pipe:1",
    ] : ["--screen", "--fps", String(this.fps), "--width", String(this.width), "--quality", String(this.quality)];
    const child = spawn(executable, args, { stdio: ["ignore", "pipe", "pipe"], windowsHide: true });
    this.child = child;
    this.buffer = Buffer.alloc(0);
    this.frameLength = null;
    this.lastError = null;
    this.stderrText = "";
    child.stdout.on("data", (chunk) => ffmpeg ? this.onJpegData(chunk) : this.onData(chunk));
    child.stderr.on("data", (chunk) => { this.stderrText = (this.stderrText + String(chunk)).slice(-4000); });
    child.on("error", (error) => {
      this.lastError = error;
      this.emit("error-state", error);
    });
    child.on("exit", (code) => {
      if (this.child === child) this.child = null;
      if (code && !this.lastError) {
        const detail = this.stderrText.trim().split(/\r?\n/).at(-1);
        this.lastError = new Error(`${this.backend} exited (${code})${detail ? `: ${detail}` : ""}`);
        if (ffmpeg && this.wanted) this.forceLegacy = true;
      }
      if (this.wanted) this.restartTimer = setTimeout(() => this.start(), 1000);
    });
  }

  stop() {
    this.wanted = false;
    clearTimeout(this.restartTimer);
    this.restartTimer = null;
    if (this.child) this.child.kill();
    this.child = null;
    this.buffer = Buffer.alloc(0);
    this.frameLength = null;
  }

  onData(chunk) {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : chunk;
    while (true) {
      if (this.frameLength === null) {
        if (this.buffer.length < 4) return;
        this.frameLength = this.buffer.readInt32LE(0);
        this.buffer = this.buffer.subarray(4);
        if (this.frameLength < 1024 || this.frameLength > 8 * 1024 * 1024) {
          this.lastError = new Error("Invalid screen frame length");
          this.stop();
          return;
        }
      }
      if (this.buffer.length < this.frameLength) return;
      const frame = Buffer.from(this.buffer.subarray(0, this.frameLength));
      this.buffer = this.buffer.subarray(this.frameLength);
      this.frameLength = null;
      this.emitFrame(frame);
    }
  }

  onJpegData(chunk) {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : chunk;
    while (true) {
      const start = this.buffer.indexOf(Buffer.from([0xff, 0xd8]));
      if (start < 0) {
        this.buffer = this.buffer.subarray(Math.max(0, this.buffer.length - 1));
        return;
      }
      if (start > 0) this.buffer = this.buffer.subarray(start);
      const end = this.buffer.indexOf(Buffer.from([0xff, 0xd9]), 2);
      if (end < 0) {
        if (this.buffer.length > 16 * 1024 * 1024) {
          this.lastError = new Error("FFmpeg JPEG frame exceeded 16 MB");
          this.stop();
        }
        return;
      }
      const frame = Buffer.from(this.buffer.subarray(0, end + 2));
      this.buffer = this.buffer.subarray(end + 2);
      this.emitFrame(frame);
    }
  }

  emitFrame(frame) {
    this.sequence += 1;
    this.latestFrameAt = Date.now();
    this.latestFrame = { data: frame, sequence: this.sequence, capturedAt: this.latestFrameAt };
    this.emit("frame", this.latestFrame);
  }

  status(clients) {
    return {
      available: Boolean(this.child),
      clients,
      fps: this.fps,
      width: this.width,
      quality: this.quality,
      backend: this.backend,
      sequence: this.sequence,
      latestFrameAt: this.latestFrameAt,
      error: this.lastError?.message || null,
    };
  }
}

module.exports = { ScreenBridge };
