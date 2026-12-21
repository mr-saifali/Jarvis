// MARCUS — OpenAI Provider (GPT-6 Astra / GPT-4o / o1 / etc.)
// Fast tasks, vision, screen understanding, TTS, embeddings
import { guardedFetch } from '../spending-guard.mjs';
import { modelHttpError } from '../provider-errors.mjs';

const PROVIDER = 'openai';
const DEFAULT_BASE_URL = 'https://api.openai.com/v1/chat/completions';

export class OpenAIProvider {
  constructor({ apiKey, model, baseUrl = DEFAULT_BASE_URL, embeddingModel = null, spendingGuard = null, env = process.env }) {
    if (!apiKey) throw new Error('OpenAI API key required');
    if (!model) throw new Error('OpenAI explicit model required');
    this.apiKey = apiKey;
    this.model = model;
    this.baseUrl = baseUrl;
    this.embeddingModel = embeddingModel;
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
   * Unified chat interface
   */
  async chat(messages, options = {}) {
    const {
      temperature = 0.7,
      maxTokens = 4096,
      tools = null,
      stream = false,
      responseFormat = null
    } = options;

    const body = {
      model: this.model,
      messages,
      temperature,
      max_tokens: maxTokens
    };

    if (responseFormat) body.response_format = responseFormat;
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
      throw modelHttpError({ label: 'OpenAI', status: res.status, bodyText: errText, headers: res.headers });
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
        'Authorization': `Bearer ${this.apiKey}`
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(120000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'OpenAI', status: res.status, bodyText: errText, headers: res.headers });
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
   * Vision — analyze image
   */
  async vision(messages, options = {}) {
    // messages should contain image_url content parts
    return this.chat(messages, { ...options, maxTokens: options.maxTokens || 2048 });
  }

  /**
   * Embeddings — for memory/retrieval
   */
  async embed(text, options = {}) {
    const model = (typeof options === 'string' ? options : options.model) || this.embeddingModel;
    if (!model) throw new Error('OpenAI explicit embedding model required');
    const base = this.baseUrl.replace(/\/+$/, '');
    const embeddingUrl = base.endsWith('/embeddings')
      ? base
      : `${base.replace(/\/chat\/completions$/, '')}/embeddings`;
    const res = await guardedFetch(embeddingUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${this.apiKey}`
      },
      body: JSON.stringify({ input: text, model }),
      signal: AbortSignal.timeout(30000)
    }, {
      provider: PROVIDER,
      model,
      baseUrl: this.baseUrl,
      task: 'embedding',
      spendingGuard: this.spendingGuard,
      env: this.env
    });

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'OpenAI embeddings', status: res.status, bodyText: errText, headers: res.headers });
    }

    const data = await res.json();
    return data.data?.[0]?.embedding || [];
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
