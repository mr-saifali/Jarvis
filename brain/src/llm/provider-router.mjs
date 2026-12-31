// MARCUS — Multi-Model Provider Router
// Explicit model selection based on task complexity and configured routes.
// No automatic provider fallback or retry: fallback needs an explicit grant,
// and every network attempt is independently authorized by the spending guard.
import { AnthropicProvider } from './providers/anthropic.mjs';
import { OpenAIProvider } from './providers/openai.mjs';
import { OpenRouterProvider } from './providers/openrouter.mjs';
import { ArenaProvider } from './providers/arena.mjs';
import { GeminiProvider } from './providers/gemini.mjs';
import { FableProvider } from './providers/fable.mjs';
import { sanitizedBaseUrl } from './models.mjs';

// Task type → recommended model tier
const TASK_TIERS = {
  // Heavy reasoning, complex planning, multi-step automation
  'complex_planning': { preferred: 'anthropic', fallback: 'openai' },
  'reasoning': { preferred: 'anthropic', fallback: 'openai' },
  'multi_step_automation': { preferred: 'anthropic', fallback: 'gemini' },

  // Fast tasks, classification, extraction
  'quick_command': { preferred: 'openai', fallback: 'gemini' },
  'classification': { preferred: 'openai', fallback: 'gemini' },
  'extraction': { preferred: 'openai', fallback: 'gemini' },

  // Vision, screen understanding
  'vision': { preferred: 'openai', fallback: 'anthropic' },
  'screen_understanding': { preferred: 'openai', fallback: 'anthropic' },

  // Speed-critical, high-volume
  'speed': { preferred: 'gemini', fallback: 'openai' },
  'workflow_planning': { preferred: 'gemini', fallback: 'openai' },

  // Fallback / general
  'general': { preferred: 'openai', fallback: 'anthropic' },
  'default': { preferred: 'openai', fallback: 'gemini' }
};

// Model capability tiers (for cost/latency optimization)
const CAPABILITY_TIERS = {
  'opus': ['anthropic'], // Most capable, expensive
  'sonnet': ['anthropic', 'openai'], // Balanced
  'haiku': ['openai', 'gemini'], // Fast, cheap
  'flash': ['gemini'] // Fastest
};

export class ProviderRouter {
  constructor(config = {}, { env = process.env, spendingGuard = null } = {}) {
    this.providers = new Map();
    this.config = config;
    this.env = env;
    this.spendingGuard = spendingGuard;
    this.circuitBreakers = new Map(); // provider → { failures, lastFailure, open }
    // Legacy display only; spending-guard.mjs is the enforced ledger.
    this.budgetTracker = { dailyTokens: 0, dailyLimit: config.dailyTokenLimit ?? 0 };
    this._initialized = false;
  }

