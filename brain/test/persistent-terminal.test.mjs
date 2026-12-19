import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import {
  TERMINAL_CONFIRM,
  TERMINAL_LIMITS,
  normalizeIdempotencyKey,
  fingerprint,
  validateTerminalInput
} from "../src/terminal/contracts.mjs";
import { MemoryTerminalStore, JsonTerminalStore } from "../src/terminal/store.mjs";
import { PersistentTerminalService } from "../src/terminal/service.mjs";

class FakeAdapter {
  constructor() {
    this.connections = new Map();
    this.createCalls = [];
    this.connectCalls = [];
    this.inputCalls = [];
    this.resizeCalls = [];
    this.destroyCalls = [];
    this.files = new Map();
    this.inputError = null;
    this.connectError = null;
    this.destroyError = null;
    this.createError = null;
    this.delayInput = null;
    this.lookupResult = { status: "none", sandboxIds: [] };
    this.lookupError = null;
    this.lookupCalls = [];
  }

  async create({ session, idempotencyKey, onOutput }) {
    this.createCalls.push({ session: structuredClone(session), idempotencyKey });
    if (this.createError) throw this.createError;
    const connection = {
      sandboxId: `sandbox-${session.id}`,
      pid: 4200,
      onOutput,
      session: structuredClone(session)
    };
    this.connections.set(session.id, connection);
    this.files.set(session.id, new Map());
    return { sandboxId: connection.sandboxId, pid: connection.pid };
  }

  async connect({ session, onOutput, force = false }) {
    this.connectCalls.push({ sessionId: session.id, force });
    if (this.connectError) throw this.connectError;
    const existing = this.connections.get(session.id);
    if (existing && !force) return { sandboxId: existing.sandboxId, pid: existing.pid };
    const connection = {
      sandboxId: session.sandboxId,
      pid: session.pid,
      onOutput,
      session: structuredClone(session)
    };
    this.connections.set(session.id, connection);
    return { sandboxId: connection.sandboxId, pid: connection.pid };
  }

  async sendInput({ session, data, onOutput }) {
    if (!this.connections.has(session.id)) await this.connect({ session, onOutput });
    if (this.delayInput) await this.delayInput();
    if (this.inputError) throw this.inputError;
    this.inputCalls.push({ sessionId: session.id, data });
    const files = this.files.get(session.id) || new Map();
    files.set("last-input", data);
    this.files.set(session.id, files);
  }

  async resize({ session, cols, rows }) {
    this.resizeCalls.push({ sessionId: session.id, cols, rows });
  }

  async emit(sessionId, text) {
    const connection = this.connections.get(sessionId);
    assert.ok(connection, `No fake connection for ${sessionId}`);
    await connection.onOutput(text);
  }

  drop(sessionId) {
    this.connections.delete(sessionId);
  }

  hasConnection(sessionId) {
    return this.connections.has(sessionId);
  }

  async findSessionResources(session) {
    this.lookupCalls.push({ sessionId: session.id, owner: session.owner });
    if (this.lookupError) throw this.lookupError;
    return structuredClone(this.lookupResult);
  }

  async destroy({ session }) {
    this.destroyCalls.push({ sessionId: session.id, sandboxId: session.sandboxId });
    if (this.destroyError) throw this.destroyError;
    this.connections.delete(session.id);
    return { cleanupStatus: this.destroyError ? "unconfirmed" : "destroyed" };
  }
}

function fixture(t, { limits = {}, store = null, start = 1_700_000_000_000 } = {}) {
  const clock = { now: start };
  const adapter = new FakeAdapter();
  const terminalStore = store || new MemoryTerminalStore({ now: () => clock.now });
  let sequence = 0;
  const service = new PersistentTerminalService({
    adapter,
    store: terminalStore,
    now: () => clock.now,
    idGenerator: () => `session-${String(++sequence).padStart(4, "0")}`,
    limits
  });
  t.after(async () => { await service.close(); });
  return { service, adapter, store: terminalStore, clock };
}

function createBody(key = "create-1", extra = {}) {
  return {
    name: "Local test",
    confirm: TERMINAL_CONFIRM.CREATE,
    idempotencyKey: key,
    ttlMs: 60_000,
    idleTimeoutMs: 60_000,
    ...extra
  };
}

function inputBody(key, data, extra = {}) {
  return {
    confirm: TERMINAL_CONFIRM.INPUT,
    idempotencyKey: key,
    data,
    source: "user",
    ...extra
  };
}

function destroyBody(key = "destroy-1") {
  return { confirm: TERMINAL_CONFIRM.DESTROY, idempotencyKey: key };
}

