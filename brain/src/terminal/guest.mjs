export const TERMINAL_GUEST_ENV = Object.freeze({
  PATH: "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
  HOME: "/tmp",
  LANG: "C.UTF-8",
  LC_ALL: "C.UTF-8",
  TERM: "xterm-256color",
  MARCUS_SANDBOX: "persistent_session"
});

export const DOCKER_SANDBOX_LIMITS = Object.freeze({
  memoryBytes: 256 * 1024 * 1024,
  nanoCpus: 500_000_000,
  pidsLimit: 128,
  tmpfsBytes: 64 * 1024 * 1024
});

export function guestEnvList(env = TERMINAL_GUEST_ENV) {
  return Object.entries(env).map(([key, value]) => `${key}=${value}`);
}

export function validImageReference(value) {
  const image = String(value || "").trim();
  return image.length > 0 && image.length <= 200 &&
    /^[A-Za-z0-9][A-Za-z0-9._/@:-]*$/.test(image) &&
    !image.includes("..") && !image.startsWith("-");
}
