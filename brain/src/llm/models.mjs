/**
 * MARCUS X — Model registry, pricing and provider configuration.
 *
 * Sab kuch env-driven hai: koi key repo/APK me nahi. Jo bhi provider available ho
 * (Anthropic / OpenAI / Google / Meta / OpenRouter-compatible), uska ID yahan daal do.
 */

export const TASK_TIERS = {
  route: "fast",
  classify: "fast",
  extract: "fast",
  chat: "smart",
  memory_write: "smart",
  memory_extract: "smart",
  brief: "smart",
  plan: "smart",
  plan_hard: "frontier",
  vision: "vision",
  research: "frontier"
};

// Credentials never select a model implicitly. Every route must be explicitly
// configured, which prevents a key-only deployment from silently choosing a
// proprietary/paid model. The empty export remains for older imports.
export const DEFAULT_MODELS = Object.freeze({});

const PROVIDER_ALIASES = { gemini: "google", google: "google" };

function normalizeProvider(value) {
  const provider = String(value || "").trim().toLowerCase();
  return PROVIDER_ALIASES[provider] || provider;
}

// USD per million tokens. Prices change — apni latest values yahan update karo.
export const PRICES = {
  "claude-haiku-5-5": { input: 0.1, output: 0.5, cacheRead: 0.01 },
  "claude-sonnet-5-5": { input: 2, output: 10, cacheRead: 0.2 },
  "claude-opus-5-6": { input: 4, output: 20, cacheRead: 0.4 },
  "claude-opus-5-5": { input: 4, output: 20, cacheRead: 0.4 },
  "claude-opus-4-8": { input: 5, output: 25, cacheRead: 0.5 },
  "claude-fable-5-2": { input: 8, output: 40, cacheRead: 0.2 },
  "claude-fable-5-2-fast": { input: 16, output: 80, cacheRead: 0.2 },
  "gpt-6-astra": { input: 10, output: 50, cacheRead: 1 },
  "gpt-6.2-astra": { input: 8, output: 40, cacheRead: 0.4 },
  "gpt-6.3-astra": { input: 8, output: 40, cacheRead: 0.4 },
  // OpenAI GPT-6 Luna list price (also used when routed via Arena API).
  "gpt-6-luna": { input: 0.1, output: 0.5, cacheRead: 0.01 },
  "gpt-5.6": { input: 1.25, output: 10, cacheRead: 0.1 },
  "gpt-4o-mini": { input: 0.15, output: 0.6, cacheRead: 0.0075 },
  "gemini-2.5-flash": { input: 0.3, output: 2.5, cacheRead: 0.03 },
  "gemini-2.5-pro": { input: 1.25, output: 10, cacheRead: 0.1 },
  // Conservative local ceiling uses the announced 2027 standard rates rather
  // than assuming that a key is on the free tier. Cache storage is not included.
  // Review this entry when Google pricing changes; it is not a provider invoice.
  "gemini-3.8-flash": { input: 1.5, output: 7.5, cacheRead: 0.15 },
  "gemini-3.5-flash-lite": { input: 0.3, output: 2.5, cacheRead: 0.03 },
  // Arena router bills at the rate of the model that answered; this cheap
  // conservative estimate keeps a $2/month budget usable for everyday phone
  // agent turns. Check real routed rates on platform.arena.ai → Usage.
  "arena-auto": { input: 0.3, output: 2.5, cacheRead: 0.03 },
  "muse-spark-1.3": { input: 1.25, output: 4.25, cacheRead: 0.1 },
  "muse-wonder-1.0": { input: 2, output: 8, cacheRead: 0.2 }
};

export function priceFor(model) {
  return PRICES[model] || { input: 0, output: 0, cacheRead: 0 };
}

export function computeCostUsd(model, usage = {}) {
  const price = priceFor(model);
  const input = Number(usage.input || 0);
  const output = Number(usage.output || 0);
  const cacheRead = Number(usage.cacheRead || 0);
  return (
    (input * price.input + output * price.output + cacheRead * price.cacheRead) /
    1_000_000
  );
}

