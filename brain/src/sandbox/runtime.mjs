import { DockerStreamDemux } from "./docker-engine.mjs";
import { DockerTerminalAdapter, dockerContainerConfig } from "../terminal/docker-adapter.mjs";
import { DaytonaTerminalAdapter } from "../terminal/daytona-adapter.mjs";
import { TERMINAL_GUEST_ENV } from "../terminal/guest.mjs";
import { TerminalError } from "../terminal/contracts.mjs";
import { providerSelection } from "../terminal/provider.mjs";

const EPHEMERAL_PURPOSE = "marcus-ephemeral-terminal";

function validId(value) {
  return typeof value === "string" && /^[A-Za-z0-9][A-Za-z0-9_.-]{0,199}$/.test(value);
}

function notFound(error) {
  return error?.status === 404 || error?.statusCode === 404 || error?.code === "NOT_FOUND";
}

/** One-shot runtime contract: create -> run -> destroy, always owner-scoped. */
export class DockerEphemeralRuntime {
  constructor({ env = process.env, engine = null } = {}) {
    this.adapter = new DockerTerminalAdapter({ env, engine });
  }

  async create({ session, command, network = "none" }) {
    const { image } = this.adapter.config();
    const created = await this.adapter.engine.json(
      "POST",
      `/containers/create?name=${encodeURIComponent(`marcus-run-${session.id}`)}`,
      dockerContainerConfig(session, { image, command, purpose: EPHEMERAL_PURPOSE, networkMode: network })
    );
    const id = created.data?.Id;
    if (!validId(id)) throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Docker returned an invalid container ID.", 502);
    return { id, session };
  }

  async run({ handle, timeoutMs, onStdout, onStderr }) {
    const { id } = handle;
    const engine = this.adapter.engine;
    const demux = new DockerStreamDemux({ onStdout, onStderr });
    // Attach before start. Attaching after start can lose a short command's
    // entire output or fail because the container has already exited.
    const attachment = await engine.attach(id, {
      logs: 0,
      stdin: false,
      onData: (chunk) => demux.push(chunk),
      timeoutMs: Math.min(10_000, Math.max(1_000, Number(timeoutMs)))
    });
    let waitPromise = null;
    const waitController = new AbortController();
    try {
      await engine.json("POST", `/containers/${encodeURIComponent(id)}/start`);
      waitPromise = engine.json("POST", `/containers/${encodeURIComponent(id)}/wait`, undefined, {
        timeoutMs: Number(timeoutMs),
        maxBytes: 4_000,
        signal: waitController.signal
      });
      // Stream failure/output-limit wins immediately; wait remains handled by
      // Promise.race and the outer wrapper always force-removes the container.
      const waited = await Promise.race([waitPromise, attachment.failure]);
      const exitCode = waited.data?.StatusCode;
      if (!Number.isInteger(exitCode)) throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Docker returned an invalid exit receipt.", 502);
      // The wait response can arrive just before the final hijacked frames.
      // Let the transport close naturally for a bounded drain, then verify
      // that no partial Docker frame remains.
      await Promise.race([
        attachment.done,
        new Promise((_, reject) => {
          const timer = setTimeout(() => reject(new TerminalError("DOCKER_STREAM_DRAIN_TIMEOUT", "Docker output stream did not close after command completion.", 504)), 1_000);
          timer.unref?.();
        })
      ]);
      await demux.end();
      return { exitCode, stdout: "", stderr: "" };
    } finally {
      // A stream failure must not leave the wait HTTP request pending until
      // its full command timeout. Abort it before awaiting settlement.
      waitController.abort();
      await attachment.close().catch(() => {});
      if (waitPromise) await waitPromise.catch(() => {});
      await attachment.done.catch(() => {});
    }
  }

  async destroy({ handle }) {
    try {
      await this.adapter.engine.json("DELETE", `/containers/${encodeURIComponent(handle.id)}?force=true&v=true`);
      return true;
    } catch (error) {
      if (notFound(error)) return false;
      throw error;
    }
  }
}

export class DaytonaEphemeralRuntime {
  constructor({ env = process.env, loadSdk = null } = {}) {
    this.adapter = new DaytonaTerminalAdapter({ env, loadSdk });
  }

  async create({ session, network = "none" }) {
    const { image } = this.adapter.config();
    const client = await this.adapter.sdk();
    const params = this.adapter.createParams(session, image, true);
    // Network stays blocked unless this exact run installs packages.
    params.networkBlockAll = network !== "bridge";
    params.labels = { ...params.labels, purpose: EPHEMERAL_PURPOSE };
    const sandbox = await client.create(params, { timeout: 60 });
    if (!validId(sandbox?.id) || !sandbox.process) {
      if (sandbox) await client.delete(sandbox, 15).catch(() => {});
      throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Daytona returned an invalid sandbox receipt.", 502);
    }
    return { client, sandbox, session };
  }

  async run({ handle, command, timeoutMs, onStdout, onStderr }) {
    const { sandbox, session } = handle;
    await sandbox.process.createSession(String(session.id));
    const response = await sandbox.process.executeSessionCommand(
      String(session.id),
      { command, runAsync: false, suppressInputEcho: true },
      Math.max(1, Math.ceil(Number(timeoutMs) / 1_000))
    );
    // Daytona 0.190 SessionExecuteResponse declares stdout/stderr/exitCode.
    // Do not silently treat combined `output` as stdout: that would corrupt
    // stream separation and could hide provider contract drift.
    if (!response || typeof response.stdout !== "string" || typeof response.stderr !== "string" || !Number.isInteger(response.exitCode)) {
      throw new TerminalError("INVALID_PROVIDER_RECEIPT", "Daytona returned an invalid command receipt.", 502);
    }
    const stdout = response.stdout;
    const stderr = response.stderr;
    if (stdout) await onStdout(stdout);
    if (stderr) await onStderr(stderr);
    return { exitCode: response.exitCode, stdout, stderr };
  }

  async destroy({ handle }) {
    try {
      await handle.client.delete(handle.sandbox, 15);
      return true;
    } catch (error) {
      if (notFound(error)) return false;
      throw error;
    }
  }
}

export function createSandboxRuntime({ env = process.env, engine = null, loadSdk = null } = {}) {
  const selection = providerSelection(env);
  if (selection.error) throw selection.error;
  if (selection.provider === "docker") return new DockerEphemeralRuntime({ env, engine });
  if (selection.provider === "daytona") return new DaytonaEphemeralRuntime({ env, loadSdk });
  throw new TerminalError("UNSUPPORTED_SANDBOX_PROVIDER", "No sandbox provider was selected.", 500);
}

export { EPHEMERAL_PURPOSE, TERMINAL_GUEST_ENV };
