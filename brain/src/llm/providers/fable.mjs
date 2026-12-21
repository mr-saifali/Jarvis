// MARCUS — Fable Provider
// TODO: Fable kaunsa model hai? Ye placeholder hai — user ko clarify karna hoga
// Abhi OpenAI-compatible endpoint assume kar raha hai
import { guardedFetch } from '../spending-guard.mjs';
import { modelHttpError } from '../provider-errors.mjs';

const PROVIDER = 'fable';

export class FableProvider {
  constructor({ apiKey, model, baseUrl, spendingGuard = null, env = process.env }) {
    if (!apiKey) throw new Error('Fable API key required');
    if (!model) throw new Error('Fable explicit model required');
    if (!baseUrl) throw new Error('Fable base URL required (clarify provider endpoint)');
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
        'Authorization': `Bearer ${this.apiKey}`
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(60000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'Fable', status: res.status, bodyText: errText, headers: res.headers });
    }

    const data = await res.json();
    const choice = data.choices?.[0];
    const content = choice?.message?.content || '';

    return {
      content,
      model: data.model || this.model,
      usage: data.usage || {},
      finishReason: choice?.finish_reason,
      toolCalls: choice?.message?.tool_calls || [],
      provider: PROVIDER
    };
  }

  async *chatStream(messages, options = {}) {
    const { temperature = 0.7, maxTokens = 4096 } = options;

    const body = {
      model: this.model,
      messages,
      temperature,
      max_tokens: maxTokens,
      stream: true
    };

    const res = await this._fetch(this.baseUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${this.apiKey}`
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(120000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'Fable', status: res.status, bodyText: errText, headers: res.headers });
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
            if (delta?.content) yield delta.content;
          } catch { /* skip */ }
        }
      }
    } finally {
      reader.releaseLock();
    }
  }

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