function parseModelRef(ref, env = process.env) {
  const text = String(ref || "").trim();
  // `arena-auto` is Arena's documented router ID, not a lab model name to guess.
  if (text === "arena-auto" && env?.ARENA_API_KEY) return { provider: "arena", model: "arena-auto" };
  const idx = text.indexOf(":");
  // Shared/tier routes must name both sides. In particular, a bare `gpt-*`
  // or `gemini-*` string must not silently select a provider from its name.
  if (idx <= 0 || idx === text.length - 1) {
    return { provider: "", model: text };
  }
  return {
    provider: normalizeProvider(text.slice(0, idx)),
    model: text.slice(idx + 1).trim()
  };
}

export function llmConfig(env = process.env) {
  const cfg = {
    enabled: false,
    providers: {},
    models: {},
    budget: {
      // Legacy trace budgets are also fail-closed. The newer spending guard
      // requires separate explicit request/token/USD limits before any fetch.
      dailyUsd: Number(env.JARVIS_BUDGET_DAILY_USD || 0),
      monthlyUsd: Number(env.JARVIS_BUDGET_MONTHLY_USD || 0),
      hardStop: String(env.JARVIS_BUDGET_HARD_STOP || "true") !== "false"
    },
    timeoutMs: Number(env.JARVIS_LLM_TIMEOUT_MS || 30_000)
  };

  if (env.ANTHROPIC_API_KEY) {
    cfg.providers.anthropic = {
      apiKey: env.ANTHROPIC_API_KEY,
      baseUrl: env.ANTHROPIC_BASE_URL || "https://api.anthropic.com"
    };
  }
  if (env.OPENAI_API_KEY) {
    cfg.providers.openai = {
      apiKey: env.OPENAI_API_KEY,
      baseUrl: (env.OPENAI_BASE_URL || "https://api.openai.com/v1").replace(/\/+$/, "")
    };
  }
  if (env.GEMINI_API_KEY || env.GOOGLE_API_KEY) {
    cfg.providers.google = {
      apiKey: env.GEMINI_API_KEY || env.GOOGLE_API_KEY,
      baseUrl: env.GOOGLE_BASE_URL || "https://generativelanguage.googleapis.com/v1beta"
    };
  }
  if (env.META_API_KEY) {
    cfg.providers.meta = {
      apiKey: env.META_API_KEY,
      baseUrl: env.META_BASE_URL || "https://api.meta.ai/v1"
    };
  }
  if (env.ARENA_API_KEY) {
    cfg.providers.arena = {
      apiKey: env.ARENA_API_KEY,
      baseUrl: env.ARENA_BASE_URL || "https://api.arena.ai/v1"
    };
  }

  const tiers = ["fast", "smart", "frontier", "vision"];
  // One shared route is convenient for a single explicitly selected local or
  // remote model. It is still an explicit operator choice, not a fallback.
  // When ARENA_API_KEY is set, ARENA_MODEL is the single knob for normal chat,
  // Harness and the tool agent. JARVIS_LLM_MODEL still wins if explicitly set.
  const arenaDefault = env.ARENA_API_KEY
    ? `arena:${String(env.ARENA_MODEL || "arena-auto").trim()}`
    : "";
  const sharedModel = env.JARVIS_LLM_MODEL || arenaDefault;
  if (sharedModel) {
    for (const tier of tiers) cfg.models[tier] = parseModelRef(sharedModel, env);
  }
  const tierEnv = {
    fast: env.JARVIS_LLM_FAST_MODEL,
    smart: env.JARVIS_LLM_SMART_MODEL,
    frontier: env.JARVIS_LLM_FRONTIER_MODEL,
    vision: env.JARVIS_LLM_VISION_MODEL
  };
  for (const [tier, ref] of Object.entries(tierEnv)) {
    if (ref) cfg.models[tier] = parseModelRef(ref, env);
  }

  // Full JSON override (advanced): {"providers":{...},"models":{...},"budget":{...}}
  if (env.JARVIS_LLM_CONFIG) {
    try {
      const override = JSON.parse(env.JARVIS_LLM_CONFIG);
      if (!override || typeof override !== "object" || Array.isArray(override)) {
        throw new ModelUnavailable("JARVIS_LLM_CONFIG must be a JSON object; no model route was selected.");
      }
      if (override.providers !== undefined && (!override.providers || typeof override.providers !== "object" || Array.isArray(override.providers))) {
        throw new ModelUnavailable("JARVIS_LLM_CONFIG.providers must be an object; no model route was selected.");
      }
      if (override.models !== undefined && (!override.models || typeof override.models !== "object" || Array.isArray(override.models))) {
        throw new ModelUnavailable("JARVIS_LLM_CONFIG.models must be an object; no model route was selected.");
      }
      for (const [name, p] of Object.entries(override.providers || {})) {
        if (p && p.apiKey) {
          const provider = normalizeProvider(name);
          cfg.providers[provider] = { apiKey: p.apiKey, baseUrl: p.baseUrl };
        }
      }
      for (const [tier, ref] of Object.entries(override.models || {})) {
        if (typeof ref === "string") cfg.models[tier] = parseModelRef(ref, env);
        else if (ref && typeof ref === "object" && ref.model) {
          cfg.models[tier] = {
            provider: normalizeProvider(ref.provider),
            model: String(ref.model).trim()
          };
        }
      }
      if (override.budget !== undefined) {
        if (!override.budget || typeof override.budget !== "object" || Array.isArray(override.budget)) {
          throw new ModelUnavailable("JARVIS_LLM_CONFIG.budget must be an object; no model route was selected.");
        }
        Object.assign(cfg.budget, override.budget);
      }
      if (typeof override.timeoutMs === "number") cfg.timeoutMs = override.timeoutMs;
    } catch (error) {
      if (error instanceof ModelUnavailable) throw error;
      throw new ModelUnavailable("Invalid JARVIS_LLM_CONFIG JSON; no model route was selected and no request was sent.");
    }
  }

  cfg.enabled = Object.values(cfg.models).some((ref) =>
    ref?.provider && ref?.model && Boolean(cfg.providers?.[ref.provider]?.apiKey)
  );
  return cfg;
}