async function create(service, owner = "device:phone-a", key = "create-1", extra = {}) {
  return service.createSession({ owner, body: createBody(key, extra) });
}

test("terminal contracts reject missing confirmation, unsafe owner, malformed keys, and excess input", () => {
  assert.throws(() => normalizeIdempotencyKey("UPPER_key"), /lowercase/);
  assert.throws(() => validateTerminalInput("x".repeat(TERMINAL_LIMITS.maxInputChars + 1)), /limits/);
  assert.throws(() => validateTerminalInput("bad\u0000input"), /NUL/);
  assert.equal(validateTerminalInput("printf 'a'\n\u0003"), "printf 'a'\n\u0003");
});

test("create is owner-scoped and public receipts omit provider IDs and secrets", async (t) => {
  const { service, adapter } = fixture(t);
  const missing = await service.createSession({ owner: "device:phone-a", body: { name: "x" } }).catch((error) => error);
  assert.equal(missing.code, "CONFIRMATION_REQUIRED");
  const created = await create(service);
  assert.equal(created.ok, true, JSON.stringify(created));
  assert.equal(created.session.status, "active");
  assert.equal(created.session.retention, "session");
  assert.equal("sandboxId" in created.session, false);
  assert.equal("pid" in created.session, false);
  assert.equal(JSON.stringify(created).includes("sandbox-session"), false);
  assert.equal(adapter.createCalls.length, 1);
  assert.equal(adapter.createCalls[0].idempotencyKey, "create-1");

  const other = await service.getSession({ owner: "device:phone-b", sessionId: created.session.id }).catch((error) => error);
  assert.equal(other.code, "SESSION_NOT_FOUND");
  const listA = await service.listSessions({ owner: "device:phone-a" });
  const listB = await service.listSessions({ owner: "device:phone-b" });
  assert.equal(listA.sessions.length, 1);
  assert.equal(listB.sessions.length, 0);
});

test("continuous stdin preserves exact input, reconnects, and reports queued rather than executed", async (t) => {
  const { service, adapter } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  const first = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("input-1", "printf 'one'\n") });
  assert.equal(first.ok, true, JSON.stringify(first));
  assert.equal(first.delivery, "queued");
  assert.equal(first.executionVerified, false);
  adapter.drop(id);
  const blocked = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("input-blocked", "must not send\n") });
  assert.equal(blocked.ok, false);
  assert.equal(blocked.code, "RECONNECT_REQUIRED");
  assert.equal(adapter.inputCalls.length, 1);
  const reconnected = await service.reconnectSession({
    owner: "device:phone-a",
    sessionId: id,
    body: { confirm: TERMINAL_CONFIRM.RECONNECT, idempotencyKey: "reconnect-1" }
  });
  assert.equal(reconnected.ok, true, JSON.stringify(reconnected));
  assert.equal(reconnected.transportConnected, true);
  assert.equal(reconnected.liveExecutionVerified, false);
  const second = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("input-2", "printf 'two'\n\u0003") });
  assert.equal(second.ok, true, JSON.stringify(second));
  assert.equal(second.deliveryVerified, false);
  assert.deepEqual(adapter.inputCalls.map((call) => call.data), ["printf 'one'\n", "printf 'two'\n\u0003"]);
  assert.equal(adapter.connectCalls.length, 1);
  assert.equal(adapter.connectCalls[0].force, true);
  assert.equal(adapter.files.get(id).get("last-input"), "printf 'two'\n\u0003");
  assert.equal(second.session.outputGapCount >= 1, true);

  const resized = await service.resizeSession({
    owner: "device:phone-a",
    sessionId: id,
    body: { confirm: TERMINAL_CONFIRM.RESIZE, idempotencyKey: "resize-1", cols: 120, rows: 40 }
  });
  assert.equal(resized.ok, true, JSON.stringify(resized));
  assert.equal(resized.session.cols, 120);
  assert.deepEqual(adapter.resizeCalls[0], { sessionId: id, cols: 120, rows: 40 });
});

test("idempotency replays do not duplicate provider work and conflicts fail closed", async (t) => {
  const { service, adapter } = fixture(t);
  const first = await create(service, "device:phone-a", "same-create");
  const replay = await create(service, "device:phone-a", "same-create");
  assert.equal(replay.replayed, true);
  assert.equal(replay.session.id, first.session.id);
  assert.equal(adapter.createCalls.length, 1);
  const conflict = await create(service, "device:phone-a", "same-create", { name: "Different" }).catch((error) => error);
  assert.equal(conflict.code, "IDEMPOTENCY_CONFLICT");
  assert.equal(adapter.createCalls.length, 1);

  const id = first.session.id;
  const input = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("same-input", "echo one\n") });
  const inputReplay = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("same-input", "echo one\n") });
  assert.equal(input.ok, true);
  assert.equal(inputReplay.replayed, true);
  assert.equal(adapter.inputCalls.length, 1);
  const inputConflict = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("same-input", "echo two\n") }).catch((error) => error);
  assert.equal(inputConflict.code, "IDEMPOTENCY_CONFLICT");
  assert.equal(adapter.inputCalls.length, 1);
});

