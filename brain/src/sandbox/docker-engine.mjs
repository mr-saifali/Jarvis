import http from "node:http";

export class DockerEngineError extends Error {
  constructor(code, message, status = 502) {
    super(message);
    this.name = "DockerEngineError";
    this.code = code;
    this.status = status;
  }
}

function engineError(code = "DOCKER_ENGINE_ERROR", status = 502) {
  return new DockerEngineError(code, "Docker Engine could not complete the request.", status);
}

/** Minimal Docker Engine client. Only Unix sockets are accepted by default. */
export class DockerEngine {
  constructor({
    socketPath = "/var/run/docker.sock",
    apiVersion = "v1.41",
    requestTimeoutMs = 10_000,
    maxResponseBytes = 1_000_000
  } = {}) {
    if (typeof socketPath !== "string" || !socketPath || socketPath.includes("\u0000") || socketPath.length > 4096) {
      throw new DockerEngineError("INVALID_DOCKER_CONFIG", "Docker socket configuration is invalid.", 500);
    }
    if (!/^v\d+\.\d+$/.test(apiVersion)) {
      throw new DockerEngineError("INVALID_DOCKER_CONFIG", "Docker API version is invalid.", 500);
    }
    this.socketPath = socketPath;
    this.apiVersion = apiVersion;
    this.requestTimeoutMs = requestTimeoutMs;
    this.maxResponseBytes = maxResponseBytes;
  }

  versioned(path) {
    if (typeof path !== "string" || !path.startsWith("/") || path.includes("\u0000")) {
      throw new DockerEngineError("INVALID_DOCKER_REQUEST", "Docker request path is invalid.", 500);
    }
    return `/${this.apiVersion}${path}`;
  }

  async request(method, path, { body = undefined, timeoutMs = this.requestTimeoutMs, maxBytes = this.maxResponseBytes, signal = null } = {}) {
    const payload = body === undefined ? null : Buffer.from(JSON.stringify(body), "utf8");
    return new Promise((resolve, reject) => {
      let settled = false;
      let req = null;
      let timer = null;
      const onAbort = () => {
        req?.destroy();
        finish(reject, engineError("DOCKER_REQUEST_ABORTED", 499));
      };
      const finish = (callback, value) => {
        if (settled) return;
        settled = true;
        if (timer) clearTimeout(timer);
        signal?.removeEventListener("abort", onAbort);
        callback(value);
      };
      if (signal?.aborted) {
        finish(reject, engineError("DOCKER_REQUEST_ABORTED", 499));
        return;
      }
      req = http.request({
        socketPath: this.socketPath,
        path: this.versioned(path),
        method,
        headers: {
          Host: "docker",
          ...(payload ? { "Content-Type": "application/json", "Content-Length": payload.length } : { "Content-Length": "0" })
        }
      }, (res) => {
        const chunks = [];
        let size = 0;
        res.on("data", (chunk) => {
          const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
          size += buffer.length;
          if (size > maxBytes) {
            res.destroy();
            finish(reject, engineError("DOCKER_RESPONSE_TOO_LARGE", 502));
            return;
          }
          chunks.push(buffer);
        });
        res.on("end", () => {
          finish(resolve, {
            status: res.statusCode || 0,
            headers: res.headers,
            text: Buffer.concat(chunks).toString("utf8")
          });
        });
        res.on("error", (error) => finish(reject, error));
      });
      timer = setTimeout(() => {
        req.destroy();
        finish(reject, engineError("DOCKER_TIMEOUT", 504));
      }, Math.max(100, Number(timeoutMs) || this.requestTimeoutMs));
      req.on("error", (error) => finish(reject, error));
      signal?.addEventListener("abort", onAbort, { once: true });
      if (payload) req.write(payload);
      req.end();
    });
  }

  async json(method, path, body = undefined, options = {}) {
    const response = await this.request(method, path, { ...options, body });
    if (response.status < 200 || response.status >= 300) {
      throw new DockerEngineError("DOCKER_HTTP_ERROR", `Docker Engine returned HTTP ${response.status}.`, response.status === 404 ? 404 : 502);
    }
    if (!response.text.trim()) return { status: response.status, data: null };
    try {
      return { status: response.status, data: JSON.parse(response.text) };
    } catch {
      throw engineError("DOCKER_INVALID_RESPONSE");
    }
  }

