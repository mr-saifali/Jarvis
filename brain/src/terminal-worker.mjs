#!/usr/bin/env node
/** Always-on persistent terminal worker entrypoint. Do not run on Vercel. */
import http from "node:http";
import { fileURLToPath } from "node:url";
import { createTerminalAdapter } from "./terminal/index.mjs";
import { PersistentTerminalService } from "./terminal/service.mjs";
import { JsonTerminalStore } from "./terminal/store.mjs";
import { createTerminalWorkerHandler } from "./terminal/http.mjs";

const env = process.env;
if (env.JARVIS_TERMINAL_ALLOW_SINGLE_REPLICA_JSON !== "true") {
  throw new Error("The reviewed shared terminal store is not implemented. Set JARVIS_TERMINAL_ALLOW_SINGLE_REPLICA_JSON=true only for an explicitly local, single-replica JSON worker; never use it for multi-replica production.");
}
const workerToken = String(env.JARVIS_TERMINAL_WORKER_TOKEN || "");
if (workerToken.length < 32 || workerToken.length > 512) {
  throw new Error("JARVIS_TERMINAL_WORKER_TOKEN must be a dashboard-managed secret of 32–512 characters.");
}
const adapter = createTerminalAdapter({ env });
if (env.JARVIS_TERMINAL_ALLOW_UNCONFIGURED !== "true") {
  if (!adapter.status().configured) throw new Error("Terminal provider setup is incomplete; use docker or daytona server configuration.");
  await adapter.preflight();
}

const stateFile = env.JARVIS_TERMINAL_STATE_FILE || fileURLToPath(new URL("../data/terminal-state.json", import.meta.url));
const store = new JsonTerminalStore(stateFile);
await store.whenReady();
const service = new PersistentTerminalService({ adapter, store });
// Recovery must finish before listening. No provider IDs, owner IDs, input,
// output, or environment values are included in this startup receipt.
const recovery = await service.recoverFromRestart();
console.log(`Terminal recovery complete: ${JSON.stringify(recovery)}`);
service.startSweeper(Number(env.JARVIS_TERMINAL_SWEEP_INTERVAL_MS) || 30_000);
const handler = createTerminalWorkerHandler({ service, adapter, env });
const server = http.createServer(handler);
server.on("clientError", (_error, socket) => {
  if (socket.writable) socket.end("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n");
});

const port = Number(env.PORT || 8080);
const host = env.HOST || "0.0.0.0";
if (!Number.isInteger(port) || port < 1 || port > 65_535) throw new Error("PORT is invalid.");
server.listen(port, host, () => {
  // Never log environment values, owner IDs, terminal input, or output.
  console.log(`Jarvis terminal worker listening on ${host}:${port} (single replica required).`);
});

let shuttingDown = false;
async function shutdown() {
  if (shuttingDown) return;
  shuttingDown = true;
  service.stopSweeper();
  const forceClose = setTimeout(() => server.closeAllConnections(), 10_000);
  forceClose.unref?.();
  await new Promise((resolve) => server.close(resolve));
  clearTimeout(forceClose);
  await service.flush().catch(() => {});
  // Mark the output boundary before detaching transport. Do not kill guest
  // containers/sandboxes during restart; stored IDs and TTL bound their lifetime.
  await service.prepareForDisconnect().catch(() => {});
  await adapter.disconnectAll().catch(() => {});
  await service.close().catch(() => {});
  process.exit(0);
}
process.on("SIGTERM", shutdown);
process.on("SIGINT", shutdown);