test("concurrent identical input is reserved once and cross-owner keys are isolated", async (t) => {
  const { service, adapter } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  let release;
  adapter.delayInput = () => new Promise((resolve) => { release = resolve; });
  const one = service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("concurrent-input", "echo once\n") });
  await new Promise((resolve) => setImmediate(resolve));
  const two = service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("concurrent-input", "echo once\n") });
  release();
  const results = await Promise.all([one, two]);
  assert.equal(adapter.inputCalls.length, 1);
  assert.equal(results.filter((result) => result.ok).length >= 1, true);

  const other = await create(service, "device:phone-b", "create-1");
  assert.equal(other.ok, true, JSON.stringify(other));
  assert.notEqual(other.session.id, created.session.id);
});

test("model input and cross-owner operations never reach the adapter", async (t) => {
  const { service, adapter } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  const model = await service.sendInput({
    owner: "device:phone-a",
    sessionId: id,
    body: inputBody("model-input", "rm -rf /\n", { source: "model" })
  }).catch((error) => error);
  assert.equal(model.code, "MODEL_TERMINAL_INPUT_DISABLED");
  const cross = await service.sendInput({
    owner: "device:phone-b",
    sessionId: id,
    body: inputBody("cross-input", "echo no\n")
  }).catch((error) => error);
  assert.equal(cross.code, "SESSION_NOT_FOUND");
  const poll = await service.pollOutput({ owner: "device:phone-b", sessionId: id }).catch((error) => error);
  assert.equal(poll.code, "SESSION_NOT_FOUND");
  const destroy = await service.destroySession({ owner: "device:phone-b", sessionId: id, body: destroyBody() }).catch((error) => error);
  assert.equal(destroy.code, "SESSION_NOT_FOUND");
  assert.equal(adapter.inputCalls.length, 0);
  assert.equal(adapter.destroyCalls.length, 0);
});

test("quota and rate failures happen before provider creation", async (t) => {
  const quota = fixture(t, { limits: { maxActivePerOwner: 1, maxActiveGlobal: 10 } });
  const first = await create(quota.service, "device:phone-a", "quota-1");
  assert.equal(first.ok, true);
  const second = await create(quota.service, "device:phone-a", "quota-2");
  assert.equal(second.ok, false);
  assert.equal(second.code, "TERMINAL_SESSION_QUOTA");
  assert.equal(quota.adapter.createCalls.length, 1);

  const rate = fixture(t, { limits: { maxActivePerOwner: 5, maxActiveGlobal: 10, createRatePerMinute: 1 } });
  assert.equal((await create(rate.service, "device:phone-a", "rate-1")).ok, true);
  const limited = await create(rate.service, "device:phone-a", "rate-2");
  assert.equal(limited.code, "TERMINAL_RATE_LIMITED");
  assert.equal(rate.adapter.createCalls.length, 1);
});

test("expiry blocks input and schedules confirmed cleanup", async (t) => {
  const { service, adapter, clock, store } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  clock.now += 60_001;
  const expired = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("expired-input", "echo no\n") });
  assert.equal(expired.ok, false);
  assert.equal(expired.code, "SESSION_EXPIRED");
  await service.flush();
  assert.equal(adapter.inputCalls.length, 0);
  assert.equal(adapter.destroyCalls.length, 1);
  const session = await store.getSession(id);
  assert.equal(session.status, "destroyed");
  assert.equal(session.cleanupStatus, "destroyed");
  assert.equal(session.cleanupReason, "expired");
});

