// MARCUS — OpenRouter Provider (Fallback: any open model)
// Access to hundreds of models via unified API
import { guardedFetch } from '../spending-guard.mjs';
import { modelHttpError } from '../provider-errors.mjs';

const PROVIDER = 'openrouter';
const DEFAULT_BASE_URL = 'https://openrouter.ai/api/v1/chat/completions';

export class OpenRouterProvider {
  constructor({ apiKey, model, baseUrl = DEFAULT_BASE_URL, spendingGuard = null, env = process.env }) {
    if (!apiKey) throw new Error('OpenRouter API key required');
    if (!model) throw new Error('OpenRouter explicit model required');
    this.apiKey = apiKey;
    this.model = model;
    this.baseUrl = baseUrl;
    this.provider = PROVIDER;
    this.spendingGuard = spendingGuard;
    this.env = env;
  }

  get name() { return PROVIDER; }

  _fetch(url, options, task = 'general') {
    return guardedFetch(url, options, {
      provider: PROVIDER,
      model: this.model,
      baseUrl: this.baseUrl,
      task,
      spendingGuard: this.spendingGuard,
      env: this.env
    });
  }

  /**
   * Unified chat interface — OpenAI-compatible format
   */
  async chat(messages, options = {}) {
    const {
      temperature = 0.7,
      maxTokens = 4096,
      tools = null,
      stream = false
    } = options;

    const body = {
      model: this.model,
      messages,
      temperature,
      max_tokens: maxTokens
    };

    if (tools && tools.length > 0) {
      body.tools = tools.map(t => ({
        type: 'function',
        function: {
          name: t.name,
          description: t.description,
          parameters: t.parameters || { type: 'object', properties: {} }
        }
      }));
    }

    const res = await this._fetch(this.baseUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${this.apiKey}`,
        'HTTP-Referer': 'https://jarvis-agent.local',
        'X-Title': 'MARCUS'
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(60000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'OpenRouter', status: res.status, bodyText: errText, headers: res.headers });
    }

    const data = await res.json();
    const choice = data.choices?.[0];
    const content = choice?.message?.content || '';

    return {
      content,
      model: data.model,
      usage: data.usage || {},
      finishReason: choice?.finish_reason,
      toolCalls: choice?.message?.tool_calls || [],
      provider: PROVIDER
    };
  }

  /**
   * Streaming chat
   */
  async *chatStream(messages, options = {}) {
    const { temperature = 0.7, maxTokens = 4096, tools = null } = options;

    const body = {
      model: this.model,
      messages,
      temperature,
      max_tokens: maxTokens,
      stream: true
    };

    if (tools && tools.length > 0) {
      body.tools = tools.map(t => ({
        type: 'function',
        function: {
          name: t.name,
          description: t.description,
          parameters: t.parameters || { type: 'object', properties: {} }
        }
      }));
    }

    const res = await this._fetch(this.baseUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${this.apiKey}`,
        'HTTP-Referer': 'https://jarvis-agent.local',
        'X-Title': 'MARCUS'
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(120000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'OpenRouter', status: res.status, bodyText: errText, headers: res.headers });
    }

    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';

    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });

        const lines = buffer.split('\n');
        buffer = lines.pop() || '';

        for (const line of lines) {
          if (!line.startsWith('data: ')) continue;
          const payload = line.slice(6);
          if (payload === '[DONE]') return;

          try {
            const event = JSON.parse(payload);
            const delta = event.choices?.[0]?.delta;
            if (delta?.content) {
              yield delta.content;
            }
          } catch { /* skip */ }
        }
      }
    } finally {
      reader.releaseLock();
    }
  }

  /**
   * Tool use
   */
  async toolUse(messages, tools, options = {}) {
    const result = await this.chat(messages, { ...options, tools });

    return {
      content: result.content,
      toolCalls: result.toolCalls.map(tc => ({
        id: tc.id,
        name: tc.function?.name,
        input: tc.function?.arguments ? JSON.parse(tc.function.arguments) : {}
      })),
      model: result.model,
      usage: result.usage,
      provider: PROVIDER
    };
  }
}