  /**
   * Attach a TTY container over Docker's hijacked HTTP connection. Disconnect
   * closes only this client socket; StdinOnce=false is set by the adapter.
   */
  async attach(containerId, { logs = 0, stdin = true, onData, signal = null, timeoutMs = this.requestTimeoutMs } = {}) {
    if (typeof onData !== "function") throw new DockerEngineError("INVALID_DOCKER_REQUEST", "An output handler is required.", 500);
    const query = new URLSearchParams({ logs: String(logs), stream: "1", stdin: stdin ? "1" : "0", stdout: "1", stderr: "1" });
    return new Promise((resolve, reject) => {
      let settled = false;
      let socket = null;
      let streamError = null;
      let outputChain = Promise.resolve();
      let resolveDone;
      let rejectDone;
      let rejectFailure;
      const done = new Promise((res, rej) => { resolveDone = res; rejectDone = rej; });
      const failure = new Promise((_, rej) => { rejectFailure = rej; });
      // Persistent users may only consume one of these promises.
      done.catch(() => {});
      failure.catch(() => {});

      const fail = (error) => {
        if (streamError) return;
        streamError = error instanceof DockerEngineError ? error : engineError("DOCKER_STREAM_ERROR");
        rejectDone(streamError);
        rejectFailure(streamError);
        socket?.destroy();
      };
      const accept = (chunk) => {
        if (!chunk?.length || streamError) return;
        socket?.pause();
        outputChain = outputChain
          .then(() => onData(chunk))
          .catch((error) => fail(error))
          .finally(() => {
            if (socket && !socket.destroyed && !streamError) socket.resume();
          });
      };
      const cleanupSignal = () => signal?.removeEventListener("abort", onAbort);
      const onAbort = () => {
        const error = engineError("DOCKER_STREAM_ABORTED", 499);
        if (!settled) finish(reject, error);
        else fail(error);
      };
      const finish = (callback, value) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        if (callback === reject) cleanupSignal();
        callback(value);
      };

      const req = http.request({
        socketPath: this.socketPath,
        path: this.versioned(`/containers/${encodeURIComponent(containerId)}/attach?${query}`),
        method: "POST",
        headers: {
          Host: "docker",
          Connection: "Upgrade",
          Upgrade: "tcp",
          "Content-Length": "0"
        }
      });
      const timer = setTimeout(() => {
        req.destroy();
        finish(reject, engineError("DOCKER_ATTACH_TIMEOUT", 504));
      }, Math.max(100, Number(timeoutMs) || this.requestTimeoutMs));

      req.on("upgrade", (res, upgraded, head) => {
        if (res.statusCode !== 101) {
          upgraded.destroy();
          finish(reject, engineError("DOCKER_ATTACH_REJECTED", 502));
          return;
        }
        socket = upgraded;
        clearTimeout(timer);
        socket.on("data", accept);
        socket.on("error", fail);
        socket.on("close", () => {
          cleanupSignal();
          if (streamError) return;
          outputChain.finally(() => {
            if (!streamError) resolveDone();
          });
        });
        if (signal?.aborted) onAbort();
        if (head?.length) accept(head);

        const write = async (value) => {
          if (!socket || socket.destroyed || streamError) throw engineError("DOCKER_STREAM_CLOSED", 409);
          const data = Buffer.isBuffer(value) ? value : Buffer.from(value);
          if (!data.length || data.length > 8192) throw new DockerEngineError("INVALID_DOCKER_INPUT", "Docker input must contain 1–8192 bytes.", 400);
          if (socket.write(data)) return;
          await new Promise((res, rej) => {
            const timer = setTimeout(() => doneCleanup(rej, engineError("DOCKER_INPUT_BACKPRESSURE", 504)), 10_000);
            const doneCleanup = (callback, value) => {
              clearTimeout(timer);
              socket.off("drain", onDrain);
              socket.off("close", onClose);
              socket.off("error", onError);
              callback(value);
            };
            const onDrain = () => doneCleanup(res);
            const onClose = () => doneCleanup(rej, engineError("DOCKER_STREAM_CLOSED", 409));
            const onError = () => doneCleanup(rej, engineError("DOCKER_STREAM_ERROR"));
            socket.once("drain", onDrain);
            socket.once("close", onClose);
            socket.once("error", onError);
          });
        };
        const close = async () => {
          if (!socket || socket.destroyed) return;
          await new Promise((res) => {
            const timer = setTimeout(() => {
              socket.destroy();
              res();
            }, 1_000);
            socket.once("close", () => { clearTimeout(timer); res(); });
            socket.end();
          });
        };
        finish(resolve, { write, close, done, failure, get closed() { return !socket || socket.destroyed; } });
      });
      req.on("response", (res) => {
        res.resume();
        finish(reject, engineError("DOCKER_ATTACH_REJECTED", 502));
      });
      req.on("error", (error) => {
        if (settled) fail(error);
        else finish(reject, error);
      });
      signal?.addEventListener("abort", onAbort, { once: true });
      req.end();
    });
  }
}

/** Incremental decoder for Docker's non-TTY stdout/stderr frame format. */
export class DockerStreamDemux {
  constructor({ onStdout, onStderr, maxFrameBytes = 1_000_000 } = {}) {
    this.onStdout = onStdout;
    this.onStderr = onStderr;
    this.maxFrameBytes = maxFrameBytes;
    this.buffer = Buffer.alloc(0);
  }

  async push(chunk) {
    this.buffer = Buffer.concat([this.buffer, Buffer.from(chunk)]);
    while (this.buffer.length >= 8) {
      const kind = this.buffer[0];
      const size = this.buffer.readUInt32BE(4);
      if (![1, 2].includes(kind) || size > this.maxFrameBytes) throw engineError("DOCKER_INVALID_STREAM");
      if (this.buffer.length < 8 + size) break;
      const payload = this.buffer.subarray(8, 8 + size);
      this.buffer = this.buffer.subarray(8 + size);
      if (size) await (kind === 1 ? this.onStdout : this.onStderr)(payload);
    }
    if (this.buffer.length > this.maxFrameBytes + 8) throw engineError("DOCKER_INVALID_STREAM");
  }

  async end() {
    if (this.buffer.length) throw engineError("DOCKER_TRUNCATED_STREAM");
  }
}