test("output is UTF-8/byte bounded, cursor polling works, and excess output triggers safety cleanup", async (t) => {
  const { service, adapter, store } = fixture(t, {
    limits: { maxOutputBytesPerSession: 20, maxOutputChunkBytes: 5, maxPollBytes: 8, maxPollChunks: 2 }
  });
  const created = await create(service);
  const id = created.session.id;
  await adapter.emit(id, "abcdefgh");
  await adapter.emit(id, "🙂🙂🙂🙂");
  await service.flush();
  const session = await store.getSession(id);
  assert.equal(session.outputBytes <= 20, true);
  assert.equal(session.outputTruncated, true);
  assert.equal(session.status, "destroyed");
  assert.equal(session.cleanupReason, "output_limit");
  const page = await service.pollOutput({ owner: "device:phone-a", sessionId: id, after: 0, limit: 2 });
  assert.equal(page.ok, true);
  assert.equal(page.output.chunks.length <= 2, true);
  assert.equal(page.output.bytes <= 8, true);
  assert.equal(page.output.truncated, true);
  const next = await service.pollOutput({ owner: "device:phone-a", sessionId: id, after: page.output.nextAfter, limit: 2 });
  assert.equal(next.output.chunks.every((chunk) => chunk.seq > page.output.nextAfter), true);
});

test("unconfirmed cleanup never returns success and is replayed without another kill", async (t) => {
  const { service, adapter, store } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  adapter.destroyError = new Error("raw provider secret must not leak");
  const destroyed = await service.destroySession({ owner: "device:phone-a", sessionId: id, body: destroyBody("destroy-fail") });
  assert.equal(destroyed.ok, false);
  assert.equal(destroyed.cleanupStatus, "unconfirmed");
  assert.equal(destroyed.code, "CLEANUP_UNCONFIRMED");
  assert.equal(JSON.stringify(destroyed).includes("raw provider"), false);
  const replay = await service.destroySession({ owner: "device:phone-a", sessionId: id, body: destroyBody("destroy-fail") });
  assert.equal(replay.replayed, true);
  assert.equal(replay.ok, false);
  assert.equal(adapter.destroyCalls.length, 1);
  assert.equal((await store.getSession(id)).status, "cleanup_unconfirmed");
});

test("JSON store restores owner-scoped session metadata without putting provider IDs in public views", async (t) => {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-terminal-store-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, "state.json");
  const clock = { now: 1_700_000_000_000 };
  const store = new JsonTerminalStore(file, { now: () => clock.now });
  await store.whenReady();
  const { service, adapter } = fixture(t, { store });
  const created = await create(service);
  await adapter.emit(created.session.id, "persisted output");
  await service.flush();
  const restored = new JsonTerminalStore(file, { now: () => clock.now });
  await restored.whenReady();
  const session = await restored.getSession(created.session.id);
  assert.equal(session.owner, "device:phone-a");
  assert.equal(session.sandboxId, `sandbox-${created.session.id}`);
  const publicView = await service.getSession({ owner: "device:phone-a", sessionId: created.session.id });
  assert.equal("sandboxId" in publicView.session, false);
  const output = await restored.listOutput(created.session.id);
  assert.equal(output.chunks[0].data, "persisted output");
});

test("uncertain input is not retried implicitly and requires explicit reconnect", async (t) => {
  const { service, adapter, store } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  adapter.inputError = new Error("raw transport detail");
  const failed = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("uncertain-1", "echo once\n") });
  assert.equal(failed.ok, false);
  assert.equal(failed.code, "INPUT_OUTCOME_UNCONFIRMED");
  assert.equal(JSON.stringify(failed).includes("raw transport"), false);
  assert.equal((await store.getSession(id)).outputGapCount, 1);
  adapter.inputError = null;
  const replay = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("uncertain-1", "echo once\n") });
  assert.equal(replay.replayed, true);
  assert.equal(replay.code, "INPUT_OUTCOME_UNCONFIRMED");
  const blocked = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("uncertain-2", "echo twice\n") });
  assert.equal(blocked.code, "RECONNECT_REQUIRED");
  assert.equal(adapter.inputCalls.length, 0);
  const reconnected = await service.reconnectSession({
    owner: "device:phone-a", sessionId: id,
    body: { confirm: TERMINAL_CONFIRM.RECONNECT, idempotencyKey: "reconnect-after-uncertain" }
  });
  assert.equal(reconnected.ok, true);
  const accepted = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("uncertain-3", "echo after-review\n") });
  assert.equal(accepted.ok, true);
  assert.deepEqual(adapter.inputCalls.map((call) => call.data), ["echo after-review\n"]);
});