  /**
   * Initialize providers from config (lazy — only creates what's needed)
   */
  init() {
    if (this._initialized) return;
    const cfg = this.config;
    const guarded = { spendingGuard: this.spendingGuard, env: this.env };

    // Anthropic (Claude Opus)
    if (cfg.anthropic?.apiKey && cfg.anthropic?.model) {
      this.providers.set('anthropic', new AnthropicProvider({
        apiKey: cfg.anthropic.apiKey,
        model: cfg.anthropic.model,
        baseUrl: cfg.anthropic.baseUrl,
        ...guarded
      }));
    }

    // OpenAI (GPT-6 Astra)
    if (cfg.openai?.apiKey && cfg.openai?.model) {
      this.providers.set('openai', new OpenAIProvider({
        apiKey: cfg.openai.apiKey,
        model: cfg.openai.model,
        baseUrl: cfg.openai.baseUrl,
        embeddingModel: cfg.openai.embeddingModel,
        ...guarded
      }));
    }

    // OpenRouter (Fallback)
    if (cfg.openrouter?.apiKey && cfg.openrouter?.model) {
      this.providers.set('openrouter', new OpenRouterProvider({
        apiKey: cfg.openrouter.apiKey,
        model: cfg.openrouter.model,
        baseUrl: cfg.openrouter.baseUrl,
        ...guarded
      }));
    }

    // Arena API (OpenAI-compatible gateway to many labs)
    if (cfg.arena?.apiKey && cfg.arena?.model) {
      this.providers.set('arena', new ArenaProvider({
        apiKey: cfg.arena.apiKey,
        model: cfg.arena.model,
        baseUrl: cfg.arena.baseUrl,
        ...guarded
      }));
    }

    // Gemini (Speed/Fallback)
    if (cfg.gemini?.apiKey && cfg.gemini?.model) {
      this.providers.set('gemini', new GeminiProvider({
        apiKey: cfg.gemini.apiKey,
        model: cfg.gemini.model,
        baseUrl: cfg.gemini.baseUrl,
        ...guarded
      }));
    }

    // Fable (TODO: clarify)
    if (cfg.fable?.apiKey && cfg.fable?.model) {
      this.providers.set('fable', new FableProvider({
        apiKey: cfg.fable.apiKey,
        model: cfg.fable.model,
        baseUrl: cfg.fable.baseUrl,
        ...guarded
      }));
    }

    this._initialized = true;
  }

  /**
   * Get provider by name
   */
  getProvider(name) {
    if (!this._initialized) this.init();
    return this.providers.get(name) || null;
  }

  /**
   * Get available providers
   */
  getAvailableProviders() {
    if (!this._initialized) this.init();
    return Array.from(this.providers.keys());
  }

  /**
   * Select best provider for a task
   * @param {string} taskType - e.g., 'complex_planning', 'quick_command'
   * @param {Object} options - { preferProvider, requireCapabilities }
   * @returns {Object} { provider: Provider, name: string, reason: string }
   */
  selectProvider(taskType = 'general', options = {}) {
    if (!this._initialized) this.init();

    const tier = TASK_TIERS[taskType] || TASK_TIERS.default;
    const available = this.getAvailableProviders();
    const unavailable = (reason) => {
      const error = new Error(`${reason}; automatic provider fallback is disabled.`);
      error.code = 'NO_ELIGIBLE_PROVIDER';
      return error;
    };

    if (available.length === 0) {
      throw unavailable('No LLM providers configured');
    }

    // An explicit preference is a hard requirement, never a hint that can
    // silently move the request to a different paid provider.
    if (options.preferProvider) {
      if (!available.includes(options.preferProvider)) {
        throw unavailable(`Preferred provider ${options.preferProvider} is not configured`);
      }
      if (this._isCircuitOpen(options.preferProvider)) {
        throw unavailable(`Preferred provider ${options.preferProvider} is circuit-open`);
      }
      return {
        provider: this.providers.get(options.preferProvider),
        name: options.preferProvider,
        reason: 'user_preferred'
      };
    }

    // An operator default is a hard route, not a hint. In particular, do not
    // move to a task's preferred provider when that default is unavailable or
    // circuit-open; that would be an implicit paid fallback.
    if (this.config.defaultProvider) {
      const name = this.config.defaultProvider;
      if (!available.includes(name)) throw unavailable(`Default provider ${name} is not configured`);
      if (this._isCircuitOpen(name)) throw unavailable(`Default provider ${name} is circuit-open`);
      return { provider: this.providers.get(name), name, reason: 'explicit_default' };
    }

    // A single explicitly configured provider is a configuration default, not
    // an any_available fallback.
    if (available.length === 1) {
      const name = available[0];
      if (this._isCircuitOpen(name)) throw unavailable(`Sole provider ${name} is circuit-open`);
      return { provider: this.providers.get(name), name, reason: 'sole_explicit_provider' };
    }

    // With several explicitly configured models, the task's preferred route
    // is only a primary route. Its fallback still requires an explicit grant.
    if (available.includes(tier.preferred) && !this._isCircuitOpen(tier.preferred)) {
      const provider = this.providers.get(tier.preferred);
      return { provider, name: tier.preferred, reason: `tier_${taskType}` };
    }

    // Fallback requires an explicit caller grant. It is never inferred from
    // availability, and the spending guard still authorizes the actual call.
    if (options.allowFallback === true && available.includes(tier.fallback) && !this._isCircuitOpen(tier.fallback)) {
      const provider = this.providers.get(tier.fallback);
      return { provider, name: tier.fallback, reason: `explicit_fallback_${taskType}` };
    }

    throw unavailable(`No eligible provider for task ${taskType}`);
  }

