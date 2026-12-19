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

export const DEFAULT_MODELS = {
  fast: { provider: "anthropic", model: "claude-haiku-5-5" },
  smart: { provider: "anthropic", model: "claude-opus-5-5" },
  frontier: { provider: "anthropic", model: "claude-fable-5-2" },
  vision: { provider: "openai", model: "gpt-6-astra" }
};

const PROVIDER_ALIASES = { gemini: "google", google: "google" };

function normalizeProvider(value) {
  const provider = String(value || "").trim().toLowerCase();
  return PROVIDER_ALIASES[provider] || provider;
}

function googleFallbacks(env) {
  const flash = env.GEMINI_FLASH_MODEL || env.GEMINI_MODEL || "gemini-2.5-flash";
  return {
    fast: { provider: "google", model: flash },
    smart: { provider: "google", model: flash },
    frontier: { provider: "google", model: env.GEMINI_PRO_MODEL || env.GEMINI_MODEL || "gemini-2.5-pro" },
    vision: { provider: "google", model: env.GEMINI_VISION_MODEL || flash }
  };
}

function applyGoogleFallbacks(cfg, env, explicitTiers) {
  // A Gemini-only installation must not inherit unavailable Anthropic/OpenAI defaults.
  const google = cfg.providers.google?.apiKey ? googleFallbacks(env) : null;
  for (const tier of Object.keys(DEFAULT_MODELS)) {
    // An explicit route is intentional: never hide a bad key/model behind a fallback.
    if (explicitTiers.has(tier)) continue;
    const selected = cfg.models[tier];
    if (cfg.providers[selected?.provider]?.apiKey) continue;
    const fallback = google?.[tier];
    if (fallback) cfg.models[tier] = { ...fallback };
  }
}

// USD per million tokens. Prices change — apni latest values yahan update karo.
export const PRICES = {
  "claude-haiku-5-5": { input: 0.1, output: 0.5, cacheRead: 0.01 },
  "claude-sonnet-5-5": { input: 2, output: 10, cacheRead: 0.2 },
  "claude-opus-5-5": { input: 4, output: 20, cacheRead: 0.4 },
  "claude-opus-4-8": { input: 5, output: 25, cacheRead: 0.5 },
  "claude-fable-5-2": { input: 8, output: 40, cacheRead: 0.2 },
  "claude-fable-5-2-fast": { input: 16, output: 80, cacheRead: 0.2 },
  "gpt-6-astra": { input: 10, output: 50, cacheRead: 1 },
  "gpt-5.6": { input: 1.25, output: 10, cacheRead: 0.1 },
  "gpt-4o-mini": { input: 0.15, output: 0.6, cacheRead: 0.0075 },
  "gemini-2.5-flash": { input: 0.3, output: 2.5, cacheRead: 0.03 },
  "gemini-2.5-pro": { input: 1.25, output: 10, cacheRead: 0.1 },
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

function parseModelRef(ref) {
  const text = String(ref || "").trim();
  const idx = text.indexOf(":");
  if (idx > 0) {
    return {
      provider: normalizeProvider(text.slice(0, idx)),
      model: text.slice(idx + 1).trim()
    };
  }
  // Bare model id: infer provider from the prefix.
  if (/^claude/i.test(text)) return { provider: "anthropic", model: text };
  if (/^gpt|^o[0-9]|^astra/i.test(text)) return { provider: "openai", model: text };
  if (/^gemini/i.test(text)) return { provider: "google", model: text };
  if (/^muse/i.test(text)) return { provider: "meta", model: text };
  return { provider: "openai", model: text };
}

export function llmConfig(env = process.env) {
  const cfg = {
    enabled: false,
    providers: {},
    models: { ...DEFAULT_MODELS },
    budget: {
      dailyUsd: Number(env.JARVIS_BUDGET_DAILY_USD || 20),
      monthlyUsd: Number(env.JARVIS_BUDGET_MONTHLY_USD || 300),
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

  const tierEnv = {
    fast: env.JARVIS_LLM_FAST_MODEL,
    smart: env.JARVIS_LLM_SMART_MODEL,
    frontier: env.JARVIS_LLM_FRONTIER_MODEL,
    vision: env.JARVIS_LLM_VISION_MODEL
  };
  const explicitTiers = new Set();
  for (const [tier, ref] of Object.entries(tierEnv)) {
    if (!ref) continue;
    cfg.models[tier] = parseModelRef(ref);
    explicitTiers.add(tier);
  }

  // Full JSON override (advanced): {"providers":{...},"models":{...},"budget":{...}}
  if (env.JARVIS_LLM_CONFIG) {
    try {
      const override = JSON.parse(env.JARVIS_LLM_CONFIG);
      if (override && typeof override === "object") {
        if (override.providers) {
          for (const [name, p] of Object.entries(override.providers)) {
            if (p && p.apiKey) cfg.providers[name] = { apiKey: p.apiKey, baseUrl: p.baseUrl };
          }
        }
        if (override.models) {
          Object.assign(cfg.models, override.models);
          for (const tier of Object.keys(override.models)) explicitTiers.add(tier);
        }
        if (override.budget) Object.assign(cfg.budget, override.budget);
        if (typeof override.timeoutMs === "number") cfg.timeoutMs = override.timeoutMs;
      }
    } catch {
      // Invalid override is ignored; explicit env vars still apply.
    }
  }

  applyGoogleFallbacks(cfg, env, explicitTiers);
  cfg.enabled = Object.keys(cfg.providers).length > 0;
  return cfg;
}

export class ModelUnavailable extends Error {
  constructor(message) {
    super(message);
    this.name = "ModelUnavailable";
    this.status = 503;
  }
}

export function resolveModel(task, cfg = llmConfig()) {
  const tier = TASK_TIERS[task] || "smart";
  const ref = cfg.models?.[tier];
  if (!ref) throw new ModelUnavailable(`No model configured for task "${task}".`);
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

export function maskedConfig(cfg = llmConfig()) {
  const mask = (key) => (key ? `${key.slice(0, 4)}••••${key.slice(-4)}` : "");
  return {
    enabled: cfg.enabled,
    budget: cfg.budget,
    timeoutMs: cfg.timeoutMs,
    models: cfg.models,
    providers: Object.fromEntries(
      Object.entries(cfg.providers).map(([name, p]) => [
        name,
        { baseUrl: p.baseUrl, apiKey: mask(p.apiKey) }
      ])
    )
  };
}
