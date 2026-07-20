const { spawn } = require("node:child_process");
const readline = require("node:readline");

class CodexBridge {
  constructor(options = {}) {
    this.cwd = options.cwd || process.cwd();
    this.process = null;
    this.nextId = 1;
    this.pending = new Map();
    this.pendingApprovals = new Map();
    this.loadedThreads = new Set();
    this.streaming = new Map();
    this.refreshTimer = null;
    this.restartTimer = null;
    this.refreshing = false;
    this.state = {
      connected: false,
      status: "starting",
      error: null,
      threads: [],
      selectedThreadId: null,
      selectedThread: null,
      messages: [],
      models: [],
      selectedModel: null,
      activeTurnId: null,
      approvals: [],
      protocolExperimental: true,
    };
  }

  start() {
    if (this.process) return;
    const child = spawn("codex", ["app-server", "--stdio"], {
      cwd: this.cwd,
      windowsHide: true,
      shell: process.platform === "win32",
      stdio: ["pipe", "pipe", "pipe"],
    });
    this.process = child;
    this.state.status = "starting";
    this.state.error = null;

    const lines = readline.createInterface({ input: child.stdout });
    lines.on("line", (line) => {
      if (!line.trim()) return;
      try { this.handleMessage(JSON.parse(line)); }
      catch (error) { this.state.error = `Codex protocol: ${error.message}`; }
    });
    child.stderr.on("data", (chunk) => {
      const text = String(chunk).trim();
      if (text && !text.startsWith("WARNING:")) this.state.error = text.slice(-600);
    });
    child.on("error", (error) => this.handleExit(error));
    child.on("exit", (code) => this.handleExit(new Error(`Codex app-server exited (${code})`)));

    this.request("initialize", {
      clientInfo: { name: "PadUsage", title: "PadUsage Android Controller", version: "1.2.0" },
      capabilities: { experimentalApi: true },
    }, 15_000).then(async () => {
      this.notify("initialized", {});
      this.state.connected = true;
      this.state.status = "ready";
      await this.refreshCatalog();
      this.refreshTimer = setInterval(() => this.refresh(), 3000);
      this.refreshTimer.unref();
    }).catch((error) => this.handleExit(error));
  }

  stop() {
    clearInterval(this.refreshTimer);
    clearTimeout(this.restartTimer);
    this.refreshTimer = null;
    this.restartTimer = null;
    if (this.process) this.process.kill();
    this.process = null;
  }

  handleExit(error) {
    if (!this.process && this.restartTimer) return;
    this.process = null;
    this.state.connected = false;
    this.state.status = "offline";
    this.state.error = error.message;
    clearInterval(this.refreshTimer);
    this.refreshTimer = null;
    for (const { reject, timer } of this.pending.values()) {
      clearTimeout(timer);
      reject(error);
    }
    this.pending.clear();
    if (!this.restartTimer) {
      this.restartTimer = setTimeout(() => {
        this.restartTimer = null;
        this.start();
      }, 5000);
      this.restartTimer.unref();
    }
  }

  write(message) {
    if (!this.process?.stdin?.writable) throw new Error("Codex app-server is offline");
    this.process.stdin.write(`${JSON.stringify(message)}\n`);
  }