  /**
   * Route one chat request without automatic fallback or retry
   * @param {Array} messages
   * @param {Object} options - { taskType, temperature, maxTokens, tools, stream, preferProvider }
   * @returns {Promise<{content, model, usage, provider}>}
   */
  async chat(messages, options = {}) {
    const {
      taskType = 'general',
      preferProvider = null,
      allowFallback = false,
      ...chatOptions
    } = options;
    const selection = this.selectProvider(taskType, { preferProvider, allowFallback });
    const { provider, name } = selection;
    try {
      // No automatic retry: every attempt can consume quota. The guarded
      // adapter enforces the request/token/USD reservation before fetch.
      const result = await provider.chat(messages, { ...chatOptions, taskType });
      if (result.usage?.total_tokens) this.budgetTracker.dailyTokens += result.usage.total_tokens;
      this._resetCircuit(name);
      return { ...result, routedFrom: name };
    } catch (err) {
      this._recordFailure(name);
      throw err;
    }
  }

  /**
   * Route one streaming chat request without automatic fallback
   */
  async *chatStream(messages, options = {}) {
    const { taskType = 'general', preferProvider = null, allowFallback = false, ...chatOptions } = options;

    const selection = this.selectProvider(taskType, { preferProvider, allowFallback });
    const { provider, name } = selection;

    try {
      yield* provider.chatStream(messages, { ...chatOptions, taskType });
      this._resetCircuit(name);
    } catch (err) {
      this._recordFailure(name);
      throw err;
    }
  }

  /**
   * Route one tool-use request without automatic fallback or retry
   */
  async toolUse(messages, tools, options = {}) {
    const { taskType = 'general', preferProvider = null, allowFallback = false, ...chatOptions } = options;
    const selection = this.selectProvider(taskType, { preferProvider, allowFallback });
    const { provider, name } = selection;
    try {
      const result = await provider.toolUse(messages, tools, { ...chatOptions, taskType });
      if (result.usage?.total_tokens) this.budgetTracker.dailyTokens += result.usage.total_tokens;
      this._resetCircuit(name);
      return { ...result, routedFrom: name };
    } catch (err) {
      this._recordFailure(name);
      throw err;
    }
  }

  /**
   * Get embeddings (uses OpenAI or configured provider)
   */
  async embed(text, options = {}) {
    const { preferProvider = 'openai' } = options;
    if (!this._initialized) this.init();
    const provider = this.providers.get(preferProvider);
    if (!provider?.embed) {
      const error = new Error(`No embedding provider available for ${preferProvider}; automatic fallback is disabled.`);
      error.code = 'NO_ELIGIBLE_PROVIDER';
      throw error;
    }
    return provider.embed(text, { taskType: 'embedding' });
  }

  /**
   * Circuit breaker — track failures
   */
  _recordFailure(providerName) {
    const state = this.circuitBreakers.get(providerName) || { failures: 0, lastFailure: null, open: false };
    state.failures++;
    state.lastFailure = Date.now();

    // Open circuit after 3 consecutive failures
    if (state.failures >= 3) {
      state.open = true;
      state.openedAt = Date.now();
    }

    this.circuitBreakers.set(providerName, state);
  }

  _resetCircuit(providerName) {
    this.circuitBreakers.delete(providerName);
  }