export class ModelUnavailable extends Error {
  constructor(message, { code = null, status = 503, retryAfterMs = null, resetAt = null } = {}) {
    super(message);
    this.name = "ModelUnavailable";
    this.status = Number.isInteger(status) ? status : 503;
    if (code) this.code = String(code);
    if (Number.isFinite(retryAfterMs) && retryAfterMs > 0) this.retryAfterMs = Math.round(retryAfterMs);
    // Epoch ms at which an exhausted cap or quota frees up, when that is known.
    if (Number.isFinite(resetAt)) this.resetAt = resetAt;
  }
}

export function resolveModel(task, cfg = llmConfig()) {
  const tier = TASK_TIERS[task] || "smart";
  const ref = cfg.models?.[tier];
  if (!ref?.provider || !ref?.model) {
    throw new ModelUnavailable(
      `No explicit model route for task "${task}" (tier "${tier}"). ` +
        "Set JARVIS_LLM_MODEL=provider:model or the corresponding JARVIS_LLM_*_MODEL variable; credentials and bare model names do not select a provider."
    );
  }
  const provider = cfg.providers?.[ref.provider];
  if (!provider?.apiKey) {
    throw new ModelUnavailable(
      `No API key for provider "${ref.provider}" (task "${task}", model "${ref.model}"). ` +
        `Set the provider key in the Brain environment.`
    );
  }
  return {
    provider: ref.provider,
    model: ref.model,
    apiKey: provider.apiKey,
    baseUrl: provider.baseUrl,
    tier,
    price: priceFor(ref.model),
    timeoutMs: cfg.timeoutMs
  };
}

export function sanitizedBaseUrl(value) {
  const text = String(value || "");
  if (!text) return "";
  try {
    const url = new URL(text);
    let changed = false;
    if (url.username || url.password) {
      url.username = "";
      url.password = "";
      changed = true;
    }
    for (const key of Array.from(url.searchParams.keys())) {
      if (/key|token|secret|pass|auth/i.test(key)) {
        url.searchParams.set(key, "[redacted]");
        changed = true;
      }
    }
    if (url.hash) {
      url.hash = "";
      changed = true;
    }
    return changed ? url.toString() : text;
  } catch {
    return "[invalid-base-url]";
  }
}

export function maskedConfig(cfg = llmConfig()) {
  const mask = (key) => (key ? `${key.slice(0, 4)}••••${key.slice(-4)}` : "");
  return {
    enabled: cfg.enabled,
    explicitModelsOnly: true,
    automaticFallback: false,
    budget: cfg.budget,
    timeoutMs: cfg.timeoutMs,
    models: cfg.models,
    providers: Object.fromEntries(
      Object.entries(cfg.providers).map(([name, p]) => [
        name,
        { baseUrl: sanitizedBaseUrl(p.baseUrl), apiKey: mask(p.apiKey) }
      ])
    )
  };
}
