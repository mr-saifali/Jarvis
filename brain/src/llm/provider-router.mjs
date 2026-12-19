// MARCUS — Multi-Model Provider Router
// Smart model selection based on task complexity, latency, cost, availability
// Fallback chain: primary → secondary → tertiary
import { AnthropicProvider } from './providers/anthropic.mjs';
import { OpenAIProvider } from './providers/openai.mjs';
import { OpenRouterProvider } from './providers/openrouter.mjs';
import { GeminiProvider } from './providers/gemini.mjs';
import { FableProvider } from './providers/fable.mjs';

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
  constructor(config = {}) {
    this.providers = new Map();
    this.config = config;
    this.circuitBreakers = new Map(); // provider → { failures, lastFailure, open }
    this.budgetTracker = { dailyTokens: 0, dailyLimit: config.dailyTokenLimit || 1000000 };
    this._initialized = false;
  }

  /**
   * Initialize providers from config (lazy — only creates what's needed)
   */
  init() {
    if (this._initialized) return;
    const cfg = this.config;

    // Anthropic (Claude Opus)
    if (cfg.anthropic?.apiKey) {
      this.providers.set('anthropic', new AnthropicProvider({
        apiKey: cfg.anthropic.apiKey,
        model: cfg.anthropic.model || 'claude-opus-4-20250514',
        baseUrl: cfg.anthropic.baseUrl
      }));
    }

    // OpenAI (GPT-6 Astra)
    if (cfg.openai?.apiKey) {
      this.providers.set('openai', new OpenAIProvider({
        apiKey: cfg.openai.apiKey,
        model: cfg.openai.model || 'gpt-4o',
        baseUrl: cfg.openai.baseUrl
      }));
    }

    // OpenRouter (Fallback)
    if (cfg.openrouter?.apiKey) {
      this.providers.set('openrouter', new OpenRouterProvider({
        apiKey: cfg.openrouter.apiKey,
        model: cfg.openrouter.model || 'anthropic/claude-sonnet-4'
      }));
    }

    // Gemini (Speed/Fallback)
    if (cfg.gemini?.apiKey) {
      this.providers.set('gemini', new GeminiProvider({
        apiKey: cfg.gemini.apiKey,
        model: cfg.gemini.model || 'gemini-2.5-flash',
        baseUrl: cfg.gemini.baseUrl
      }));
    }

    // Fable (TODO: clarify)
    if (cfg.fable?.apiKey) {
      this.providers.set('fable', new FableProvider({
        apiKey: cfg.fable.apiKey,
        model: cfg.fable.model || 'fable-1',
        baseUrl: cfg.fable.baseUrl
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

    if (available.length === 0) {
      throw new Error('No LLM providers configured. Set API keys in Settings.');
    }

    // User preference override
    if (options.preferProvider && available.includes(options.preferProvider)) {
      const provider = this.providers.get(options.preferProvider);
      if (!this._isCircuitOpen(options.preferProvider)) {
        return { provider, name: options.preferProvider, reason: 'user_preferred' };
      }
    }

    // Try preferred tier
    if (available.includes(tier.preferred) && !this._isCircuitOpen(tier.preferred)) {
      const provider = this.providers.get(tier.preferred);
      return { provider, name: tier.preferred, reason: `tier_${taskType}` };
    }

    // Try fallback tier
    if (available.includes(tier.fallback) && !this._isCircuitOpen(tier.fallback)) {
      const provider = this.providers.get(tier.fallback);
      return { provider, name: tier.fallback, reason: `fallback_${taskType}` };
    }

    // Any available provider (circuit closed)
    for (const name of available) {
      if (!this._isCircuitOpen(name)) {
        const provider = this.providers.get(name);
        return { provider, name, reason: 'any_available' };
      }
    }

    // All circuits open — try anyway (half-open)
    const first = available[0];
    return { provider: this.providers.get(first), name: first, reason: 'circuit_reset' };
  }

  /**
   * Route a chat request with automatic fallback
   * @param {Array} messages
   * @param {Object} options - { taskType, temperature, maxTokens, tools, stream, preferProvider }
   * @returns {Promise<{content, model, usage, provider}>}
   */
  async chat(messages, options = {}) {
    const {
      taskType = 'general',
      preferProvider = null,
      ...chatOptions
    } = options;

    const maxRetries = 2;
    let lastError = null;

    for (let attempt = 0; attempt <= maxRetries; attempt++) {
      let selection;
      try {
        selection = this.selectProvider(taskType, {
          preferProvider: attempt === 0 ? preferProvider : null
        });
      } catch (err) {
        lastError = err;
        break;
      }

      const { provider, name } = selection;

      try {
        // Budget check
        if (this.budgetTracker.dailyLimit &&
            this.budgetTracker.dailyTokens > this.budgetTracker.dailyLimit) {
          throw new Error('Daily token budget exceeded');
        }

        const result = await provider.chat(messages, chatOptions);

        // Track usage
        if (result.usage?.total_tokens) {
          this.budgetTracker.dailyTokens += result.usage.total_tokens;
        }

        // Reset circuit breaker on success
        this._resetCircuit(name);

        return { ...result, routedFrom: name };

      } catch (err) {
        lastError = err;
        this._recordFailure(name);

        // Don't retry on auth errors or budget
        if (err.message.includes('API key') ||
            err.message.includes('budget') ||
            err.message.includes('quota')) {
          break;
        }

        // Log and continue to next provider
        console.warn(`[Router] Provider ${name} failed (attempt ${attempt + 1}): ${err.message}`);
      }
    }

    throw lastError || new Error('All providers failed');
  }

  /**
   * Route streaming chat with automatic fallback
   */
  async *chatStream(messages, options = {}) {
    const { taskType = 'general', preferProvider = null, ...chatOptions } = options;

    const selection = this.selectProvider(taskType, { preferProvider });
    const { provider, name } = selection;

    try {
      yield* provider.chatStream(messages, chatOptions);
      this._resetCircuit(name);
    } catch (err) {
      this._recordFailure(name);
      throw err;
    }
  }

  /**
   * Route tool use with automatic fallback
   */
  async toolUse(messages, tools, options = {}) {
    const { taskType = 'general', preferProvider = null, ...chatOptions } = options;

    const maxRetries = 2;
    let lastError = null;

    for (let attempt = 0; attempt <= maxRetries; attempt++) {
      let selection;
      try {
        selection = this.selectProvider(taskType, {
          preferProvider: attempt === 0 ? preferProvider : null
        });
      } catch (err) {
        lastError = err;
        break;
      }

      const { provider, name } = selection;

      try {
        const result = await provider.toolUse(messages, tools, chatOptions);

        if (result.usage?.total_tokens) {
          this.budgetTracker.dailyTokens += result.usage.total_tokens;
        }

        this._resetCircuit(name);
        return { ...result, routedFrom: name };

      } catch (err) {
        lastError = err;
        this._recordFailure(name);

        if (err.message.includes('API key') || err.message.includes('budget')) {
          break;
        }

        console.warn(`[Router] Tool use failed on ${name} (attempt ${attempt + 1}): ${err.message}`);
      }
    }

    throw lastError || new Error('All providers failed for tool use');
  }

  /**
   * Get embeddings (uses OpenAI or configured provider)
   */
  async embed(text, options = {}) {
    const { preferProvider = 'openai' } = options;

    if (this.providers.has(preferProvider)) {
      const provider = this.providers.get(preferProvider);
      if (provider.embed) {
        return provider.embed(text);
      }
    }

    // Fallback: try any provider with embed support
    for (const [name, provider] of this.providers) {
      if (provider.embed) {
        return provider.embed(text);
      }
    }

    throw new Error('No embedding provider available');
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
        dailyTokens: this.budgetTracker.dailyTokens,
        dailyLimit: this.budgetTracker.dailyLimit,
        remaining: Math.max(0, this.budgetTracker.dailyLimit - this.budgetTracker.dailyTokens)
      },
      config: this.config
    };
  }

  /**
   * Reset daily budget (call at midnight)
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
        model: env.ANTHROPIC_MODEL || 'claude-opus-4-20250514'
      },
      openai: {
        apiKey: env.OPENAI_API_KEY,
        model: env.OPENAI_MODEL || 'gpt-4o',
        baseUrl: env.OPENAI_BASE_URL
      },
      openrouter: {
        apiKey: env.OPENROUTER_API_KEY,
        model: env.OPENROUTER_MODEL || 'anthropic/claude-sonnet-4'
      },
      gemini: {
        apiKey: env.GEMINI_API_KEY || env.GOOGLE_API_KEY,
        model: env.GEMINI_FLASH_MODEL || env.GEMINI_MODEL || 'gemini-2.5-flash',
        baseUrl: env.GOOGLE_BASE_URL
      },
      fable: {
        apiKey: env.FABLE_API_KEY,
        model: env.FABLE_MODEL || 'fable-1',
        baseUrl: env.FABLE_BASE_URL
      },
      dailyTokenLimit: env.JARVIS_DAILY_TOKEN_LIMIT ? parseInt(env.JARVIS_DAILY_TOKEN_LIMIT, 10) : 1000000
    };

    return new ProviderRouter(config);
  }
}

// Singleton router instance
let routerInstance = null;

export function getRouter(config = null) {
  if (!routerInstance) {
    routerInstance = config ? new ProviderRouter(config) : ProviderRouter.fromEnv();
  }
  return routerInstance;
}

export function resetRouter() {
  routerInstance = null;
}
