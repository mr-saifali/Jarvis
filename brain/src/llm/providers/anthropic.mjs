// MARCUS — Anthropic Claude Provider (Opus / Sonnet / Haiku)
// Heavy reasoning, complex planning, multi-step automation
import { guardedFetch } from '../spending-guard.mjs';
import { modelHttpError } from '../provider-errors.mjs';

const PROVIDER = 'anthropic';
const DEFAULT_BASE_URL = 'https://api.anthropic.com/v1/messages';

export class AnthropicProvider {
  constructor({ apiKey, model, baseUrl = DEFAULT_BASE_URL, spendingGuard = null, env = process.env }) {
    if (!apiKey) throw new Error('Anthropic API key required');
    if (!model) throw new Error('Anthropic explicit model required');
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
   * Unified chat interface — same signature as all providers
   * @param {Array<{role: 'system'|'user'|'assistant', content: string}>} messages
   * @param {Object} options - { temperature, maxTokens, tools, stream }
   * @returns {Promise<{content: string, model: string, usage: Object}>}
   */
  async chat(messages, options = {}) {
    const {
      temperature = 0.7,
      maxTokens = 4096,
      tools = null,
      stream = false,
      stopSequences = null
    } = options;

    // Anthropic expects system as top-level param, not in messages
    const systemMsg = messages.find(m => m.role === 'system');
    const chatMessages = messages
      .filter(m => m.role !== 'system')
      .map(m => ({ role: m.role === 'assistant' ? 'assistant' : 'user', content: m.content }));

    const body = {
      model: this.model,
      max_tokens: maxTokens,
      temperature,
      messages: chatMessages
    };

    if (systemMsg) body.system = systemMsg.content;
    if (stopSequences) body.stop_sequences = stopSequences;

    if (tools && tools.length > 0) {
      body.tools = tools.map(t => ({
        name: t.name,
        description: t.description,
        input_schema: t.parameters || { type: 'object', properties: {} }
      }));
    }

    const res = await this._fetch(this.baseUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-api-key': this.apiKey,
        'anthropic-version': '2023-06-01'
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(60000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'Anthropic', status: res.status, bodyText: errText, headers: res.headers });
    }

    const data = await res.json();
    const content = data.content?.map(b => b.type === 'text' ? b.text : '').join('') || '';

    return {
      content,
      model: data.model,
      usage: data.usage || {},
      stopReason: data.stop_reason,
      provider: PROVIDER
    };
  }

  /**
   * Streaming chat — returns async iterable of text chunks
   */
  async *chatStream(messages, options = {}) {
    const { temperature = 0.7, maxTokens = 4096, tools = null } = options;
    const systemMsg = messages.find(m => m.role === 'system');
    const chatMessages = messages
      .filter(m => m.role !== 'system')
      .map(m => ({ role: m.role === 'assistant' ? 'assistant' : 'user', content: m.content }));

    const body = {
      model: this.model,
      max_tokens: maxTokens,
      temperature,
      messages: chatMessages,
      stream: true
    };

    if (systemMsg) body.system = systemMsg.content;
    if (tools && tools.length > 0) {
      body.tools = tools.map(t => ({
        name: t.name,
        description: t.description,
        input_schema: t.parameters || { type: 'object', properties: {} }
      }));
    }

    const res = await this._fetch(this.baseUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-api-key': this.apiKey,
        'anthropic-version': '2023-06-01'
      },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(120000)
    }, options.taskType || 'general');

    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw modelHttpError({ label: 'Anthropic', status: res.status, bodyText: errText, headers: res.headers });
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
            if (event.type === 'content_block_delta' && event.delta?.type === 'text_delta') {
              yield event.delta.text;
            }
          } catch { /* skip malformed SSE */ }
        }
      }
    } finally {
      reader.releaseLock();
    }
  }

  /**
   * Tool use — execute function calls
   */
  async toolUse(messages, tools, options = {}) {
    const result = await this.chat(messages, { ...options, tools });

    // Parse tool_use blocks from response
    const toolCalls = [];
    if (result.stopReason === 'tool_use') {
      // Re-fetch raw content blocks for tool parsing
      const res = await this._fetch(this.baseUrl, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'x-api-key': this.apiKey,
          'anthropic-version': '2023-06-01'
        },
        body: JSON.stringify({
          model: this.model,
          max_tokens: options.maxTokens || 4096,
          temperature: options.temperature || 0.7,
          messages: messages.filter(m => m.role !== 'system').map(m => ({
            role: m.role === 'assistant' ? 'assistant' : 'user',
            content: m.content
          })),
          ...(messages.find(m => m.role === 'system') && { system: messages.find(m => m.role === 'system').content }),
          tools: tools.map(t => ({
            name: t.name,
            description: t.description,
            input_schema: t.parameters || { type: 'object', properties: {} }
          }))
        }),
        signal: AbortSignal.timeout(60000)
      }, options.taskType || 'general');

      if (res.ok) {
        const data = await res.json();
        for (const block of data.content || []) {
          if (block.type === 'tool_use') {
            toolCalls.push({
              id: block.id,
              name: block.name,
              input: block.input
            });
          }
        }
      }
    }

    return {
      content: result.content,
      toolCalls,
      model: result.model,
      usage: result.usage,
      provider: PROVIDER
    };
  }
}