test("restart recovery marks output gaps and stale requests unconfirmed instead of live or in-flight", async (t) => {
  const clock = { now: 1_700_000_000_000 };
  const store = new MemoryTerminalStore({ now: () => clock.now });
  const first = fixture(t, { store });
  const created = await create(first.service);
  const id = created.session.id;
  await first.adapter.emit(id, "before-restart");
  await first.service.flush();
  first.adapter.drop(id);

  const secondAdapter = new FakeAdapter();
  const second = new PersistentTerminalService({ adapter: secondAdapter, store, now: () => clock.now });
  t.after(() => second.close());
  const recovery = await second.recoverFromRestart();
  assert.equal(recovery.reconnectRequired, 1);
  const recovered = await second.getSession({ owner: "device:phone-a", sessionId: id });
  assert.equal(recovered.session.status, "reconnect_required");
  assert.equal(recovered.session.outputGapCount, 1);
  assert.equal(recovered.session.outputGapAfter, 1);
  assert.equal("sandboxId" in recovered.session, false);
  const blocked = await second.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("after-restart-blocked", "echo no\n") });
  assert.equal(blocked.code, "RECONNECT_REQUIRED");
  const reconnected = await second.reconnectSession({
    owner: "device:phone-a", sessionId: id,
    body: { confirm: TERMINAL_CONFIRM.RECONNECT, idempotencyKey: "reconnect-after-restart" }
  });
  assert.equal(reconnected.ok, true);
  assert.equal(reconnected.session.outputGapCount, 2);
  assert.equal(reconnected.session.outputGapAfter, 1, "first loss boundary must not be erased");

  const parts = { name: "Local test", ttlMs: 60_000, idleTimeoutMs: 60_000, cols: 80, rows: 24 };
  const print = fingerprint(["device:phone-b", "create", "", parts]);
  await store.reserveRequest({ owner: "device:phone-b", operation: "create", key: "stale-create", fingerprint: print });
  const withPending = await second.recoverFromRestart();
  assert.equal(withPending.pendingRequestsRecovered >= 1, true);
  const replay = await create(second, "device:phone-b", "stale-create");
  assert.equal(replay.replayed, true);
  assert.equal(replay.ok, false);
  assert.equal(replay.code, "REQUEST_OUTCOME_UNCONFIRMED");
  assert.equal(secondAdapter.createCalls.length, 0);
});

test("startup cleanup uses only a unique exact resource match and preserves ambiguity", async (t) => {
  const { service, adapter, store } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  await store.updateSession(id, { status: "creating", sandboxId: null, pid: null, processId: null, cleanupStatus: "running" });
  adapter.lookupResult = { status: "unique", sandboxIds: ["recovered-container"] };
  const unique = await service.recoverFromRestart();
  assert.equal(unique.cleanupConfirmed, 1);
  assert.equal(adapter.destroyCalls.at(-1).sandboxId, "recovered-container");
  assert.equal((await store.getSession(id)).cleanupStatus, "destroyed");

  await store.updateSession(id, { status: "creating", sandboxId: null, pid: null, processId: null, cleanupStatus: "running" });
  adapter.lookupResult = { status: "ambiguous", sandboxIds: ["one", "two"] };
  const before = adapter.destroyCalls.length;
  const ambiguous = await service.recoverFromRestart();
  assert.equal(ambiguous.cleanupUnconfirmed, 1);
  assert.equal(adapter.destroyCalls.length, before);
  assert.equal((await store.getSession(id)).status, "cleanup_unconfirmed");
  adapter.lookupResult = { status: "none", sandboxIds: [] };
  const none = await service.recoverFromRestart();
  assert.equal(none.cleanupUnconfirmed, 1);
  assert.equal(adapter.destroyCalls.length, before, "zero list results are not proof of absence");
});

test("invalid expiry fails input closed and sweeper performs confirmed cleanup", async (t) => {
  const { service, adapter, store } = fixture(t);
  const created = await create(service);
  const id = created.session.id;
  await store.updateSession(id, { expiresAt: "not-a-date" });
  const blocked = await service.sendInput({ owner: "device:phone-a", sessionId: id, body: inputBody("invalid-expiry", "echo no\n") });
  assert.equal(blocked.code, "SESSION_STATE_INVALID");
  const receipts = await service.sweepExpired();
  assert.equal(receipts[0].ok, true);
  assert.equal(adapter.destroyCalls.length, 1);
  assert.equal((await store.getSession(id)).cleanupReason, "invalid_expiry");
  assert.equal((await store.getSession(id)).cleanupStatus, "destroyed");
});

test("failed store reservation rolls back so a transient write error does not strand a key", async () => {
  class FailingStore extends MemoryTerminalStore {
    constructor() { super(); this.fail = true; }
    async _commit() { if (this.fail) throw new Error("disk full"); }
  }
  const store = new FailingStore();
  const request = { owner: "device:phone-a", operation: "create", key: "rollback-1", fingerprint: "print" };
  await assert.rejects(store.reserveRequest(request), /disk full/);
  assert.equal(store.requests.size, 0);
  store.fail = false;
  const reserved = await store.reserveRequest(request);
  assert.equal(reserved.pending, true);
  assert.equal(store.requests.size, 1);
});