  request(method, params = {}, timeout = 12_000) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(String(id));
        reject(new Error(`${method} timed out`));
      }, timeout);
      this.pending.set(String(id), { resolve, reject, timer, method });
      try { this.write({ id, method, params }); }
      catch (error) {
        clearTimeout(timer);
        this.pending.delete(String(id));
        reject(error);
      }
    });
  }

  notify(method, params = {}) { this.write({ method, params }); }

  handleMessage(message) {
    if (message.id !== undefined && !message.method) {
      const pending = this.pending.get(String(message.id));
      if (!pending) return;
      clearTimeout(pending.timer);
      this.pending.delete(String(message.id));
      if (message.error) pending.reject(new Error(message.error.message || JSON.stringify(message.error)));
      else pending.resolve(message.result);
      return;
    }

    if (message.id !== undefined && message.method) {
      if (message.method === "currentTime/read") {
        this.write({ id: message.id, result: { currentTimeAt: Math.floor(Date.now() / 1000) } });
        return;
      }
      if (message.method.includes("Approval") || message.method.includes("requestApproval")) {
        const approval = this.simplifyApproval(message);
        this.pendingApprovals.set(String(message.id), { raw: message, public: approval });
        this.syncApprovals();
        return;
      }
      this.write({ id: message.id, error: { code: -32601, message: `Unsupported client request: ${message.method}` } });
      return;
    }

    this.handleNotification(message.method, message.params || {});
  }

  handleNotification(method, params) {
    if (method === "item/agentMessage/delta") {
      const current = this.streaming.get(params.itemId) || "";
      this.streaming.set(params.itemId, current + (params.delta || ""));
      this.rebuildMessagesWithStreaming();
      return;
    }
    if (method === "item/completed") {
      this.streaming.delete(params.item?.id);
      if (params.threadId === this.state.selectedThreadId) this.appendItem(params.item);
      return;
    }
    if (method === "turn/started") {
      if (params.threadId === this.state.selectedThreadId) this.state.activeTurnId = params.turn?.id || null;
      return;
    }
    if (method === "turn/completed" || method === "turn/interrupted") {
      if (params.threadId === this.state.selectedThreadId) {
        this.state.activeTurnId = null;
        this.loadThread(params.threadId).catch(() => {});
      }
      this.refreshThreads().catch(() => {});
      return;
    }
    if (method === "thread/started" || method === "thread/name/updated" || method === "thread/status/changed") {
      this.refreshThreads().catch(() => {});
    }
  }

  simplifyApproval(message) {
    const params = message.params || {};
    let type = "approval";
    let title = "Codex 请求审批";
    let detail = params.reason || "Codex 请求额外权限。";
    if (message.method.includes("commandExecution") || message.method === "execCommandApproval") {
      type = "command";
      title = "运行命令";
      detail = params.command || params.reason || "Codex 请求运行命令。";
    } else if (message.method.includes("fileChange") || message.method === "applyPatchApproval") {
      type = "file";
      title = "修改文件";
      const paths = (params.changes || []).map((change) => change.path).filter(Boolean);
      detail = paths.length ? paths.join("\n") : (params.reason || "Codex 请求修改文件。");
    } else if (message.method.includes("permissions")) {
      type = "permissions";
      title = "额外权限";
      detail = params.reason || JSON.stringify(params.permissions || {});
    }
    return {
      requestId: String(message.id),
      method: message.method,
      type,
      title,
      detail: String(detail).slice(0, 2000),
      cwd: params.cwd || null,
      threadId: params.threadId || null,
      turnId: params.turnId || null,
      startedAtMs: params.startedAtMs || Date.now(),
    };
  }

  syncApprovals() {
    this.state.approvals = [...this.pendingApprovals.values()]
      .map((entry) => entry.public)
      .sort((a, b) => a.startedAtMs - b.startedAtMs);
  }

  async answerApproval(requestId, decision) {
    const entry = this.pendingApprovals.get(String(requestId));
    if (!entry) throw new Error("Approval request no longer exists");
    const { raw } = entry;
    let result;
    if (raw.method === "item/permissions/requestApproval") {
      result = decision === "decline"
        ? { permissions: {}, scope: "turn" }
        : { permissions: raw.params.permissions || {}, scope: decision === "acceptForSession" ? "session" : "turn" };
    } else if (raw.method === "applyPatchApproval" || raw.method === "execCommandApproval") {
      const legacy = decision === "accept" ? "approved" : decision === "acceptForSession" ? "approved_for_session" : "denied";
      result = { decision: legacy };
    } else {
      result = { decision };
    }
    this.write({ id: raw.id, result });
    this.pendingApprovals.delete(String(requestId));
    this.syncApprovals();
    return { ok: true };
  }

  async refreshCatalog() {
    const [models] = await Promise.all([
      this.request("model/list", { limit: 50, includeHidden: false }),
      this.refreshThreads(),
    ]);
    this.state.models = (models?.data || []).map((model) => ({
      id: model.id || model.model,
      name: model.displayName || model.id || model.model,
      description: model.description || "",
      isDefault: Boolean(model.isDefault),
      defaultEffort: model.defaultReasoningEffort || null,
      efforts: (model.supportedReasoningEfforts || []).map((entry) => entry.reasoningEffort),
    }));
    if (!this.state.selectedModel) {
      this.state.selectedModel = this.state.models.find((model) => model.isDefault)?.id || this.state.models[0]?.id || null;
    }
  }

  async refresh() {
    if (this.refreshing || !this.state.connected) return;
    this.refreshing = true;
    try {
      await this.refreshThreads();
      if (this.state.selectedThreadId && !this.state.activeTurnId) await this.loadThread(this.state.selectedThreadId);
      this.state.error = null;
    } catch (error) {
      this.state.error = error.message;
    } finally {
      this.refreshing = false;
    }
  }

  async refreshThreads() {
    const result = await this.request("thread/list", {
      limit: 30,
      sortKey: "recency_at",
      sortDirection: "desc",
    });
    this.state.threads = (result?.data || []).map((thread) => ({
      id: thread.id,
      name: thread.name || thread.preview || "未命名对话",
      preview: thread.preview || "",
      cwd: thread.cwd || "",
      updatedAt: thread.updatedAt || 0,
      status: thread.status?.type || thread.status || "unknown",
    }));
    if (!this.state.selectedThreadId && this.state.threads.length) {
      this.state.selectedThreadId = this.state.threads[0].id;
      await this.loadThread(this.state.selectedThreadId);
    }
  }

  async selectThread(threadId) {
    if (!this.state.threads.some((thread) => thread.id === threadId)) throw new Error("Unknown thread");
    this.state.selectedThreadId = threadId;
    this.state.activeTurnId = null;
    await this.loadThread(threadId);
    return this.getState();
  }

  async loadThread(threadId) {
    const result = await this.request("thread/read", { threadId, includeTurns: true }, 20_000);
    const thread = result?.thread;
    if (!thread || thread.id !== this.state.selectedThreadId) return;
    this.state.selectedThread = {
      id: thread.id,
      name: thread.name || thread.preview || "未命名对话",
      cwd: thread.cwd || "",
      status: thread.status?.type || thread.status || "unknown",
    };
    this.state.messages = this.extractMessages(thread.turns || []);
    this.rebuildMessagesWithStreaming();
  }

  extractMessages(turns) {
    const messages = [];
    for (const turn of turns.slice(-30)) {
      for (const item of turn.items || []) {
        const message = this.itemToMessage(item);
        if (message) messages.push(message);
      }
    }
    return messages.slice(-100);
  }

  itemToMessage(item) {
    if (!item) return null;
    if (item.type === "userMessage") {
      const text = (item.content || []).filter((part) => part.type === "text").map((part) => part.text).join("\n").trim();
      return text ? { id: item.id, role: "user", kind: "message", text: text.slice(0, 8000) } : null;
    }
    if (item.type === "agentMessage") {
      return item.text ? { id: item.id, role: "assistant", kind: item.phase || "message", text: item.text.slice(0, 12000) } : null;
    }
    if (item.type === "commandExecution") {
      return { id: item.id, role: "tool", kind: "command", text: `${item.command || "命令"}\n${item.status || ""}`.trim().slice(0, 3000) };
    }
    if (item.type === "fileChange") {
      const files = (item.changes || []).map((change) => change.path).filter(Boolean).join("\n");
      return { id: item.id, role: "tool", kind: "file", text: (`文件修改 · ${item.status || ""}\n${files}`).trim().slice(0, 3000) };
    }
    return null;
  }

  appendItem(item) {
    const message = this.itemToMessage(item);
    if (!message) return;
    const index = this.state.messages.findIndex((entry) => entry.id === message.id);
    if (index >= 0) this.state.messages[index] = message;
    else this.state.messages.push(message);
    this.state.messages = this.state.messages.slice(-100);
  }

  rebuildMessagesWithStreaming() {
    const base = this.state.messages.filter((message) => message.kind !== "streaming");
    for (const [id, text] of this.streaming) {
      if (text) base.push({ id, role: "assistant", kind: "streaming", text: text.slice(0, 12000) });
    }
    this.state.messages = base.slice(-100);
  }

  async ensureLoaded(threadId) {
    if (this.loadedThreads.has(threadId)) return;
    const result = await this.request("thread/resume", {
      threadId,
      approvalPolicy: "on-request",
      approvalsReviewer: "user",
    }, 30_000);
    this.loadedThreads.add(threadId);
    if (result?.model && !this.state.selectedModel) this.state.selectedModel = result.model;
  }

  async sendPrompt(text) {
    text = String(text || "").trim();
    if (!text) throw new Error("Message cannot be empty");
    if (!this.state.selectedThreadId) await this.newThread();
    const threadId = this.state.selectedThreadId;
    await this.ensureLoaded(threadId);
    const result = await this.request("turn/start", {
      threadId,
      input: [{ type: "text", text, text_elements: [] }],
      model: this.state.selectedModel,
      approvalPolicy: "on-request",
      approvalsReviewer: "user",
    }, 30_000);
    this.state.activeTurnId = result?.turn?.id || null;
    this.state.messages.push({ id: `local-${Date.now()}`, role: "user", kind: "message", text });
    return { ok: true, turnId: this.state.activeTurnId };
  }

  async newThread() {
    const result = await this.request("thread/start", {
      cwd: this.cwd,
      model: this.state.selectedModel,
      approvalPolicy: "on-request",
      approvalsReviewer: "user",
      sandbox: "workspace-write",
    }, 30_000);
    const thread = result?.thread;
    if (!thread?.id) throw new Error("Codex did not return a thread id");
    this.loadedThreads.add(thread.id);
    this.state.selectedThreadId = thread.id;
    this.state.selectedThread = { id: thread.id, name: "新对话", cwd: thread.cwd || this.cwd, status: "idle" };
    this.state.messages = [];
    if (result.model) this.state.selectedModel = result.model;
    await this.refreshThreads();
    return { ok: true, threadId: thread.id };
  }

  async setModel(model) {
    if (!this.state.models.some((entry) => entry.id === model)) throw new Error("Unknown model");
    this.state.selectedModel = model;
    if (this.state.selectedThreadId && this.loadedThreads.has(this.state.selectedThreadId)) {
      await this.request("thread/settings/update", { threadId: this.state.selectedThreadId, model });
    }
    return { ok: true, model };
  }

  async interrupt() {
    if (!this.state.selectedThreadId || !this.state.activeTurnId) return { ok: true };
    await this.request("turn/interrupt", {
      threadId: this.state.selectedThreadId,
      turnId: this.state.activeTurnId,
    });
    return { ok: true };
  }

  getState() {
    return JSON.parse(JSON.stringify(this.state));
  }
}

module.exports = { CodexBridge };