  _isCircuitOpen(providerName) {
    const state = this.circuitBreakers.get(providerName);
    if (!state || !state.open) return false;

    // Half-open after 60 seconds — allow one attempt
    if (Date.now() - state.openedAt > 60000) {
      state.open = false;
      state.failures = 0;
      return false;
    }

    return true;
  }

  /**
   * Get router status for dashboard
   */
  getStatus() {
    if (!this._initialized) this.init();
    return {
      providers: this.getAvailableProviders(),
      circuits: Object.fromEntries(this.circuitBreakers),
      budget: {
        enforced: false,
        note: "Legacy process-local display only; use spending status for enforcement",
        dailyTokens: this.budgetTracker.dailyTokens,
        dailyLimit: this.budgetTracker.dailyLimit,
        remaining: Math.max(0, this.budgetTracker.dailyLimit - this.budgetTracker.dailyTokens)
      },
      config: {
        explicitModelsOnly: true,
        automaticFallback: false,
        automaticRetries: false,
        providers: Object.fromEntries(Object.entries(this.config).filter(([, value]) => value && typeof value === "object").map(([name, value]) => [name, {
          model: value.model || null,
          baseUrl: value.baseUrl ? sanitizedBaseUrl(value.baseUrl) : null
        }]))
      }
    };
  }

  /**
   * Reset only the legacy display counter. This never resets the persistent
   * spending ledger or emergency stop.
   */
  resetDailyBudget() {
    this.budgetTracker.dailyTokens = 0;
  }

  /**
   * Create router from environment variables
   */
  static fromEnv(env = process.env) {
    const config = {
      anthropic: {
        apiKey: env.ANTHROPIC_API_KEY,
        model: env.ANTHROPIC_MODEL,
        baseUrl: env.ANTHROPIC_BASE_URL
      },
      openai: {
        apiKey: env.OPENAI_API_KEY,
        model: env.OPENAI_MODEL,
        baseUrl: env.OPENAI_BASE_URL,
        embeddingModel: env.OPENAI_EMBEDDING_MODEL
      },
      openrouter: {
        apiKey: env.OPENROUTER_API_KEY,
        model: env.OPENROUTER_MODEL,
        baseUrl: env.OPENROUTER_BASE_URL
      },
      arena: {
        apiKey: env.ARENA_API_KEY,
        model: env.ARENA_API_KEY ? String(env.ARENA_MODEL || 'arena-auto').trim() : undefined,
        baseUrl: `${String(env.ARENA_BASE_URL || 'https://api.arena.ai/v1').replace(/\/+$/, '')}/chat/completions`
      },
      gemini: {
        apiKey: env.GEMINI_API_KEY || env.GOOGLE_API_KEY,
        model: env.GEMINI_FLASH_MODEL || env.GEMINI_MODEL,
        baseUrl: env.GOOGLE_BASE_URL
      },
      fable: {
        apiKey: env.FABLE_API_KEY,
        model: env.FABLE_MODEL,
        baseUrl: env.FABLE_BASE_URL
      },
      dailyTokenLimit: env.JARVIS_DAILY_TOKEN_LIMIT ? parseInt(env.JARVIS_DAILY_TOKEN_LIMIT, 10) : 0,
      // An Arena key makes Arena the default unless the owner chose another.
      defaultProvider: env.JARVIS_DEFAULT_LLM_PROVIDER || (env.ARENA_API_KEY ? 'arena' : null)
    };

    return new ProviderRouter(config, { env });
  }
}

// Singleton router instance
let routerInstance = null;

export function getRouter(config = null) {
  if (!routerInstance) {
    if (config) {
      const { env = process.env, spendingGuard = null, ...routerConfig } = config;
      routerInstance = new ProviderRouter(routerConfig, { env, spendingGuard });
    } else {
      routerInstance = ProviderRouter.fromEnv();
    }
  }
  return routerInstance;
}

export function resetRouter() {
  routerInstance = null;
}
