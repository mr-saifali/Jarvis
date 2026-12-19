import { DockerTerminalAdapter } from "./docker-adapter.mjs";
import { DaytonaTerminalAdapter } from "./daytona-adapter.mjs";
import { terminalProvider } from "./provider.mjs";

export { terminalProvider } from "./provider.mjs";

export function createTerminalAdapter({ env = process.env, engine = null, loadSdk = null } = {}) {
  const provider = terminalProvider(env);
  if (provider === "docker") return new DockerTerminalAdapter({ env, engine });
  if (provider === "daytona") return new DaytonaTerminalAdapter({ env, loadSdk });
  throw new Error("Unreachable provider selection state.");
}

export { DockerTerminalAdapter } from "./docker-adapter.mjs";
export { DaytonaTerminalAdapter } from "./daytona-adapter.mjs";
